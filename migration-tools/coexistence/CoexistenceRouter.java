package com.poc.migration.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

/**
 * CoexistenceRouter — Routeur de coexistence Camunda 7 / Kogito (Epic 1.3)
 *
 * Implémente le pattern "New instances on Kogito / Old on Camunda 7" (ADR-006).
 *
 * Logique de routage :
 * ─────────────────────────────────────────────────────────────────
 * 1. Nouvelles demandes (pas d'instanceId existant) → Kogito
 * 2. Instances existantes Camunda 7 en cours → Camunda 7
 * 3. Rollback si Kogito en erreur → Camunda 7
 * 4. Métriques de routage exposées (pour Prometheus)
 *
 * Configuration via variables d'environnement :
 *   CAMUNDA_URL   = http://localhost:8080
 *   KOGITO_URL    = http://localhost:8081
 *   ROUTE_TO      = kogito | camunda7 | auto (défaut: auto)
 *   ROLLBACK_ON   = true | false (défaut: true)
 */
public class CoexistenceRouter {

    private static final Logger LOG = Logger.getLogger(CoexistenceRouter.class.getName());
    private final ObjectMapper  mapper = new ObjectMapper();
    private final HttpClient    http;
    private final String        camundaUrl;
    private final String        kogitoUrl;
    private final String        routeTo;
    private final boolean       rollbackEnabled;

    // Métriques
    private final Map<String, Long> metrics = new ConcurrentHashMap<>();

    public CoexistenceRouter() {
        this.camundaUrl      = System.getenv().getOrDefault("CAMUNDA_URL",  "http://localhost:8080");
        this.kogitoUrl       = System.getenv().getOrDefault("KOGITO_URL",   "http://localhost:8081");
        this.routeTo         = System.getenv().getOrDefault("ROUTE_TO",     "auto");
        this.rollbackEnabled = Boolean.parseBoolean(System.getenv().getOrDefault("ROLLBACK_ON", "true"));

        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        metrics.put("routed_kogito",  0L);
        metrics.put("routed_camunda", 0L);
        metrics.put("rollbacks",      0L);
        metrics.put("errors",         0L);
    }

    /**
     * Route une demande de prêt vers le bon moteur.
     *
     * @param loanRequestJson  corps JSON de la demande
     * @return réponse du moteur cible
     */
    public RoutingResult route(String loanRequestJson) {
        // Déterminer la cible
        String target = determineTarget(loanRequestJson);
        LOG.info("[Router] Routing to: " + target);

        // Tenter Kogito en premier si target=kogito
        if ("kogito".equals(target)) {
            try {
                String response = callEngine(kogitoUrl + "/api/loans", loanRequestJson);
                metrics.merge("routed_kogito", 1L, Long::sum);
                return new RoutingResult("kogito", response, true, null);
            } catch (Exception e) {
                LOG.warning("[Router] Kogito failed: " + e.getMessage());
                metrics.merge("errors", 1L, Long::sum);

                if (rollbackEnabled) {
                    LOG.info("[Router] Rolling back to Camunda 7...");
                    try {
                        String response = callEngine(camundaUrl + "/api/loans", loanRequestJson);
                        metrics.merge("rollbacks", 1L, Long::sum);
                        metrics.merge("routed_camunda", 1L, Long::sum);
                        return new RoutingResult("camunda7-rollback", response, true, "Kogito unavailable");
                    } catch (Exception e2) {
                        metrics.merge("errors", 1L, Long::sum);
                        return new RoutingResult("error", null, false, e2.getMessage());
                    }
                }
                return new RoutingResult("error", null, false, e.getMessage());
            }
        }

        // Camunda 7 (legacy ou rollback forcé)
        try {
            String response = callEngine(camundaUrl + "/api/loans", loanRequestJson);
            metrics.merge("routed_camunda", 1L, Long::sum);
            return new RoutingResult("camunda7", response, true, null);
        } catch (Exception e) {
            metrics.merge("errors", 1L, Long::sum);
            return new RoutingResult("error", null, false, e.getMessage());
        }
    }

    private String determineTarget(String json) {
        if (!"auto".equals(routeTo)) return routeTo;

        // Mode auto : Kogito si health OK, sinon Camunda 7
        if (isKogitoHealthy()) return "kogito";
        LOG.warn("[Router] Kogito not healthy, routing to Camunda 7");
        return "camunda7";
    }

    private boolean isKogitoHealthy() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(kogitoUrl + "/q/health/ready"))
                    .timeout(Duration.ofSeconds(3))
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200 && resp.body().contains("\"UP\"");
        } catch (Exception e) {
            return false;
        }
    }

    private String callEngine(String url, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 500) {
            throw new RuntimeException("Engine error HTTP " + resp.statusCode() + ": " + resp.body());
        }
        return resp.body();
    }

    /** Expose les métriques pour Prometheus (format texte) */
    public String prometheusMetrics() {
        StringBuilder sb = new StringBuilder();
        sb.append("# HELP coexistence_router_requests_total Total requests by engine\n");
        sb.append("# TYPE coexistence_router_requests_total counter\n");
        metrics.forEach((k, v) ->
            sb.append("coexistence_router_").append(k).append(" ").append(v).append("\n")
        );
        return sb.toString();
    }

    /** Critères de bascule complète vers Kogito (ADR-006) */
    public CutoverStatus evaluateCutoverReadiness() {
        CutoverStatus status = new CutoverStatus();

        // 1. Zéro instance active Camunda 7
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(camundaUrl + "/engine-rest/process-instance/count"))
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                @SuppressWarnings("unchecked")
                Map<String, Object> data = mapper.readValue(resp.body(), Map.class);
                long count = ((Number) data.getOrDefault("count", 1)).longValue();
                status.camundaActiveInstances = count;
                status.noActiveCamundaInstances = (count == 0);
            }
        } catch (Exception e) {
            status.notes.add("Cannot check Camunda 7 instances: " + e.getMessage());
        }

        // 2. Kogito health OK
        status.kogitoHealthy = isKogitoHealthy();

        // 3. Vérifier ratio d'erreurs Kogito (via métriques)
        long routed = metrics.getOrDefault("routed_kogito", 0L);
        long errors = metrics.getOrDefault("errors", 0L);
        status.kogitoErrorRate = routed > 0 ? (double) errors / routed : 0.0;
        status.kogitoErrorRateOk = status.kogitoErrorRate < 0.01; // < 1%

        // Décision finale
        status.readyForCutover =
            status.noActiveCamundaInstances &&
            status.kogitoHealthy &&
            status.kogitoErrorRateOk;

        return status;
    }

    public record RoutingResult(String engine, String response, boolean success, String error) {}

    public static class CutoverStatus {
        boolean readyForCutover;
        boolean noActiveCamundaInstances;
        boolean kogitoHealthy;
        boolean kogitoErrorRateOk;
        long    camundaActiveInstances;
        double  kogitoErrorRate;
        List<String> notes = new ArrayList<>();

        @Override public String toString() {
            return String.format(
                "CutoverStatus{ready=%b, camundaActive=%d, kogitoHealthy=%b, errorRate=%.2f%%}",
                readyForCutover, camundaActiveInstances, kogitoHealthy, kogitoErrorRate * 100
            );
        }
    }

    public static void main(String[] args) throws Exception {
        CoexistenceRouter router = new CoexistenceRouter();

        // Exemple : router une demande
        String testPayload = """
            {"applicantId":"ROUTE-TEST-001","applicantName":"Router Test",
             "email":"route@poc.local","requestedAmount":100000,"loanPurpose":"HOME"}
            """;

        System.out.println("=== Test du routeur de coexistence ===");
        RoutingResult result = router.route(testPayload);
        System.out.println("  Engine  : " + result.engine());
        System.out.println("  Success : " + result.success());
        System.out.println("  Response: " + result.response());

        System.out.println("\n=== Métriques ===");
        System.out.println(router.prometheusMetrics());

        System.out.println("\n=== Critères de bascule ===");
        System.out.println(router.evaluateCutoverReadiness());
    }
}
