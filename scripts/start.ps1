param([switch]$NoBrowser,[ValidatePattern('^\d+\.\d+\.\d+$')][string]$DeployedVersion)
. "$PSScriptRoot\common.ps1"
$AppUrl='http://127.0.0.1:17830'
$ExpectedVersion=if($DeployedVersion){$DeployedVersion}else{(Get-Content -LiteralPath (Join-Path $ProjectRoot 'apps\web\package.json') -Raw | ConvertFrom-Json).version}
$JarPath=Join-Path $ProjectRoot ('apps\server\target\lifeos-server-'+$ExpectedVersion+'.jar')
function Start-ManicTimeWorker {
    $workerPath=Join-Path $ProjectRoot 'scripts\run_manictime_sync.py'
    $workerPidPath=Join-Path $RunDirectory 'manictime-sync.pid'
    if (Test-Path -LiteralPath $workerPidPath) {
        $workerProcessId=[int][IO.File]::ReadAllText($workerPidPath)
        $workerInfo=Get-CimInstance Win32_Process -Filter "ProcessId = $workerProcessId" -ErrorAction SilentlyContinue
        if ($workerInfo -and $workerInfo.CommandLine -and $workerInfo.CommandLine.Contains($workerPath)) {
            Write-Host 'ManicTime auto sync is already running.'
            return
        }
        if ($workerInfo) { throw 'ManicTime worker PID belongs to another process; refusing to replace it.' }
        Remove-Item -LiteralPath $workerPidPath
    }
    $python=Get-Command python -ErrorAction SilentlyContinue
    if (-not $python) { Write-Warning 'Python is unavailable; ManicTime auto sync did not start.'; return }
    $worker=Start-Process -FilePath $python.Source -ArgumentList @('-u',('"'+$workerPath+'"'),'--interval-minutes','30') -WorkingDirectory $ProjectRoot -WindowStyle Hidden -RedirectStandardOutput (Join-Path $RunDirectory 'manictime-sync.log') -RedirectStandardError (Join-Path $RunDirectory 'manictime-sync-error.log') -PassThru
    [IO.File]::WriteAllText($workerPidPath,[string]$worker.Id)
    Write-Host 'ManicTime auto sync started (every 30 minutes while LifeOS runs).'
}
if (-not (Test-Path $JarPath) -or -not (Test-Path 'apps\web\dist\index.html')) { throw 'Build is missing. Run scripts\build.ps1 first.' }
$existing=Get-NetTCPConnection -LocalPort 17830 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
if ($existing) {
    $processInfo=Get-CimInstance Win32_Process -Filter "ProcessId = $($existing.OwningProcess)"
    if (-not $processInfo -or -not $processInfo.CommandLine.Contains($JarPath)) { throw 'Port 17830 is occupied by another process. Nothing was stopped.' }
    $health=Invoke-RestMethod "$AppUrl/api/v1/health" -TimeoutSec 5
    if ($health.app -ne 'DJlife_OS' -or $health.version -ne $ExpectedVersion) { throw 'Port 17830 has a different DJlife_OS version. Stop that service before starting this build.' }
    Start-ManicTimeWorker
    if (-not $NoBrowser) { Start-Process $AppUrl }
    Write-Host "Already running: $AppUrl"
    exit 0
}
Start-ProjectDatabase
$env:LIFEOS_VAULT_PATH=Join-Path $ProjectRoot "DJ's D"
$java=Join-Path $env:JAVA_HOME 'bin\java.exe'
$SocketTemp=Join-Path $ProjectRoot '.runtime\tmp'
New-Item -ItemType Directory -Force $SocketTemp | Out-Null
$appProcess=Start-Process -FilePath $java -ArgumentList @(('"-Djdk.net.unixdomain.tmpdir='+$SocketTemp+'"'),'-jar',('"'+$JarPath+'"')) -WorkingDirectory $ProjectRoot -WindowStyle Hidden -RedirectStandardOutput (Join-Path $RunDirectory 'server.log') -RedirectStandardError (Join-Path $RunDirectory 'server-error.log') -PassThru
[IO.File]::WriteAllText((Join-Path $RunDirectory 'server.pid'),[string]$appProcess.Id)
$ready=$false
for($attempt=0;$attempt -lt 45;$attempt++) {
    if ($appProcess.HasExited) { throw 'Server exited. See .runtime\run\server.log and server-error.log.' }
    try { $health=Invoke-RestMethod "$AppUrl/api/v1/health" -TimeoutSec 2; if($health.app -eq 'DJlife_OS' -and $health.version -eq $ExpectedVersion) {$ready=$true; break} } catch {}
    Start-Sleep -Milliseconds 700
}
if (-not $ready) { throw 'Server did not become healthy. See .runtime\run\server.log.' }
Write-Host "Ready: $AppUrl"
Start-ManicTimeWorker
if (-not $NoBrowser) { Start-Process $AppUrl }

