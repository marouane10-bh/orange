package com.poc.kogito.resource;

import com.poc.kogito.model.LoanDecision;
import com.poc.kogito.model.LoanRequest;
import com.poc.kogito.service.CreditDecisionService;
import com.poc.kogito.service.NotificationService;
import com.poc.kogito.service.ValidateApplicationService;
import com.poc.kogito.config.MetricsConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LoanProcessResource — API REST Kogito (Quarkus)
 *
 * Simule le comportement du moteur de processus Kogito
 * via orchestration de services CDI :
 *   1. ValidateApplicationService (remplace JavaDelegate)
 *   2. CreditDecisionService (DMN rules)
 *   3. NotificationService (CloudEvent Kafka)
 *
 * Sécurité : OIDC désactivé en profil dev (QUARKUS_PROFILE=dev)
 */
@ApplicationScoped
@Path("/api/loans")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Tag(name = "Loan Approval", description = "Kogito Loan Process API")
public class LoanProcessResource {

    private static final Logger log = LoggerFactory.getLogger(LoanProcessResource.class);

    // Simulation du store d'instances (en prod : PostgreSQL via Kogito persistence)
    private final Map<String, Map<String, Object>> instanceStore = new ConcurrentHashMap<>();

    @Inject ValidateApplicationService validateService;
    @Inject CreditDecisionService      creditDecisionService;
    @Inject NotificationService        notificationService;
    @Inject MeterRegistry              meterRegistry;

    /**
     * Démarrer un processus d'approbation de prêt
     * POST /api/loans
     */
    @POST
    @Operation(summary = "Soumettre une demande de prêt")
    @PermitAll
    public Response startLoan(LoanRequest request) {
        String instanceId = "KG-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        log.info("[Kogito] Démarrage processus: applicant={}, instanceId={}", request.getApplicantId(), instanceId);

        Timer.Sample sample = Timer.start(meterRegistry);
        MetricsConfig.processStarted();

        try {
            // ── Étape 1 : Validation ──────────────────────────────
            Map<String, Object> validResult = validateService.validate(request, instanceId);
            boolean isValid = (Boolean) validResult.getOrDefault("applicationValid", false);

            Map<String, Object> state = new HashMap<>(validResult);
            state.put("instanceId",      instanceId);
            state.put("applicantId",     request.getApplicantId());
            state.put("requestedAmount", request.getRequestedAmount());
            state.put("loanPurpose",     request.getLoanPurpose());
            state.put("status",          "RUNNING");

            if (!isValid) {
                // Rejet immédiat
                state.put("status",       "COMPLETED");
                state.put("finalDecision","REJECTED");
                LoanDecision decision = LoanDecision.rejected(
                        request.getApplicantId(),
                        (String) validResult.get("rejectionReason"),
                        instanceId);
                notificationService.sendNotification(decision);
                MetricsConfig.processCompleted();
                instanceStore.put(instanceId, state);
                meterRegistry.counter("loan.process.started", "engine", "kogito").increment();
                sample.stop(Timer.builder("loan.process.start.duration").register(meterRegistry));
                return Response.ok(buildStartResponse(instanceId, request.getApplicantId(), "COMPLETED")).build();
            }

            // ── Étape 2 : Credit Scoring (mock synchrone pour PoC) ─
            int creditScore = mockCreditScore(request.getApplicantId(), request.getRequestedAmount());
            state.put("creditScore", creditScore);
            MetricsConfig.recordCreditScore(creditScore);

            // ── Étape 3 : Décision DMN ────────────────────────────
            Map<String, Object> dmnResult = creditDecisionService.evaluateEligibility(request, creditScore);
            String eligibility = (String) dmnResult.getOrDefault("loanEligibility", "REJECTED");
            state.put("loanEligibility",   eligibility);
            state.put("decisionReason",    dmnResult.get("decisionReason"));
            state.put("maxApprovedAmount", dmnResult.get("maxApprovedAmount"));

            // ── Étape 4 : Notification & statut final ─────────────
            if ("MANUAL_REVIEW".equals(eligibility)) {
                state.put("status",       "WAITING_REVIEW");
                state.put("finalDecision","PENDING");
            } else {
                state.put("status",       "COMPLETED");
                state.put("finalDecision", eligibility);

                LoanDecision decision = "APPROVED".equals(eligibility)
                        ? LoanDecision.approved(request.getApplicantId(), creditScore, instanceId)
                        : LoanDecision.rejected(request.getApplicantId(), (String) dmnResult.get("decisionReason"), instanceId);
                notificationService.sendNotification(decision);
                MetricsConfig.processCompleted();
            }

            instanceStore.put(instanceId, state);
            meterRegistry.counter("loan.process.started", "engine", "kogito").increment();
            sample.stop(Timer.builder("loan.process.start.duration").register(meterRegistry));

            log.info("[Kogito] Processus {} terminé : decision={}, score={}", instanceId, eligibility, creditScore);
            return Response.ok(buildStartResponse(instanceId, request.getApplicantId(), (String) state.get("status"))).build();

        } catch (Exception e) {
            log.error("[Kogito] Erreur processus pour applicant={}", request.getApplicantId(), e);
            meterRegistry.counter("loan.process.errors", "engine", "kogito").increment();
            return Response.serverError().entity(Map.of("error", e.getMessage())).build();
        }
    }

    /**
     * Statut d'une instance de processus
     * GET /api/loans/{instanceId}/status
     */
    @GET
    @Path("/{instanceId}/status")
    @Operation(summary = "Statut du processus")
    @PermitAll
    public Response getStatus(@PathParam("instanceId") String instanceId) {
        Map<String, Object> state = instanceStore.get(instanceId);
        if (state == null) {
            return Response.status(Response.Status.NOT_FOUND)
                    .entity(Map.of("error", "Instance non trouvée: " + instanceId)).build();
        }
        return Response.ok(state).build();
    }

    /**
     * Revue manuelle (loan-officer uniquement)
     * POST /api/loans/{instanceId}/review
     */
    @POST
    @Path("/{instanceId}/review")
    @Operation(summary = "Décision de revue manuelle")
    @PermitAll  // En prod: @RolesAllowed({"loan-officer", "admin"})
    public Response submitReview(@PathParam("instanceId") String instanceId,
                                 ReviewRequest reviewReq) {
        Map<String, Object> state = instanceStore.get(instanceId);
        if (state == null) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        if (!"WAITING_REVIEW".equals(state.get("status"))) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(Map.of("error", "Instance non en attente de revue")).build();
        }

        state.put("finalDecision", reviewReq.decision());
        state.put("reviewedBy",    reviewReq.reviewedBy());
        state.put("status",        "COMPLETED");

        // Notifier la décision
        LoanRequest req = new LoanRequest(
                (String) state.get("applicantId"), "Reviewed", "rev@poc.local",
                (Double) state.get("requestedAmount"), (String) state.get("loanPurpose"));

        Integer score = (Integer) state.get("creditScore");
        LoanDecision decision = "APPROVED".equals(reviewReq.decision())
                ? LoanDecision.approved((String) state.get("applicantId"), score != null ? score : 0, instanceId)
                : LoanDecision.rejected((String) state.get("applicantId"), "MANUAL_REJECTION", instanceId);
        decision.setReviewedBy(reviewReq.reviewedBy());
        decision.setSource("manual-review");
        notificationService.sendNotification(decision);
        MetricsConfig.processCompleted();

        meterRegistry.counter("loan.review.submitted", "decision", reviewReq.decision()).increment();
        log.info("[Kogito] Revue soumise: instance={}, decision={}", instanceId, reviewReq.decision());

        return Response.ok(Map.of("instanceId", instanceId, "decision", reviewReq.decision(), "status", "COMPLETED")).build();
    }

    /** Liste toutes les instances (pour la démo) */
    @GET
    @Operation(summary = "Lister toutes les instances")
    @PermitAll
    public Response listAll() {
        return Response.ok(Map.of(
                "count",     instanceStore.size(),
                "instances", instanceStore.values()
        )).build();
    }

    // ── Helpers ───────────────────────────────────────────────

    private Map<String, String> buildStartResponse(String instanceId, String applicantId, String status) {
        Map<String, String> r = new HashMap<>();
        r.put("processInstanceId", instanceId);
        r.put("applicantId",       applicantId);
        r.put("status",            status);
        r.put("engine",            "kogito-quarkus");
        return r;
    }

    /** Mock du scoring crédit (même algorithme que Camunda 7 pour comparabilité) */
    private int mockCreditScore(String applicantId, Double amount) {
        int base = Math.abs(applicantId.hashCode()) % 400;
        int penalty = (amount != null && amount > 200_000) ? 50 : 0;
        return 400 + base - penalty;
    }

    public record ReviewRequest(String decision, String reviewedBy, String comment) {}
}
