# ================================================================
# start.ps1 — Démarrage PoC Camunda7 → Kogito (Windows)
# ✅ Aucune installation Java/Maven requise
# ✅ Tout le build se fait DANS Docker
#
# Prérequis UNIQUEMENT :
#   - Docker Desktop installé et démarré (6 GB RAM alloués)
#
# Usage :
#   Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
#   .\scripts\windows\start.ps1
#   .\scripts\windows\start.ps1 -NoBuild    # relance sans rebuild
#   .\scripts\windows\start.ps1 -Down       # arrêt
# ================================================================
param(
    [switch]$NoBuild = $false,
    [switch]$Down    = $false,
    [switch]$Help    = $false
)

if ($Help) {
    Write-Host "Usage: .\start.ps1 [-NoBuild] [-Down] [-Help]"
    Write-Host "  (sans option)  : build + démarrage complet"
    Write-Host "  -NoBuild       : démarrage sans rebuild (rapide)"
    Write-Host "  -Down          : arrêt de tous les services"
    exit 0
}

function T($m) { Write-Host "`n══════════════════════════════════" -ForegroundColor Cyan; Write-Host "  $m" -ForegroundColor Cyan; Write-Host "══════════════════════════════════`n" -ForegroundColor Cyan }
function OK($m) { Write-Host "  [OK]  $m" -ForegroundColor Green }
function LOG($m) { Write-Host "  [...]  $m" -ForegroundColor Blue }
function ERR($m) { Write-Host "  [ERR] $m" -ForegroundColor Red; exit 1 }

# Vérifier Docker
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { ERR "Docker Desktop n'est pas installé" }
docker info 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { ERR "Docker Desktop n'est pas démarré. Lancez Docker Desktop d'abord." }
OK "Docker Desktop opérationnel"

# Aller à la racine du projet
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
LOG "Répertoire projet: $root"

# ── Arrêt ─────────────────────────────────────────────────────
if ($Down) {
    T "Arrêt du stack"
    docker-compose down
    OK "Stack arrêté"
    exit 0
}

# ── Démarrage ──────────────────────────────────────────────────
T "PoC Camunda7 → Kogito (self-contained Docker)"
Write-Host "  Tout le build Java/Maven se fait DANS Docker." -ForegroundColor White
Write-Host "  Première exécution : 10-20 min (téléchargement dépendances)" -ForegroundColor Yellow
Write-Host "  Exécutions suivantes : 2-3 min (cache Docker)" -ForegroundColor Green
Write-Host ""

if ($NoBuild) {
    T "Démarrage sans rebuild"
    docker-compose up -d
} else {
    T "Build + Démarrage (multi-stage Docker)"
    LOG "Démarrage infrastructure (PostgreSQL, Kafka, Keycloak)..."
    docker-compose up -d --build postgres-camunda postgres-kogito zookeeper kafka keycloak prometheus grafana jaeger kafka-ui
    
    LOG "Attente services infrastructure (90s max)..."
    $waited = 0
    while ($waited -lt 90) {
        Start-Sleep -Seconds 5; $waited += 5
        $kc = docker-compose ps keycloak 2>$null | Select-String "healthy"
        if ($kc) { OK "Keycloak prêt (${waited}s)"; break }
        Write-Host "  ... attente Keycloak (${waited}s)" -ForegroundColor Gray
    }

    T "Build des applications Java (Maven dans Docker)"
    Write-Host "  Cette étape peut prendre 5-15 min la première fois..." -ForegroundColor Yellow
    docker-compose up -d --build camunda7-app kogito-app
}

T "Attente des applications"
$apps = @(
    @{Name="Camunda 7"; Url="http://localhost:8080/actuator/health"; Timeout=180},
    @{Name="Kogito";    Url="http://localhost:8081/q/health/live";   Timeout=240}
)

foreach ($app in $apps) {
    LOG "Attente $($app.Name)..."
    $start = Get-Date
    $ready = $false
    while (((Get-Date) - $start).TotalSeconds -lt $app.Timeout) {
        try {
            $r = Invoke-WebRequest -Uri $app.Url -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
            if ($r.StatusCode -lt 400) { OK "$($app.Name) prêt !"; $ready = $true; break }
        } catch {}
        $elapsed = [int]((Get-Date) - $start).TotalSeconds
        Write-Host "  ... $($app.Name) démarre ($elapsed/$($app.Timeout)s)" -ForegroundColor Gray
        Start-Sleep -Seconds 8
    }
    if (-not $ready) { Write-Host "  [WARN] $($app.Name) timeout — vérifier : docker-compose logs $($app.Name -replace ' ','')-app" -ForegroundColor Yellow }
}

T "Stack prêt !"
Write-Host ""
Write-Host "  SERVICE              URL                               LOGIN" -ForegroundColor White
Write-Host "  ─────────────────────────────────────────────────────────────" -ForegroundColor Gray
Write-Host "  Camunda 7 Cockpit    http://localhost:8080/camunda    admin/admin123" -ForegroundColor White
Write-Host "  Camunda 7 API        http://localhost:8080/api/loans  —" -ForegroundColor White
Write-Host "  Kogito API           http://localhost:8081/api/loans  —" -ForegroundColor White
Write-Host "  Kogito Swagger       http://localhost:8081/q/swagger-ui" -ForegroundColor White
Write-Host "  Keycloak             http://localhost:8180            admin/admin123" -ForegroundColor White
Write-Host "  Grafana              http://localhost:3000            admin/admin123" -ForegroundColor White
Write-Host "  Prometheus           http://localhost:9090" -ForegroundColor White
Write-Host "  Jaeger               http://localhost:16686" -ForegroundColor White
Write-Host "  Kafka UI             http://localhost:9080" -ForegroundColor White
Write-Host ""
Write-Host "  Commandes utiles:" -ForegroundColor Cyan
Write-Host "    .\scripts\windows\smoke-test.ps1    ← validation rapide" -ForegroundColor Gray
Write-Host "    .\scripts\windows\benchmark.ps1     ← benchmarks" -ForegroundColor Gray
Write-Host "    docker-compose logs -f kogito-app   ← logs live" -ForegroundColor Gray
Write-Host "    docker-compose ps                   ← statut" -ForegroundColor Gray
Write-Host "    .\scripts\windows\start.ps1 -Down   ← arrêt" -ForegroundColor Gray
