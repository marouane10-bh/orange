# Guide de présentation — Jury PoC Migration

> Document de référence pour la démo devant le jury  
> Durée totale recommandée : 45 minutes  
> Format : démo live + questions-réponses

---

## Plan de présentation

| Phase | Durée | Contenu |
|-------|-------|---------|
| Introduction | 5 min | Contexte, backlog, objectifs du PoC |
| Architecture | 5 min | Schéma cible, décisions techniques (ADR) |
| Demo Camunda 7 | 8 min | Moteur source — processus, cockpit, métriques |
| Demo Kogito | 10 min | Moteur cible — BPMN migré, Kafka, OIDC |
| Observabilité | 7 min | Grafana, Prometheus, Jaeger |
| Benchmarks live | 7 min | Comparaison perf en direct |
| Q&A | 3 min | Réponses aux questions |

---

## PHASE 1 — Introduction (5 min)

### Ce que vous dites

> "Ce PoC répond à la problématique du backlog : migrer un moteur de processus  
> Camunda 7 (EOL) vers Kogito sur Quarkus, déployé sur Kubernetes.  
> L'objectif est de valider la faisabilité et mesurer les performances."

### Ce que vous montrez

- Ouvrir le backlog PDF → montrer les 3 Epics
- Pointer : Epic 1 (Discovery), Epic 2 (Platform), Epic 3 (Migration Factory)
- Dire : "Ce PoC implémente les 9 stories du backlog sur un cas concret :  
  l'approbation de prêt bancaire."

### Points clés à mentionner

- Processus métier : validation → scoring crédit → décision auto/manuelle → notification
- Coexistence des deux moteurs pendant la migration
- 59 fichiers produits : code Java, BPMN, DMN, K8s, Helm, monitoring, outils de migration

---

## PHASE 2 — Architecture (5 min)

### Ce que vous montrez

Ouvrir `docs/ARCHITECTURE.md` → parcourir les 8 ADR

**Décisions clés à expliquer :**

| ADR | Décision | Pourquoi |
|-----|----------|----------|
| ADR-001 | Kogito vs Camunda 8 vs Flowable | Open source, empreinte mémoire, Quarkus natif |
| ADR-002 | PostgreSQL JDBC | Même tech que C7, opérateurs K8s matures |
| ADR-003 | External Tasks → CloudEvents Kafka | Élimine le polling, event-driven |
| ADR-004 | Keycloak OIDC | SSO centralisé, rôles métier (loan-officer) |
| ADR-006 | Coexistence New/Old | Zéro downtime, rollback possible |

### Schéma à dessiner (tableau blanc)

```
[Client] → [API Gateway]
               ↓ nouvelles instances
          [Kogito (K8s)]  ←→  [Kafka]  ←→  [Credit Bureau]
               ↓                               ↑
          [PostgreSQL]     [Keycloak OIDC]
               
[Client] → (anciennes instances) → [Camunda 7 (K8s)]
```

---

## PHASE 3 — Demo Camunda 7 (8 min)

### Script

1. **"Voici l'état avant migration"** → ouvrir http://localhost:8080/camunda
2. Cockpit → loan-approval → montrer le BPMN au jury
3. **"Je soumets une demande via l'API REST"** → exécuter dans PowerShell :

```powershell
$body = '{"applicantId":"JURY-C7-001","applicantName":"Jury Member","requestedAmount":150000,"loanPurpose":"HOME"}'
$r = Invoke-RestMethod -Uri "http://localhost:8080/api/loans" -Method POST -ContentType "application/json" -Body $body
Write-Host "Instance ID: $($r.processInstanceId)"
```

4. Retourner dans Cockpit → montrer l'instance en cours → variables (creditScore, finalDecision)
5. **"Les métriques sont dans Prometheus"** → http://localhost:8080/actuator/prometheus
6. **"Problème clé : le Credit Scoring est un External Task — il poll toutes les 5s"**

### Points à expliquer

- **Java Delegates** : couplés au moteur, variables non typées, sérialisation Java risquée
- **External Task Worker** : polling HTTP → overhead réseau, latence variable
- **Camunda History FULL** : tables ACT_HI_* volumineuses, requêtes SQL lentes
- **Identity intégrée** : gestion users dans Camunda → silo, pas de SSO

---

## PHASE 4 — Demo Kogito (10 min)

### Script

1. **"Voici l'architecture cible"** → ouvrir http://localhost:8081/q/health
2. Montrer le health check → db UP, kafka UP, keycloak UP
3. **"Je soumets la même demande"** :

```powershell
$body = '{"applicantId":"JURY-KG-001","applicantName":"Jury Member","email":"jury@poc.local","requestedAmount":150000,"loanPurpose":"HOME_PURCHASE"}'
$r = Invoke-RestMethod -Uri "http://localhost:8081/api/loans" -Method POST -ContentType "application/json" -Body $body
Write-Host "Instance Kogito: $($r.processInstanceId)"
```

4. **"Regardons Kafka"** → http://localhost:9080 → Topics → credit-scoring-request
   - *"Au lieu du polling, Kogito publie un CloudEvent sur Kafka"*
   - *"Le consumer répond sur credit-scoring-response — zéro polling"*

5. **"La sécurité est via Keycloak"** → obtenir un JWT :

```powershell
$token = (Invoke-RestMethod -Uri "http://localhost:8180/realms/loan-poc/protocol/openid-connect/token" `
    -Method POST -ContentType "application/x-www-form-urlencoded" `
    -Body "client_id=loan-frontend&grant_type=password&username=officer1&password=password123").access_token
Write-Host "Token: $($token.Substring(0,50))..."
```

6. Ouvrir jwt.io → décoder le token → montrer `"roles": ["loan-officer"]`
7. **"Un appel sans token → 401"** :

```powershell
Invoke-WebRequest -Uri "http://localhost:8081/api/loans/xxx/review" -ErrorAction SilentlyContinue
# HTTP 401 attendu
```

### Points différenciateurs à expliquer

| Camunda 7 (avant) | Kogito (après) |
|-------------------|----------------|
| `JavaDelegate` couplé au moteur | CDI `@ApplicationScoped` — testable seul |
| Variables `Object` (sérialisation Java) | POJO JSON — versionnage, migration facile |
| External Task polling /5s | `@Incoming` Kafka — push event-driven |
| Camunda Identity interne | Keycloak OIDC — SSO partagé |
| Tables ACT_HI_* opaques | Data Index GraphQL + loan_audit_trail SQL |
| Spring Boot ~500MB heap | Quarkus ~150MB heap (même charge) |

---

## PHASE 5 — Observabilité (7 min)

### Script

1. **Grafana** → http://localhost:3000 → Dashboard "Migration PoC"
   - Panel "Throughput" : comparer les deux courbes
   - Panel "JVM Memory" : montrer la différence de heap
   - Panel "Credit Scoring Distribution" : pie chart des scores

2. **Prometheus** → http://localhost:9090/graph
   - Coller : `sum by (application) (jvm_memory_used_bytes{area="heap"})`
   - *"Kogito consomme ~40% moins de RAM — économie directe sur les coûts K8s"*

3. **Jaeger** → http://localhost:16686
   - Service: kogito-loan-process → Find Traces
   - Cliquer une trace → montrer le span end-to-end

4. **Alertes** → http://localhost:9090/alerts
   - Montrer les règles : KogitoProcessHighErrorRate, KafkaConsumerLagHigh...

### Chiffres à annoncer (théoriques, basés sur benchmarks CNCF)

| Métrique | Camunda 7 | Kogito JVM | Amélioration |
|----------|-----------|------------|--------------|
| Startup time | 8-12s | 3-5s | 2-3x plus rapide |
| Heap mémoire | ~500MB | ~150MB | -70% |
| Latence polling | 0-5000ms | ~10ms | 500x |
| Throughput (20 threads) | ~50 req/s | ~120 req/s | 2.4x |

---

## PHASE 6 — Benchmarks live (7 min)

### Script

```powershell
# Lancer le benchmark en direct
.\scripts\windows\benchmark.ps1 -Requests 30

# Ou manuellement — montrer le chronomètre Camunda 7
$start = Get-Date
for ($i=1; $i -le 30; $i++) {
    $b = "{`"applicantId`":`"LIVE-C7-$i`",`"applicantName`":`"Live`",`"requestedAmount`":100000,`"loanPurpose`":`"HOME`"}"
    Invoke-WebRequest -Uri "http://localhost:8080/api/loans" -Method POST -ContentType "application/json" -Body $b -UseBasicParsing | Out-Null
}
Write-Host "Camunda 7 : $([math]::Round(((Get-Date) - $start).TotalSeconds, 1))s"

# Puis Kogito
$start = Get-Date
for ($i=1; $i -le 30; $i++) {
    $b = "{`"applicantId`":`"LIVE-KG-$i`",`"applicantName`":`"Live`",`"email`":`"l@poc.local`",`"requestedAmount`":100000,`"loanPurpose`":`"HOME_PURCHASE`"}"
    Invoke-WebRequest -Uri "http://localhost:8081/api/loans" -Method POST -ContentType "application/json" -Body $b -UseBasicParsing | Out-Null
}
Write-Host "Kogito    : $([math]::Round(((Get-Date) - $start).TotalSeconds, 1))s"
```

Retourner dans Grafana → les graphes se mettent à jour en live.

---

## Réponses aux questions fréquentes

**"Pourquoi Kogito et pas Camunda 8 ?"**
> ADR-001 : Kogito est 100% open source (Apache 2.0), fonctionne nativement sur Quarkus/K8s, empreinte mémoire ~150MB vs 500MB+. Camunda 8 Cloud impose un vendor lock-in fort et un coût SaaS.

**"Comment gérez-vous les instances en cours pendant la migration ?"**
> Pattern "New on Kogito / Old on Camunda" (ADR-006 + CoexistenceRouter.java) :  
> le routeur envoie les nouvelles demandes vers Kogito, les instances existantes restent sur Camunda 7 jusqu'à leur fin naturelle. Rollback automatique si Kogito est indisponible.

**"Les données historiques Camunda sont-elles migrées ?"**
> Oui, via DataMigrationTool.java : lit ACT_HI_PROCINST + ACT_HI_VARINST, transforme en JSON, insère dans loan_audit_trail (Kogito). Idempotent, mode dry-run disponible.

**"Comment scalez-vous Kogito ?"**
> HorizontalPodAutoscaler K8s : minReplicas=2, maxReplicas=10, seuil CPU 70%.  
> Kogito est stateless (état en PostgreSQL), donc scale horizontal natif.

**"La sécurité est-elle production-ready ?"**
> PoC : OIDC JWT opérationnel, RBAC K8s, NetworkPolicies, Secrets K8s.  
> Production : External Secrets Operator (Vault/AWS SM), TLS Let's Encrypt, rotation automatique.

**"Pourquoi PostgreSQL et pas MongoDB pour Kogito ?"**
> ADR-002 : même stack que Camunda 7 (PostgreSQL), opérateurs K8s matures (CloudNativePG), transactions ACID pour la cohérence des instances de processus.

**"C'est quoi la DMN ?"**
> credit-scoring.dmn : table de décision externalisée (APPROVED/MANUAL_REVIEW/REJECTED selon score, montant, objet). Lisible par les métiers sans Java, versionnée indépendamment du code.

---

## Checklist avant de commencer

- [ ] Docker Desktop lancé (icône verte dans la barre des tâches)
- [ ] `docker-compose ps` → tous les services "healthy"
- [ ] Navigateur ouvert sur les 6 onglets (Camunda, Kogito, Keycloak, Grafana, Kafka UI, Jaeger)
- [ ] PowerShell Admin ouvert dans le répertoire du projet
- [ ] `smoke-test.ps1` → tout OK
- [ ] Grafana chargé avec le dashboard Migration PoC

---

## En cas de problème pendant la démo

```powershell
# Un service est tombé → redémarrer
docker-compose restart <service>

# Tout vérifier rapidement
docker-compose ps

# Relancer les smoke tests
.\scripts\windows\smoke-test.ps1

# Logs du service en erreur
docker-compose logs --tail=30 <service>
```
