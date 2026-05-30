# ================================================================
# Camunda 7 — Dockerfile Multi-Stage (Build DANS Docker)
# Aucune installation locale requise : ni Java, ni Maven
# Stage 1 : build Maven complet dans un container Maven officiel
# Stage 2 : runtime JRE minimal
# ================================================================

# ── Stage 1 : BUILD ───────────────────────────────────────────
FROM maven:3.9.6-eclipse-temurin-17 AS builder

WORKDIR /build

# Copier le pom.xml en premier pour profiter du cache Maven
COPY pom.xml .

# Télécharger toutes les dépendances (couche cachée séparément)
RUN mvn dependency:go-offline -q --no-transfer-progress

# Copier les sources
COPY src ./src

# Build sans tests (les tests tournent séparément en CI)
RUN mvn clean package -DskipTests -q --no-transfer-progress

# ── Stage 2 : RUNTIME ─────────────────────────────────────────
FROM eclipse-temurin:17-jre-alpine AS runtime

LABEL maintainer="poc-migration-team"
LABEL description="Camunda 7 Loan Approval — Source Engine"
LABEL version="1.0.0"

# Utilisateur non-root (sécurité)
RUN addgroup -S appgroup && adduser -S appuser -G appgroup

WORKDIR /app

# Copier uniquement le JAR depuis le stage builder
COPY --from=builder /build/target/*.jar app.jar

RUN chown -R appuser:appgroup /app
USER appuser

EXPOSE 8080

ENV JAVA_OPTS="-Xms256m -Xmx512m -Djava.security.egd=file:/dev/./urandom"

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
