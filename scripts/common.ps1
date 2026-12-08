$ErrorActionPreference = 'Stop'
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$env:LIFEOS_PROJECT_ROOT = $ProjectRoot
$RunDirectory = Join-Path $ProjectRoot '.runtime\run'
$PgBin = Join-Path $ProjectRoot '.runtime\pgsql\bin'
New-Item -ItemType Directory -Path $RunDirectory -Force | Out-Null
Set-Location -LiteralPath $ProjectRoot
if (Test-Path 'C:\Program Files\Java\jdk-17\bin\javac.exe') {
    # This host has an obsolete global JAVA_HOME (JDK 8). Override only this process.
    $env:JAVA_HOME='C:\Program Files\Java\jdk-17'
}
$PasswordFile = Join-Path $RunDirectory 'db-password.txt'
if (Test-Path -LiteralPath $PasswordFile) {
    $env:LIFEOS_DB_PASSWORD = [IO.File]::ReadAllText($PasswordFile).Trim()
    $env:PGPASSWORD = $env:LIFEOS_DB_PASSWORD
}
function Assert-Exit([string]$Operation) {
    if ($LASTEXITCODE -ne 0) { throw "$Operation failed (exit $LASTEXITCODE)." }
}
function Find-Maven {
    $localMaven = Join-Path $ProjectRoot '.runtime\apache-maven-3.9.12\bin\mvn.cmd'
    if (Test-Path -LiteralPath $localMaven) { return $localMaven }
    $command = Get-Command mvn -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    $cached = Get-ChildItem -LiteralPath (Join-Path $env:USERPROFILE '.m2\wrapper\dists') -Filter mvn.cmd -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cached) { return $cached.FullName }
    throw 'Maven 3.9+ not found. Install Maven or place it under .runtime/apache-maven-3.9.12.'
}
function Start-ProjectDatabase {
    if (-not (Test-Path (Join-Path $PgBin 'pg_ctl.exe'))) { throw 'PostgreSQL runtime missing. See README.md for the current machine setup.' }
    & (Join-Path $PgBin 'pg_isready.exe') -q -h 127.0.0.1 -p 54339
    if ($LASTEXITCODE -eq 0) { return }
    & (Join-Path $PgBin 'pg_ctl.exe') -D (Join-Path $ProjectRoot 'data\postgres') status *> $null
    if ($LASTEXITCODE -ne 0) {
        & (Join-Path $PgBin 'pg_ctl.exe') -D (Join-Path $ProjectRoot 'data\postgres') -l (Join-Path $RunDirectory 'postgres.log') -o '-h 127.0.0.1 -p 54339' -w start
        Assert-Exit 'Start PostgreSQL'
    }
}
