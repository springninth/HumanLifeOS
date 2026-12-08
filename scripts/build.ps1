. "$PSScriptRoot\common.ps1"
$running=Get-NetTCPConnection -LocalPort 17830 -State Listen -ErrorAction SilentlyContinue
if ($running) { throw 'Stop the local application with scripts\stop.ps1 before rebuilding its runtime files.' }
$JavaCommand = Get-Command java -ErrorAction Stop
if (-not $env:JAVA_HOME -and (Test-Path 'C:\Program Files\Java\jdk-17')) { $env:JAVA_HOME='C:\Program Files\Java\jdk-17' }
Push-Location (Join-Path $ProjectRoot 'apps\web')
try {
    & pnpm install --frozen-lockfile --store-dir ../../.runtime/pnpm-store --config.cache-dir=../../.runtime/pnpm-cache
    Assert-Exit 'Install frontend dependencies'
    & pnpm build
    Assert-Exit 'Build frontend'
} finally { Pop-Location }
$Maven = Find-Maven
& $Maven -B -ntp -f apps/server/pom.xml "-Dmaven.repo.local=$ProjectRoot\.runtime\m2" -DskipTests package
Assert-Exit 'Build backend'
Write-Host 'Build complete. Run start.ps1.'
