# wait-for-port.ps1 — Attend qu'un port TCP soit ouvert
param(
    [string]$Host = "localhost",
    [int]$Port,
    [string]$Label = "${Host}:${Port}",
    [int]$TimeoutSec = 60
)
Write-Host "[WAIT]  $Label (${Host}:${Port}, timeout=${TimeoutSec}s)..." -ForegroundColor Blue
$start = Get-Date
while ($true) {
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient
        $tcp.Connect($Host, $Port)
        $tcp.Close()
        $elapsed = [int]((Get-Date) - $start).TotalSeconds
        Write-Host "[READY] $Label est disponible (${elapsed}s)" -ForegroundColor Green
        return
    } catch {
        if (((Get-Date) - $start).TotalSeconds -ge $TimeoutSec) {
            Write-Host "[TIMEOUT] $Label non disponible après ${TimeoutSec}s" -ForegroundColor Red
            exit 1
        }
        Start-Sleep -Seconds 2
    }
}
