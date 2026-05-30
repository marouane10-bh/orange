package com.poc.kogito.config;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;
import org.eclipse.microprofile.health.Readiness;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * Health Checks Kogito (Epic 2.3)
 * Exposés sur /q/health/live et /q/health/ready
 */
public class HealthChecks {

    @Liveness
    @ApplicationScoped
    public static class LivenessCheck implements HealthCheck {
        @Override
        public HealthCheckResponse call() {
            return HealthCheckResponse.named("kogito-loan-live")
                    .status(true)
                    .withData("engine", "kogito-quarkus")
                    .withData("version", "1.0.0")
                    .build();
        }
    }

    @Readiness
    @ApplicationScoped
    public static class ReadinessCheck implements HealthCheck {
        @Inject DataSource dataSource;

        @Override
        public HealthCheckResponse call() {
            try (Connection c = dataSource.getConnection()) {
                boolean ok = c.isValid(2);
                return HealthCheckResponse.named("kogito-loan-ready")
                        .status(ok)
                        .withData("db", ok ? "UP" : "DOWN")
                        .build();
            } catch (Exception e) {
                return HealthCheckResponse.named("kogito-loan-ready")
                        .down()
                        .withData("db", "ERROR: " + e.getMessage())
                        .build();
            }
        }
    }
}
