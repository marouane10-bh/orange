# wait-for-http.ps1 — Attend qu'un endpoint HTTP réponde 200
param(
    [string]$Url,
    [string]$Label = $Url,
    [int]$TimeoutSec = 120
)
Write-Host "[WAIT]  $Label → $Url..." -ForegroundColor Blue
$start = Get-Date
while ($true) {
    try {
        $resp = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
        if ($resp.StatusCode -lt 400) {
            $elapsed = [int]((Get-Date) - $start).TotalSeconds
            Write-Host "[READY] $Label répond (${elapsed}s)" -ForegroundColor Green
            return
        }
    } catch { }
    if (((Get-Date) - $start).TotalSeconds -ge $TimeoutSec) {
        Write-Host "[TIMEOUT] $Label non disponible après ${TimeoutSec}s" -ForegroundColor Red
        exit 1
    }
    Start-Sleep -Seconds 3
}
