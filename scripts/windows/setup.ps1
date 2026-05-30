# ================================================================
# setup.ps1 — PoC Camunda7 → Kogito — Windows PowerShell
# Equivalent complet de scripts/setup.sh pour Windows
#
# Usage (PowerShell Admin):
#   Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
#   .\scripts\windows\setup.ps1
#   .\scripts\windows\setup.ps1 -SkipBuild
#   .\scripts\windows\setup.ps1 -ComposeOnly
# ================================================================
param(
    [switch]$SkipBuild = $false,
    [switch]$ComposeOnly = $true,
    [switch]$Help = $false
)

if ($Help) {
    Write-Host "Usage: .\setup.ps1 [-SkipBuild] [-ComposeOnly] [-Help]"
    exit 0
}

# ── Couleurs ─────────────────────────────────────────────────
function Write-Title($msg) {
    Write-Host "`n══════════════════════════════════════" -ForegroundColor Cyan
    Write-Host "  $msg" -ForegroundColor Cyan -BackgroundColor Black
    Write-Host "══════════════════════════════════════`n" -ForegroundColor Cyan
}
function Write-Log($msg)   { Write-Host "[INFO]  $msg" -ForegroundColor Blue }
function Write-Ok($msg)    { Write-Host "[OK]    $msg" -ForegroundColor Green }
function Write-Warn($msg)  { Write-Host "[WARN]  $msg" -ForegroundColor Yellow }
function Write-Err($msg)   { Write-Host "[ERROR] $msg" -ForegroundColor Red; exit 1 }

# ── Banner ────────────────────────────────────────────────────
Write-Title "Camunda 7 → Kogito Migration PoC (Windows)"
Write-Host "  SkipBuild : $SkipBuild"
Write-Host "  PowerShell: $($PSVersionTable.PSVersion)"
Write-Host ""

# ── Variables de chemin ───────────────────────────────────────
$ProjectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $ProjectRoot) { $ProjectRoot = (Get-Location).Path }
Set-Location $ProjectRoot
Write-Log "Project root: $ProjectRoot"

# ── Étape 1 : Prérequis ───────────────────────────────────────
Write-Title "ÉTAPE 1 — Vérification des prérequis"

function Check-Command($cmd, $desc) {
    if (Get-Command $cmd -ErrorAction SilentlyContinue) {
        Write-Ok "$desc trouvé ($cmd)"
    } else {
        Write-Err "$desc est requis. Installer avec : winget install $desc"
    }
}

Check-Command "docker"         "Docker Desktop"
Check-Command "docker-compose" "Docker Compose"
Check-Command "java"           "Java JDK"
Check-Command "mvn"            "Apache Maven"

# Vérifier Java 17+
$javaVer = (java -version 2>&1 | Select-String '"(\d+)' | ForEach-Object { $_.Matches[0].Groups[1].Value })
if ([int]$javaVer -lt 17) { Write-Err "Java 17+ requis. Trouvé: Java $javaVer" }
Write-Ok "Java $javaVer détecté"

# Vérifier ressources Docker
Write-Log "Vérification Docker Desktop..."
docker info 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Err "Docker Desktop n'est pas démarré. Lancer Docker Desktop d'abord." }
Write-Ok "Docker Desktop opérationnel"

# ── Étape 2 : Build Maven ────────────────────────────────────
Write-Title "ÉTAPE 2 — Build des applications Maven"

if ($SkipBuild) {
    Write-Warn "Build ignoré (--SkipBuild)"
} else {
    Write-Log "Build Camunda 7..."
    Push-Location "$ProjectRoot\camunda7"
    & mvn clean package -DskipTests -q
    if ($LASTEXITCODE -ne 0) { Pop-Location; Write-Err "Build Camunda 7 échoué" }
    Pop-Location
    Write-Ok "Camunda 7 buildé"

    Write-Log "Build Kogito / Quarkus..."
    Push-Location "$ProjectRoot\kogito"
    & mvn clean package -DskipTests -q
    if ($LASTEXITCODE -ne 0) { Pop-Location; Write-Err "Build Kogito échoué" }
    Pop-Location
    Write-Ok "Kogito buildé"
}

# ── Étape 3 : Registre local ─────────────────────────────────
Write-Title "ÉTAPE 3 — Registre de containers local"

$regRunning = docker ps --filter "name=local-registry" --format "{{.Names}}" 2>&1
if ($regRunning -notmatch "local-registry") {
    Write-Log "Démarrage du registre local sur :5000..."
    docker network create poc-network 2>&1 | Out-Null
    docker run -d -p 5000:5000 --name local-registry --restart unless-stopped registry:2 2>&1 | Out-Null
    Start-Sleep -Seconds 2
    Write-Ok "Registre local démarré"
} else {
    Write-Ok "Registre local déjà actif"
}

# ── Étape 4 : Images Docker ───────────────────────────────────
Write-Title "ÉTAPE 4 — Build et push des images Docker"

if (-not $SkipBuild) {
    Write-Log "Build image Camunda 7..."
    docker build -t localhost:5000/camunda7-loan:1.0.0-SNAPSHOT `
        -f "$ProjectRoot\camunda7\Dockerfile" "$ProjectRoot\camunda7"
    docker push localhost:5000/camunda7-loan:1.0.0-SNAPSHOT
    Write-Ok "Image Camunda 7 poussée"

    Write-Log "Build image Kogito..."
    docker build -t localhost:5000/poc/kogito-loan-process:1.0.0-SNAPSHOT `
        -f "$ProjectRoot\kogito\Dockerfile" "$ProjectRoot\kogito"
    docker push localhost:5000/poc/kogito-loan-process:1.0.0-SNAPSHOT
    Write-Ok "Image Kogito poussée"
} else {
    Write-Warn "Images non reconstruites (--SkipBuild)"
}

# ── Étape 5 : Infrastructure ──────────────────────────────────
Write-Title "ÉTAPE 5 — Démarrage de l'infrastructure"

Write-Log "Démarrage PostgreSQL, Kafka, Keycloak..."
docker-compose up -d postgres-camunda postgres-kogito zookeeper kafka keycloak

Write-Log "Attente PostgreSQL (Camunda)..."
& "$ProjectRoot\scripts\windows\wait-for-port.ps1" -Host "localhost" -Port 5432 -Label "PostgreSQL Camunda" -TimeoutSec 120

Write-Log "Attente PostgreSQL (Kogito)..."
& "$ProjectRoot\scripts\windows\wait-for-port.ps1" -Host "localhost" -Port 5433 -Label "PostgreSQL Kogito" -TimeoutSec 120

Write-Log "Attente Kafka..."
& "$ProjectRoot\scripts\windows\wait-for-port.ps1" -Host "localhost" -Port 9092 -Label "Kafka" -TimeoutSec 120

Write-Log "Démarrage monitoring..."
docker-compose up -d prometheus grafana jaeger kafka-ui

Write-Log "Attente Keycloak (60-90s)..."
& "$ProjectRoot\scripts\windows\wait-for-http.ps1" -Url "http://localhost:8180/health/ready" -Label "Keycloak" -TimeoutSec 180

Write-Log "Démarrage des applications..."
docker-compose up -d camunda7-app kogito-app

Write-Log "Attente Camunda 7..."
& "$ProjectRoot\scripts\windows\wait-for-http.ps1" -Url "http://localhost:8080/actuator/health" -Label "Camunda 7" -TimeoutSec 180

Write-Log "Attente Kogito..."
& "$ProjectRoot\scripts\windows\wait-for-http.ps1" -Url "http://localhost:8081/q/health/ready" -Label "Kogito" -TimeoutSec 180

# ── Étape 6 : Smoke tests ─────────────────────────────────────
Write-Title "ÉTAPE 6 — Smoke Tests"
& "$ProjectRoot\scripts\windows\smoke-test.ps1"

# ── Terminé ───────────────────────────────────────────────────
Write-Title "Stack PoC prête !"
Write-Host "  Camunda 7 App    : http://localhost:8080" -ForegroundColor White
Write-Host "  Camunda Cockpit  : http://localhost:8080/camunda  (admin/admin123)" -ForegroundColor White
Write-Host "  Kogito App       : http://localhost:8081" -ForegroundColor White
Write-Host "  Keycloak Admin   : http://localhost:8180  (admin/admin123)" -ForegroundColor White
Write-Host "  Grafana          : http://localhost:3000  (admin/admin123)" -ForegroundColor White
Write-Host "  Prometheus       : http://localhost:9090" -ForegroundColor White
Write-Host "  Jaeger Tracing   : http://localhost:16686" -ForegroundColor White
Write-Host "  Kafka UI         : http://localhost:9080" -ForegroundColor White
Write-Host ""
Write-Host "  Commandes suivantes:" -ForegroundColor Cyan
Write-Host "    .\scripts\windows\smoke-test.ps1     # validation rapide" -ForegroundColor Gray
Write-Host "    .\scripts\windows\benchmark.ps1      # benchmarks perf" -ForegroundColor Gray
Write-Host "    .\scripts\windows\teardown.ps1       # tout arrêter" -ForegroundColor Gray
