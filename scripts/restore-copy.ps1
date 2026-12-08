param([Parameter(Mandatory=$true)][Guid]$BackupId)
. "$PSScriptRoot\common.ps1"
Start-ProjectDatabase
$Jar=Join-Path $ProjectRoot 'apps\server\target\lifeos-server-0.3.32.jar'
if (-not (Test-Path -LiteralPath $Jar)) { throw 'Build the application first.' }
$SocketTemp=Join-Path $ProjectRoot '.runtime\tmp'
New-Item -ItemType Directory -Force $SocketTemp | Out-Null
& "$env:JAVA_HOME\bin\java.exe" "-Djdk.net.unixdomain.tmpdir=$SocketTemp" '-Dloader.main=cn.djlife.backup.RestoreBackup' -cp $Jar org.springframework.boot.loader.launch.PropertiesLauncher $ProjectRoot $BackupId.ToString()
Assert-Exit 'Restore and compare database copy'

