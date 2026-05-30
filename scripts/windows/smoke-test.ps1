# ================================================================
# smoke-test.ps1 — Validation rapide du stack PoC sur Windows
# ================================================================
$CAMUNDA = "http://localhost:8080"
$KOGITO  = "http://localhost:8081"
$KC      = "http://localhost:8180"
$PASS = 0; $FAIL = 0

function Check($label, $url, $pattern) {
    try {
        $resp = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 8 -ErrorAction Stop
        if ($pattern -and $resp.Content -notmatch $pattern) { throw "Pattern '$pattern' non trouvé" }
        Write-Host "  [OK] $label" -ForegroundColor Green
        $script:PASS++
    } catch {
        Write-Host "  [KO] $label — $_" -ForegroundColor Red
        $script:FAIL++
    }
}

function Post-Check($label, $url, $body) {
    try {
        $resp = Invoke-WebRequest -Uri $url -Method POST `
            -ContentType "application/json" -Body $body `
            -UseBasicParsing -TimeoutSec 10 -ErrorAction Stop
        $data = $resp.Content | ConvertFrom-Json
        Write-Host "  [OK] $label → instanceId: $($data.processInstanceId)" -ForegroundColor Green
        $script:PASS++
        return $data.processInstanceId
    } catch {
        Write-Host "  [KO] $label — $_" -ForegroundColor Yellow
        $script:FAIL++
        return $null
    }
}

Write-Host "`n══ Smoke Tests ══`n" -ForegroundColor Cyan

# ── Camunda 7 ─────────────────────────────────────────────────
Write-Host "Camunda 7 (port 8080)" -ForegroundColor White
Check "Health UP"           "$CAMUNDA/actuator/health"    '"status":"UP"'
Check "Prometheus metrics"  "$CAMUNDA/actuator/prometheus" "jvm_memory"
Check "REST API alive"      "$CAMUNDA/engine-rest/engine" "name"

$c7Body = '{"applicantId":"SMOKE-C7-WIN","applicantName":"Windows User","requestedAmount":100000,"loanPurpose":"HOME"}'
$c7Id   = Post-Check "Démarrage processus Camunda 7" "$CAMUNDA/api/loans" $c7Body
if ($c7Id) {
    Start-Sleep -Seconds 2
    Check "Statut instance C7" "$CAMUNDA/api/loans/$c7Id/status" "instanceId"
}

Write-Host ""

# ── Kogito ────────────────────────────────────────────────────
Write-Host "Kogito / Quarkus (port 8081)" -ForegroundColor White
Check "Health live"    "$KOGITO/q/health/live"  '"status":"UP"'
Check "Health ready"   "$KOGITO/q/health/ready" '"status":"UP"'
Check "Metrics Micrometer" "$KOGITO/q/metrics"  "jvm_memory"

$kgBody = '{"applicantId":"SMOKE-KG-WIN","applicantName":"Kogito Windows","email":"win@poc.local","requestedAmount":80000,"loanPurpose":"HOME_PURCHASE"}'
$kgId   = Post-Check "Démarrage processus Kogito" "$KOGITO/api/loans" $kgBody
if ($kgId) {
    Start-Sleep -Seconds 2
    Check "Statut instance Kogito" "$KOGITO/api/loans/$kgId/status" "instanceId"
}

Write-Host ""

# ── Infrastructure ────────────────────────────────────────────
Write-Host "Infrastructure" -ForegroundColor White
Check "Keycloak health"  "$KC/health/ready"           '"status":"UP"'
Check "Prometheus UP"    "http://localhost:9090/-/ready" $null
Check "Grafana UP"       "http://localhost:3000/api/health" "database"
Check "Kafka UI UP"      "http://localhost:9080"        $null
Check "Jaeger UI UP"     "http://localhost:16686"       $null

# ── Résumé ────────────────────────────────────────────────────
Write-Host ""
$total = $PASS + $FAIL
if ($FAIL -eq 0) {
    Write-Host "══ RÉSULTATS : $PASS/$total tests OK ══" -ForegroundColor Green
    Write-Host "Stack PoC opérationnel !" -ForegroundColor Green
} else {
    Write-Host "══ RÉSULTATS : $PASS/$total OK | $FAIL échoués ══" -ForegroundColor Yellow
    Write-Host "Vérifier : docker-compose ps" -ForegroundColor Yellow
}
