# ================================================================
# Kogito / Quarkus — Dockerfile Multi-Stage (Build DANS Docker)
# Aucune installation locale requise : ni Java, ni Maven
# Stage 1 : build Quarkus fast-jar dans Maven officiel
# Stage 2 : runtime JRE minimal
# ================================================================

# ── Stage 1 : BUILD ───────────────────────────────────────────
FROM maven:3.9.6-eclipse-temurin-17 AS builder

WORKDIR /build

# pom.xml en premier → cache des dépendances Quarkus (~300MB)
COPY pom.xml .
RUN mvn dependency:go-offline -q --no-transfer-progress

# Sources
COPY src ./src

# Build Quarkus fast-jar (layout optimisé pour Docker layers)
RUN mvn clean package -DskipTests -q --no-transfer-progress \
    -Dquarkus.package.type=fast-jar

# ── Stage 2 : RUNTIME ─────────────────────────────────────────
FROM eclipse-temurin:17-jre-alpine AS runtime

LABEL maintainer="poc-migration-team"
LABEL description="Kogito Loan Approval — Target Engine (Quarkus)"
LABEL version="1.0.0"

RUN addgroup -S appgroup && adduser -S appuser -G appgroup

WORKDIR /app

# Copier le layout Quarkus fast-jar depuis le builder
# L'ordre des COPY maximise la réutilisation du cache Docker
COPY --from=builder /build/target/quarkus-app/lib/             ./lib/
COPY --from=builder /build/target/quarkus-app/quarkus/         ./quarkus/
COPY --from=builder /build/target/quarkus-app/app/             ./app/
COPY --from=builder /build/target/quarkus-app/quarkus-run.jar  ./quarkus-run.jar

RUN chown -R appuser:appgroup /app
USER appuser

EXPOSE 8080

ENV JAVA_OPTS="-Xms256m -Xmx512m -Djava.security.egd=file:/dev/./urandom"

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar quarkus-run.jar"]
