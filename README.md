# PoC — Migration Camunda 7 → Kogito / Quarkus / Kubernetes

## Démarrage en 2 commandes (Windows)

```powershell
# 1. Autoriser les scripts PowerShell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass

# 2. Lancer le PoC (build Maven dans Docker — aucun prérequis Java/Maven local)
.\scripts\windows\start.ps1
```

> **Premier lancement** : 10-20 min (téléchargement des dépendances Maven + images Docker)  
> **Relances suivantes** : 2-3 min (tout est en cache Docker)

## Prérequis UNIQUEMENT

- **Docker Desktop** avec ≥ 6 GB RAM alloués  
- Aucune installation Java, Maven ou autre outil requis

## URLs après démarrage

| Service | URL | Login |
|---------|-----|-------|
| Camunda 7 Cockpit | http://localhost:8080/camunda | admin/admin123 |
| Kogito API + Swagger | http://localhost:8081/q/swagger-ui | — |
| Keycloak | http://localhost:8180 | admin/admin123 |
| Grafana | http://localhost:3000 | admin/admin123 |
| Prometheus | http://localhost:9090 | — |
| Jaeger | http://localhost:16686 | — |
| Kafka UI | http://localhost:9080 | — |

## Commandes utiles

```powershell
# Validation rapide
.\scripts\windows\smoke-test.ps1

# Benchmarks Camunda 7 vs Kogito
.\scripts\windows\benchmark.ps1

# Tests de charge
.\scripts\windows\load-test.ps1

# Logs en temps réel
docker-compose logs -f kogito-app
docker-compose logs -f camunda7-app

# Statut
docker-compose ps

# Arrêt
.\scripts\windows\start.ps1 -Down

# Arrêt + suppression données
docker-compose down -v
```

## Tests API rapides (PowerShell)

```powershell
# Soumettre une demande de prêt (Camunda 7)
$b = '{"applicantId":"DEMO-001","applicantName":"Ahmed","requestedAmount":150000,"loanPurpose":"HOME"}'
Invoke-RestMethod -Uri http://localhost:8080/api/loans -Method POST -ContentType application/json -Body $b

# Soumettre une demande de prêt (Kogito)
$b = '{"applicantId":"DEMO-001","applicantName":"Ahmed","email":"a@poc.local","requestedAmount":150000,"loanPurpose":"HOME_PURCHASE"}'
Invoke-RestMethod -Uri http://localhost:8081/api/loans -Method POST -ContentType application/json -Body $b
```

## Architecture

```
Docker Compose (self-contained)
├── camunda7-app   : Spring Boot + Camunda 7.20  (port 8080) — construit DANS Docker
├── kogito-app     : Quarkus 3.8 + REST API       (port 8081) — construit DANS Docker
├── postgres-camunda : PostgreSQL 15              (port 5432)
├── postgres-kogito  : PostgreSQL 15              (port 5433)
├── kafka            : Confluent Kafka 7.6        (port 9092)
├── keycloak         : Keycloak 24                (port 8180)
├── prometheus       : Prometheus 2.51            (port 9090)
├── grafana          : Grafana 10.4               (port 3000)
├── jaeger           : Jaeger 1.57                (port 16686)
└── kafka-ui         : Kafka UI                   (port 9080)
```

## Documentation

- `docs/README.md` — Documentation technique complète
- `docs/ARCHITECTURE.md` — 8 ADR (Architecture Decision Records)
- `docs/MIGRATION-GUIDE.md` — Guide de migration Camunda 7 → Kogito
- `docs/JURY-PRESENTATION.md` — Script de présentation jury
- `docs/PERFORMANCE-REPORT.md` — Template rapport benchmark
- `docs/SETUP-WINDOWS.md` — Guide détaillé installation Windows
