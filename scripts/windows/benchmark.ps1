# ================================================================
# benchmark.ps1 — Comparaison perf Camunda 7 vs Kogito (Windows)
# Epic 1.2 — Évaluer la complexité et performances de migration
# ================================================================
param([int]$Requests = 50, [string]$ResultsDir = ".\benchmark-results")

$CAMUNDA = "http://localhost:8080"
$KOGITO  = "http://localhost:8081"
$TS      = Get-Date -Format "yyyyMMdd_HHmmss"

New-Item -ItemType Directory -Force -Path $ResultsDir | Out-Null

function Write-Title($msg) {
    Write-Host "`n─── $msg ───" -ForegroundColor Cyan
}

function Run-Benchmark($label, $url, $count) {
    Write-Title "Benchmark: $label ($count requêtes)"
    $body    = '{"applicantId":"BENCH-###","applicantName":"Bench","email":"b@poc.local","requestedAmount":100000,"loanPurpose":"HOME_PURCHASE"}'
    $success = 0; $fail = 0
    $times   = @()

    for ($i = 1; $i -le $count; $i++) {
        $payload = $body -replace "###", "$label-$i-$(Get-Date -Format 'fffffffff')"
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            $r = Invoke-WebRequest -Uri "$url/api/loans" -Method POST `
                -ContentType "application/json" -Body $payload `
                -UseBasicParsing -TimeoutSec 15 -ErrorAction Stop
            if ($r.StatusCode -lt 400) { $success++ } else { $fail++ }
        } catch { $fail++ }
        $sw.Stop()
        $times += $sw.ElapsedMilliseconds

        if ($i % 10 -eq 0) {
            $avg = [math]::Round(($times | Measure-Object -Average).Average, 0)
            Write-Host "  Progression: $i/$count | avg=${avg}ms | ok=$success | err=$fail"
        }
    }

    $avg  = [math]::Round(($times | Measure-Object -Average).Average, 0)
    $min  = ($times | Measure-Object -Minimum).Minimum
    $max  = ($times | Measure-Object -Maximum).Maximum
    $p95  = $times | Sort-Object | Select-Object -Index ([math]::Floor($count * 0.95))

    Write-Host ""
    Write-Host "  ┌─────────────────────────────────────" -ForegroundColor White
    Write-Host "  │ Engine   : $url"                      -ForegroundColor White
    Write-Host "  │ Requêtes : $count"                    -ForegroundColor White
    Write-Host "  │ Succès   : $success"                  -ForegroundColor Green
    Write-Host "  │ Échecs   : $fail"                     -ForegroundColor $(if($fail -gt 0){"Red"}else{"White"})
    Write-Host "  │ Min (ms) : $min"                      -ForegroundColor White
    Write-Host "  │ Avg (ms) : $avg"                      -ForegroundColor White
    Write-Host "  │ P95 (ms) : $p95"                      -ForegroundColor White
    Write-Host "  │ Max (ms) : $max"                      -ForegroundColor White
    Write-Host "  └─────────────────────────────────────" -ForegroundColor White

    "$label,$url,$count,$success,$fail,$min,$avg,$p95,$max" | Out-File -FilePath "$ResultsDir\summary_$TS.csv" -Append
    return @{ avg=$avg; p95=$p95; success=$success }
}

# En-tête CSV
"label,engine,requests,success,failures,min_ms,avg_ms,p95_ms,max_ms" | `
    Out-File -FilePath "$ResultsDir\summary_$TS.csv"

# Warmup
Write-Title "Warmup (5 requêtes)"
for ($i = 1; $i -le 5; $i++) {
    $b = "{`"applicantId`":`"WARM-C7-$i`",`"applicantName`":`"W`",`"requestedAmount`":50000,`"loanPurpose`":`"HOME`"}"
    Invoke-WebRequest -Uri "$CAMUNDA/api/loans" -Method POST -ContentType "application/json" -Body $b -UseBasicParsing -ErrorAction SilentlyContinue | Out-Null
    $b2 = "{`"applicantId`":`"WARM-KG-$i`",`"applicantName`":`"W`",`"email`":`"w@poc.local`",`"requestedAmount`":50000,`"loanPurpose`":`"HOME_PURCHASE`"}"
    Invoke-WebRequest -Uri "$KOGITO/api/loans"  -Method POST -ContentType "application/json" -Body $b2 -UseBasicParsing -ErrorAction SilentlyContinue | Out-Null
}
Write-Host "  Warmup OK" -ForegroundColor Green

# ── Benchmarks ────────────────────────────────────────────────
$c7Result = Run-Benchmark "Camunda7" $CAMUNDA $Requests
$kgResult = Run-Benchmark "Kogito"   $KOGITO  $Requests

# ── Comparaison mémoire ───────────────────────────────────────
Write-Title "Comparaison Mémoire Heap"
try {
    $c7Heap = (Invoke-WebRequest -Uri "$CAMUNDA/actuator/prometheus" -UseBasicParsing).Content |
        Select-String 'jvm_memory_used_bytes\{.*heap.*\}\s+(\d+)' |
        ForEach-Object { [math]::Round([long]$_.Matches[0].Groups[1].Value / 1MB, 0) }
    $kgHeap = (Invoke-WebRequest -Uri "$KOGITO/q/metrics" -UseBasicParsing).Content |
        Select-String 'jvm_memory_used_bytes\{.*heap.*\}\s+(\d+)' |
        ForEach-Object { [math]::Round([long]$_.Matches[0].Groups[1].Value / 1MB, 0) }
    Write-Host "  Camunda 7 Heap: $($c7Heap | Select-Object -First 1) MB" -ForegroundColor White
    Write-Host "  Kogito    Heap: $($kgHeap | Select-Object -First 1) MB" -ForegroundColor White
    if ($c7Heap -and $kgHeap) {
        $gain = [math]::Round((1 - $kgHeap[0]/$c7Heap[0]) * 100, 0)
        Write-Host "  Économie mémoire Kogito : ~${gain}%" -ForegroundColor Green
    }
} catch { Write-Host "  Heap non disponible — stack peut encore démarrer" -ForegroundColor Yellow }

# ── Rapport final ─────────────────────────────────────────────
Write-Title "Rapport"
Write-Host "  Camunda 7 → avg: $($c7Result.avg)ms | p95: $($c7Result.p95)ms" -ForegroundColor White
Write-Host "  Kogito    → avg: $($kgResult.avg)ms | p95: $($kgResult.p95)ms" -ForegroundColor White
if ($c7Result.avg -gt 0) {
    $speedup = [math]::Round($c7Result.avg / $kgResult.avg, 2)
    Write-Host "  Kogito est ~${speedup}x plus rapide en avg" -ForegroundColor Green
}
Write-Host ""
Write-Host "  Résultats CSV : $ResultsDir\summary_$TS.csv" -ForegroundColor Cyan
Write-Host "  Grafana       : http://localhost:3000" -ForegroundColor Cyan
