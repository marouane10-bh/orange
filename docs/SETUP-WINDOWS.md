# Guide d'installation Windows — PoC Camunda 7 → Kogito

> Guide complet pour faire tourner le PoC sur Windows 10/11  
> Temps estimé : 30 min (première installation) / 5 min (démarrage ultérieur)

---

## 1. Prérequis système

| Requis           | Minimum        | Recommandé     |
|------------------|----------------|----------------|
| Windows          | 10 64-bit      | 11 64-bit      |
| RAM              | 8 GB           | 16 GB          |
| Espace disque    | 10 GB          | 20 GB          |
| CPU              | 4 cœurs        | 8 cœurs        |

---

## 2. Installation des outils (une seule fois)

### Option A — Tout avec winget (recommandé)

Ouvrir **PowerShell en administrateur** :

```powershell
# Activer winget (normalement déjà présent sur Windows 11)
winget --version

# Docker Desktop (arrêter et relancer le PC après)
winget install Docker.DockerDesktop

# Java 17 (Eclipse Temurin)
winget install EclipseAdoptium.Temurin.17.JDK

# Maven
winget install Apache.Maven

# Git
winget install Git.Git

# jq (parsing JSON dans le terminal)
winget install jqlang.jq

# Optionnel : VS Code avec extension Kogito
winget install Microsoft.VisualStudioCode
```

### Option B — Installation manuelle

| Outil         | URL de téléchargement                              |
|---------------|----------------------------------------------------|
| Docker Desktop| https://www.docker.com/products/docker-desktop/    |
| Java 17 JDK   | https://adoptium.net/temurin/releases/?version=17  |
| Maven 3.9+    | https://maven.apache.org/download.cgi              |
| Git           | https://git-scm.com/download/win                   |

---

## 3. Configuration Docker Desktop

Après installation de Docker Desktop :

1. Lancer Docker Desktop (icône dans la barre des tâches)
2. **Settings → General** : activer "Use WSL 2 based engine"
3. **Settings → Resources → Memory** : mettre **6 GB minimum**
4. **Settings → Resources → CPUs** : mettre **4 minimum**
5. Cliquer "Apply & Restart"
6. Attendre que Docker affiche "Docker Desktop is running"

---

## 4. Extraire le projet

```powershell
# Créer un dossier de travail
mkdir C:\demo
cd C:\demo

# Extraire le ZIP (ou via clic droit → Extraire tout)
Expand-Archive -Path "camunda-kogito-poc.zip" -DestinationPath "C:\demo"
cd C:\demo\camunda-kogito-poc
```

---

## 5. Politique d'exécution PowerShell

```powershell
# Autoriser l'exécution des scripts pour la session en cours
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
```

---

## 6. Premier démarrage (build complet ~10-15 min)

```powershell
cd C:\demo\camunda-kogito-poc

# Lancer le setup complet : build Maven + Docker + smoke tests
.\scripts\windows\setup.ps1
```

> **Note** : Le premier build télécharge ~400 MB de dépendances Maven  
> et ~2 GB d'images Docker. Faire ça la veille du jury !

---

## 7. Démarrage rapide (sans rebuild ~3-5 min)

```powershell
cd C:\demo\camunda-kogito-poc

# Option 1 : via script PowerShell
.\scripts\windows\setup.ps1 -SkipBuild

# Option 2 : directement avec Docker Compose
docker-compose up -d
```

---

## 8. Vérifier que tout fonctionne

```powershell
# Voir l'état des containers
docker-compose ps

# Smoke tests rapides
.\scripts\windows\smoke-test.ps1
```

Tous les services doivent afficher **[OK]** en vert.

---

## 9. Accès aux interfaces

| Interface           | URL                                       | Login          |
|---------------------|-------------------------------------------|----------------|
| Camunda 7 Cockpit   | http://localhost:8080/camunda/app/cockpit | admin/admin123 |
| Kogito Health       | http://localhost:8081/q/health            | —              |
| Keycloak Admin      | http://localhost:8180                     | admin/admin123 |
| Grafana             | http://localhost:3000                     | admin/admin123 |
| Prometheus          | http://localhost:9090                     | —              |
| Jaeger              | http://localhost:16686                    | —              |
| Kafka UI            | http://localhost:9080                     | —              |

---

## 10. Commandes Windows quotidiennes

```powershell
# ── Démarrer ──────────────────────────────────────────────────
cd C:\demo\camunda-kogito-poc
docker-compose up -d

# ── Voir les logs en temps réel ────────────────────────────────
docker-compose logs -f kogito-app
docker-compose logs -f camunda7-app

# ── Statut des containers ──────────────────────────────────────
docker-compose ps

# ── Tester une demande de prêt (Camunda 7) ─────────────────────
$body = '{"applicantId":"TEST-001","applicantName":"Test","requestedAmount":100000,"loanPurpose":"HOME"}'
Invoke-RestMethod -Uri "http://localhost:8080/api/loans" -Method POST -ContentType "application/json" -Body $body

# ── Tester une demande de prêt (Kogito) ────────────────────────
$body = '{"applicantId":"TEST-001","applicantName":"Test","email":"t@test.com","requestedAmount":100000,"loanPurpose":"HOME_PURCHASE"}'
Invoke-RestMethod -Uri "http://localhost:8081/api/loans" -Method POST -ContentType "application/json" -Body $body

# ── Benchmarks ─────────────────────────────────────────────────
.\scripts\windows\benchmark.ps1

# ── Tests de charge ────────────────────────────────────────────
.\scripts\windows\load-test.ps1 -CountPerScenario 30

# ── Arrêter proprement ─────────────────────────────────────────
.\scripts\windows\teardown.ps1

# ── Arrêter ET supprimer les volumes ───────────────────────────
.\scripts\windows\teardown.ps1 -RemoveVolumes
```

---

## 11. Dépannage courant

### Docker Desktop ne démarre pas
```powershell
# Redémarrer le service Docker
Restart-Service docker
# Ou : ouvrir "Services" → Docker Desktop Service → Redémarrer
```

### Ports déjà utilisés
```powershell
# Identifier quel processus utilise le port 8080
netstat -ano | findstr :8080
taskkill /PID <PID> /F
```

### Build Maven échoue (proxy d'entreprise)
```powershell
# Configurer le proxy Maven dans %USERPROFILE%\.m2\settings.xml
# Ou passer via les args :
mvn package -DskipTests -Dhttp.proxyHost=proxy.company.com -Dhttp.proxyPort=3128
```

### Container "Unhealthy"
```powershell
# Voir les logs du container en erreur
docker-compose logs --tail=50 <nom-du-service>
# Redémarrer ce service
docker-compose restart <nom-du-service>
```

### Keycloak ne démarre pas (prend trop de temps)
```powershell
# Attendre jusqu'à 3 minutes — Keycloak est lent au premier démarrage
# Suivre les logs :
docker-compose logs -f keycloak
# Chercher : "Keycloak 24.x started in"
```

### Mémoire insuffisante
```powershell
# Vérifier la mémoire disponible Docker
docker system info | findstr Memory
# Si < 4GB → augmenter dans Docker Desktop Settings → Resources → Memory
```

---

## 12. Reset complet

```powershell
# Arrêter tout et supprimer les volumes
.\scripts\windows\teardown.ps1 -RemoveVolumes

# Supprimer les images Docker du PoC
docker rmi localhost:5000/camunda7-loan:1.0.0-SNAPSHOT 2>$null
docker rmi localhost:5000/poc/kogito-loan-process:1.0.0-SNAPSHOT 2>$null

# Nettoyer Docker (toutes images/containers non utilisés)
docker system prune -f

# Recommencer depuis zéro
.\scripts\windows\setup.ps1
```
