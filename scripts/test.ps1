. "$PSScriptRoot\common.ps1"
Start-ProjectDatabase
$SocketTemp=Join-Path $ProjectRoot '.runtime\tmp'
New-Item -ItemType Directory -Force $SocketTemp | Out-Null
$Maven=Find-Maven
# Real HTTP + PostgreSQL tests. Only the dedicated lifeos_test database is reset.
& $Maven -B -ntp -f apps/server/pom.xml "-Dmaven.repo.local=$ProjectRoot\.runtime\m2" "-DargLine=-Djdk.net.unixdomain.tmpdir=$SocketTemp" test
Assert-Exit 'Backend integration tests'
Push-Location apps/web
try {
    & pnpm build
    Assert-Exit 'Frontend typecheck and build'
} finally { Pop-Location }
