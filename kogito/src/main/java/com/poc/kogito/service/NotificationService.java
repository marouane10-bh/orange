package com.poc.kogito.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poc.kogito.model.LoanDecision;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * NotificationService — Publication CloudEvent sur Kafka (Epic 3.2)
 * Remplace : KafkaTemplate.send() du SendNotificationDelegate Camunda 7
 */
@ApplicationScoped
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    @Inject
    @Channel("loan-notifications")
    Emitter<String> emitter;

    @Inject ObjectMapper  objectMapper;
    @Inject MeterRegistry meterRegistry;

    public void sendNotification(LoanDecision decision) {
        log.info("[Kogito] Notification: applicant={}, decision={}",
                decision.getApplicantId(), decision.getDecision());
        try {
            // Enveloppe CloudEvent 1.0
            Map<String, Object> event = new HashMap<>();
            event.put("specversion",     "1.0");
            event.put("id",              UUID.randomUUID().toString());
            event.put("type",            "com.poc.loan.decision.v1");
            event.put("source",          "/kogito/loan-approval");
            event.put("time",            java.time.Instant.now().toString());
            event.put("datacontenttype", "application/json");
            event.put("data",            decision);

            emitter.send(objectMapper.writeValueAsString(event));

            meterRegistry.counter("loan.notifications.sent",
                    "decision", decision.getDecision().name()).increment();

        } catch (Exception e) {
            log.error("[Kogito] Notification failed for applicant={}", decision.getApplicantId(), e);
            meterRegistry.counter("loan.notifications.errors").increment();
            // Ne pas propager — la notification est best-effort dans le PoC
        }
    }
}
