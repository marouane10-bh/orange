package com.poc.kogito.service;

import com.poc.kogito.model.LoanRequest;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * CreditDecisionService — Moteur de décision DMN (Epic 3.1)
 * Implémente les règles de la table credit-scoring.dmn
 * sans dépendance au moteur Kogito pour le PoC.
 *
 * En production Kogito complet : utiliser DecisionModels CDI injection.
 */
@ApplicationScoped
public class CreditDecisionService {

    private static final Logger log = LoggerFactory.getLogger(CreditDecisionService.class);

    @Inject MeterRegistry meterRegistry;

    /**
     * Évalue l'éligibilité selon les règles DMN (table credit-scoring.dmn).
     * Règles implémentées (hit policy: FIRST) :
     *   R1 : score>=700            → APPROVED  (AUTO_HIGH_SCORE)
     *   R2 : score 600-699, <=100k → APPROVED  (MEDIUM_SCORE_LOW_AMOUNT)
     *   R3 : score 500-699, >100k  → MANUAL_REVIEW
     *   R4 : score 500-699, HOME   → APPROVED  (90% du montant)
     *   R5 : score<500             → REJECTED   (LOW_CREDIT_SCORE)
     *   R6 : fallback              → MANUAL_REVIEW
     */
    public Map<String, Object> evaluateEligibility(LoanRequest request, int creditScore) {
        double amount  = request.getRequestedAmount() != null ? request.getRequestedAmount() : 0;
        String purpose = request.getLoanPurpose() != null ? request.getLoanPurpose() : "";

        log.info("[DMN] Évaluation: applicant={}, score={}, amount={}, purpose={}",
                request.getApplicantId(), creditScore, amount, purpose);

        Map<String, Object> result = applyRules(creditScore, amount, purpose);

        meterRegistry.counter("loan.dmn.evaluated",
                "eligibility", result.get("loanEligibility").toString()
        ).increment();

        log.info("[DMN] Résultat: {}", result);
        return result;
    }

    private Map<String, Object> applyRules(int score, double amount, String purpose) {
        Map<String, Object> r = new HashMap<>();

        // R1 : score élevé → approbation automatique
        if (score >= 700) {
            r.put("loanEligibility",   "APPROVED");
            r.put("decisionReason",    "AUTO_HIGH_SCORE");
            r.put("maxApprovedAmount", amount);
            r.put("creditScore",       score);
            return r;
        }

        // R5 : score faible → rejet automatique
        if (score < 500) {
            r.put("loanEligibility",   "REJECTED");
            r.put("decisionReason",    "LOW_CREDIT_SCORE");
            r.put("maxApprovedAmount", 0.0);
            r.put("creditScore",       score);
            return r;
        }

        // Zone 500-699 : rules R2, R3, R4
        // R2 : score 600-699 et montant conservateur
        if (score >= 600 && amount <= 100_000) {
            r.put("loanEligibility",   "APPROVED");
            r.put("decisionReason",    "MEDIUM_SCORE_LOW_AMOUNT");
            r.put("maxApprovedAmount", amount);
            r.put("creditScore",       score);
            return r;
        }

        // R4 : objet HOME purchase ou renovation → approbation avec 90%
        if ((purpose.contains("HOME") || purpose.contains("RENOVATION"))
                && amount >= 50_000 && amount <= 200_000) {
            r.put("loanEligibility",   "APPROVED");
            r.put("decisionReason",    "MEDIUM_SCORE_HOME_PURPOSE");
            r.put("maxApprovedAmount", Math.round(amount * 0.9 * 100.0) / 100.0);
            r.put("creditScore",       score);
            return r;
        }

        // R3 / R6 : revue manuelle
        r.put("loanEligibility",   "MANUAL_REVIEW");
        r.put("decisionReason",    score >= 600 ? "MEDIUM_SCORE_HIGH_AMOUNT" : "DEFAULT_FALLBACK");
        r.put("maxApprovedAmount", 0.0);
        r.put("creditScore",       score);
        return r;
    }
}
