. "$PSScriptRoot\common.ps1"
$workerPidPath=Join-Path $RunDirectory 'manictime-sync.pid'
if (Test-Path -LiteralPath $workerPidPath) {
    $workerProcessId=[int][IO.File]::ReadAllText($workerPidPath)
    $workerInfo=Get-CimInstance Win32_Process -Filter "ProcessId = $workerProcessId" -ErrorAction SilentlyContinue
    $workerPath=Join-Path $ProjectRoot 'scripts\run_manictime_sync.py'
    if ($workerInfo -and $workerInfo.CommandLine -and $workerInfo.CommandLine.Contains($workerPath)) {
        Stop-Process -Id $workerProcessId -ErrorAction Stop
    } elseif ($workerInfo) {
        throw 'ManicTime worker PID belongs to another process; refusing to stop it.'
    }
    Remove-Item -LiteralPath $workerPidPath
}
$pidPath=Join-Path $RunDirectory 'server.pid'
$jars=@('0.2.15','0.2.16','0.2.17','0.2.18','0.2.19','0.2.20','0.2.21','0.2.22','0.2.23','0.2.24','0.2.25','0.2.26','0.2.27','0.2.28','0.2.29','0.2.30','0.2.31','0.2.32','0.2.33','0.2.34','0.2.35','0.2.36','0.2.37','0.2.38','0.2.39','0.3.0','0.3.1','0.3.2','0.3.3','0.3.4','0.3.5','0.3.6','0.3.7','0.3.8','0.3.9','0.3.10','0.3.11','0.3.12','0.3.13','0.3.14','0.3.15','0.3.16','0.3.17','0.3.18','0.3.19','0.3.20','0.3.21','0.3.22','0.3.23','0.3.24','0.3.25','0.3.26','0.3.27','0.3.28','0.3.29','0.3.30','0.3.31','0.3.32') | ForEach-Object { Join-Path $ProjectRoot "apps\server\target\lifeos-server-$_.jar" }
if(Test-Path $pidPath) {
    $serverProcessId=[int][IO.File]::ReadAllText($pidPath)
    $info=Get-CimInstance Win32_Process -Filter "ProcessId = $serverProcessId" -ErrorAction SilentlyContinue
    if($info -and @($jars | Where-Object { $info.CommandLine.Contains($_) }).Count -gt 0) { Stop-Process -Id $serverProcessId -ErrorAction Stop }
    elseif($info) { throw 'PID belongs to another process; refusing to stop it.' }
    Remove-Item -LiteralPath $pidPath
}
& (Join-Path $PgBin 'pg_ctl.exe') -D (Join-Path $ProjectRoot 'data\postgres') status *> $null
if($LASTEXITCODE -eq 0) {
    & (Join-Path $PgBin 'pg_ctl.exe') -D (Join-Path $ProjectRoot 'data\postgres') -m fast -w stop
    Assert-Exit 'Stop PostgreSQL'
}
Write-Host 'DJlife_OS stopped. Your data is preserved.'

