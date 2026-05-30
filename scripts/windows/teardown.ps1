# teardown.ps1 — Arrêt propre de tous les services PoC
param([switch]$RemoveVolumes = $false)

Write-Host "[TEARDOWN] Arrêt du stack Docker Compose..." -ForegroundColor Yellow
if ($RemoveVolumes) {
    docker-compose down -v --remove-orphans
} else {
    docker-compose down --remove-orphans
}

Write-Host "[TEARDOWN] Suppression du registre local..." -ForegroundColor Yellow
docker rm -f local-registry 2>$null

Write-Host "[TEARDOWN] Suppression du réseau poc-network..." -ForegroundColor Yellow
docker network rm poc-network 2>$null

Write-Host "[DONE] Tous les services PoC arrêtés." -ForegroundColor Green
if (-not $RemoveVolumes) {
    Write-Host "  Note: les volumes de données sont conservés." -ForegroundColor Gray
    Write-Host "  Pour tout supprimer : .\teardown.ps1 -RemoveVolumes" -ForegroundColor Gray
}
