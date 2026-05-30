# ================================================================
# load-test.ps1 — Tests de charge Windows (Epic 1.2)
# Scénarios : approbation auto, manuel, rejet, charge mixte
# ================================================================
param(
    [int]$CountPerScenario = 20,
    [string]$ResultsDir    = ".\load-test-results"
)

$CAMUNDA = "http://localhost:8080"
$KOGITO  = "http://localhost:8081"
$TS      = Get-Date -Format "yyyyMMdd_HHmmss"

New-Item -ItemType Directory -Force -Path $ResultsDir | Out-Null

function Write-Title($msg) { Write-Host "`n══ $msg ══" -ForegroundColor Cyan }

function Submit-Loan($url, $id, $amount, $purpose, $name, $email) {
    $body = @{
        applicantId     = $id
        applicantName   = $name
        email           = $email
        requestedAmount = $amount
        loanPurpose     = $purpose
    } | ConvertTo-Json -Compress

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $r = Invoke-WebRequest -Uri "$url/api/loans" -Method POST `
             -ContentType "application/json" -Body $body `
             -UseBasicParsing -TimeoutSec 15 -ErrorAction Stop
        $sw.Stop()
        return @{ code=$r.StatusCode; ms=$sw.ElapsedMilliseconds; ok=$true }
    } catch {
        $sw.Stop()
        return @{ code=0; ms=$sw.ElapsedMilliseconds; ok=$false }
    }
}

function Run-Scenario($label, $url, $count, $prefix, $amount, $purpose) {
    Write-Title "Scénario: $label — $url"
    $success = 0; $fail = 0; $totalMs = 0

    for ($i = 1; $i -le $count; $i++) {
        $id    = "$prefix-$(Get-Date -Format 'HHmmssffff')-$i"
        $email = "test$i@poc.local"
        $r     = Submit-Loan $url $id $amount $purpose "User $i" $email
        $totalMs += $r.ms

        if ($r.ok) { $success++ } else { $fail++ }
        if ($i % 5 -eq 0) {
            $avg = [math]::Round($totalMs / $i, 0)
            Write-Host "  $i/$count — avg ${avg}ms — ok=$success err=$fail"
        }
    }

    $avg = [math]::Round($totalMs / $count, 0)
    Write-Host "  ✓ $label : $success/$count succès | avg=${avg}ms" -ForegroundColor Green
    "$label,$url,$count,$success,$fail,$avg" | Out-File "$ResultsDir\summary_$TS.csv" -Append
}

# En-tête CSV
"scenario,engine,requests,success,failures,avg_ms" | Out-File "$ResultsDir\summary_$TS.csv"

Write-Title "Phase 1 — Camunda 7"
Run-Scenario "C7-AutoApprove" $CAMUNDA $CountPerScenario "C7-AUTO" 150000 "HOME"
Run-Scenario "C7-Mixte"       $CAMUNDA $CountPerScenario "C7-MIX"   80000 "PERSONAL"
Run-Scenario "C7-HighAmount"  $CAMUNDA $CountPerScenario "C7-HIGH" 450000 "BUSINESS"

Write-Title "Phase 2 — Kogito"
Run-Scenario "KG-AutoApprove" $KOGITO $CountPerScenario "KG-AUTO" 150000 "HOME_PURCHASE"
Run-Scenario "KG-Mixte"       $KOGITO $CountPerScenario "KG-MIX"   80000 "PERSONAL"
Run-Scenario "KG-HighAmount"  $KOGITO $CountPerScenario "KG-HIGH" 450000 "BUSINESS"

Write-Title "Résumé"
Get-Content "$ResultsDir\summary_$TS.csv" | Format-Table -AutoSize
Write-Host "  CSV complet : $ResultsDir\summary_$TS.csv" -ForegroundColor Cyan
Write-Host "  Grafana     : http://localhost:3000" -ForegroundColor Cyan
