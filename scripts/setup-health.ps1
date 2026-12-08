param([string]$HealthPython='python',[string]$ProxyUrl)
$ErrorActionPreference='Stop'
$TaskProjectRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$TaskVenv=Join-Path $TaskProjectRoot '.runtime\health-venv'
$TaskPython=Join-Path $TaskVenv 'Scripts\python.exe'
$TaskRequirements=Join-Path $PSScriptRoot 'requirements-health-bridge.txt'
if(-not(Test-Path -LiteralPath $TaskPython)){
    & $HealthPython -m venv $TaskVenv
    if($LASTEXITCODE -ne 0){throw 'Could not create the health Python environment (Python 3.11+ required).'}
}
$TaskSavedEnvironment=@{}
function Set-TaskEnvironment([string]$Name,[string]$Value){
    if(-not $TaskSavedEnvironment.ContainsKey($Name)){$TaskSavedEnvironment[$Name]=[Environment]::GetEnvironmentVariable($Name,'Process')}
    [Environment]::SetEnvironmentVariable($Name,$Value,'Process')
}
try{
    if($ProxyUrl){
        Set-TaskEnvironment 'HTTP_PROXY' $ProxyUrl
        Set-TaskEnvironment 'HTTPS_PROXY' $ProxyUrl
        $TaskConfigCount=0
        if($env:GIT_CONFIG_COUNT){$TaskConfigCount=[int]$env:GIT_CONFIG_COUNT}
        Set-TaskEnvironment "GIT_CONFIG_KEY_$TaskConfigCount" 'http.proxy'
        Set-TaskEnvironment "GIT_CONFIG_VALUE_$TaskConfigCount" $ProxyUrl
        $TaskConfigCount++
        if($env:OS -eq 'Windows_NT'){
            Set-TaskEnvironment "GIT_CONFIG_KEY_$TaskConfigCount" 'http.sslBackend'
            Set-TaskEnvironment "GIT_CONFIG_VALUE_$TaskConfigCount" 'schannel'
            $TaskConfigCount++
        }
        Set-TaskEnvironment 'GIT_CONFIG_COUNT' ([string]$TaskConfigCount)
    }
    & $TaskPython -m pip install --disable-pip-version-check -r $TaskRequirements
    if($LASTEXITCODE -ne 0){throw 'Health dependency installation failed. Existing LifeOS data was not changed.'}
    & $TaskPython -c "import sys, keyring; from mi_fitness_mcp.adapters.mi_fitness_cloud import MiFitnessCloudAdapter; assert sys.version_info >= (3,11); print('Health transport ready; credential backend:', type(keyring.get_keyring()).__name__)"
    if($LASTEXITCODE -ne 0){throw 'Health transport import failed.'}
    Write-Host 'Open LifeOS > Health to authorize your Xiaomi account. This setup does not log in or fetch health records.'
}finally{
    foreach($TaskKey in $TaskSavedEnvironment.Keys){[Environment]::SetEnvironmentVariable($TaskKey,$TaskSavedEnvironment[$TaskKey],'Process')}
}
