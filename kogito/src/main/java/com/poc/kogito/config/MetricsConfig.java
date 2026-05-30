package com.poc.kogito.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import jakarta.enterprise.context.ApplicationScoped;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@ApplicationScoped
public class MetricsConfig implements MeterBinder {

    private static final Logger log = LoggerFactory.getLogger(MetricsConfig.class);

    public static final AtomicInteger  activeProcesses    = new AtomicInteger(0);
    public static final AtomicLong     completedProcesses = new AtomicLong(0);
    public static final AtomicLong     totalCreditScore   = new AtomicLong(0);
    public static final AtomicInteger  scoredApplications = new AtomicInteger(0);
    private static final long          START_TIME         = System.currentTimeMillis();

    @Override
    public void bindTo(MeterRegistry registry) {
        log.info("[Kogito] Enregistrement des métriques custom");

        Gauge.builder("loan.process.active", activeProcesses, AtomicInteger::get)
                .description("Instances de processus actives")
                .tag("engine", "kogito")
                .register(registry);

        Gauge.builder("loan.process.completed.total", completedProcesses, AtomicLong::get)
                .description("Total processus terminés depuis le démarrage")
                .tag("engine", "kogito")
                .register(registry);

        Gauge.builder("loan.credit.score.average", this,
                m -> scoredApplications.get() > 0 ? (double) totalCreditScore.get() / scoredApplications.get() : 0.0)
                .description("Score crédit moyen (glissant)")
                .register(registry);

        Gauge.builder("kogito.engine.uptime.seconds", this,
                m -> (System.currentTimeMillis() - START_TIME) / 1000.0)
                .description("Uptime du moteur Kogito en secondes")
                .register(registry);
    }

    public static void processStarted()             { activeProcesses.incrementAndGet(); }
    public static void processCompleted()            { activeProcesses.decrementAndGet(); completedProcesses.incrementAndGet(); }
    public static void recordCreditScore(int score)  { totalCreditScore.addAndGet(score); scoredApplications.incrementAndGet(); }
}
