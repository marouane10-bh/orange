package com.poc.kogito.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Outgoing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import org.eclipse.microprofile.reactive.messaging.Message;

/**
 * CreditScoringConsumer — Consumer Kafka (Epic 3.2)
 * Remplace le External Task Worker Camunda 7 par un consumer réactif.
 *
 * Flow : Topic[credit-scoring-request] → traitement → Topic[credit-scoring-response]
 * Note : en mode PoC, le scoring est synchrone dans LoanProcessResource.
 *        Ce consumer traite les messages asynchrones si envoyés directement sur Kafka.
 */
@ApplicationScoped
public class CreditScoringConsumer {

    private static final Logger log = LoggerFactory.getLogger(CreditScoringConsumer.class);

    @Inject ObjectMapper  objectMapper;
    @Inject MeterRegistry meterRegistry;

    /**
     * Consomme les demandes de scoring et publie les réponses.
     * Remplace : @ExternalTaskSubscription("credit-scoring") + polling HTTP
     */
    @Incoming("credit-scoring-request")
    @Outgoing("credit-scoring-response")
    public CompletionStage<Message<String>> processScoring(Message<String> message) {
        return message.ack().thenApply(v -> {
            try {
                JsonNode event = objectMapper.readTree(message.getPayload());
                JsonNode data  = event.path("data");

                String applicantId = data.path("applicantId").asText("UNKNOWN");
                double amount      = data.path("requestedAmount").asDouble(0);
                String corrId      = event.path("id").asText(UUID.randomUUID().toString());

                log.info("[Kafka Consumer] Scoring request: applicant={}, amount={}", applicantId, amount);

                int score = computeScore(applicantId, amount);
                meterRegistry.counter("loan.credit.scoring",
                        "range", scoreRange(score)).increment();

                // Construire la réponse CloudEvent
                Map<String, Object> responseData = new HashMap<>();
                responseData.put("applicantId",     applicantId);
                responseData.put("creditScore",      score);
                responseData.put("scoringProvider",  "KOGITO_MOCK_BUREAU");
                responseData.put("scoredAt",         Instant.now().toString());

                Map<String, Object> response = new HashMap<>();
                response.put("specversion",  "1.0");
                response.put("id",           UUID.randomUUID().toString());
                response.put("type",         "com.poc.credit.scoring.response.v1");
                response.put("source",       "/credit-bureau/kogito");
                response.put("correlationId", corrId);
                response.put("data",          responseData);

                log.info("[Kafka Consumer] Score computed: applicant={}, score={}", applicantId, score);
                return Message.of(objectMapper.writeValueAsString(response));

            } catch (Exception e) {
                log.error("[Kafka Consumer] Scoring error", e);
                meterRegistry.counter("loan.credit.scoring.errors").increment();
                try {
                    return Message.of("{\"error\":\"" + e.getMessage() + "\"}");
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
        });
    }

    private int computeScore(String applicantId, double amount) {
        int base    = Math.abs(applicantId.hashCode()) % 400;
        int penalty = amount > 200_000 ? 50 : 0;
        return 400 + base - penalty;
    }

    private String scoreRange(int score) {
        if (score >= 700) return "HIGH";
        if (score >= 500) return "MEDIUM";
        return "LOW";
    }
}
