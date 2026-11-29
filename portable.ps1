# Portable Windows 10/11 x64 launcher; ASCII source is safe in Windows PowerShell 5.1.
[CmdletBinding()]
param([ValidateSet('local','ai','demo')][string]$Mode='local',
      [ValidateRange(1,65535)][int]$Port=8001,[switch]$NoBrowser,[switch]$Check)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
$savedEnv=@{}
$previousPath=$env:PATH
try {
    $nativeArchitecture=[Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString()
    if($nativeArchitecture -ne 'X64'){throw 'Supported system: Windows 10/11 x64 (Intel/AMD). ARM64 and 32-bit Windows are not supported by this ZIP.'}
    if([Environment]::OSVersion.Version.Major -lt 10){throw 'Windows 10/11 is required.'}
    if(!$Check){
        $probe=Join-Path $root ('.write-test-'+[guid]::NewGuid().ToString('N'))
        try{[IO.File]::WriteAllText($probe,'probe');[IO.File]::Delete($probe)}catch{throw 'Extract all files to a writable local folder, for example Documents\Tongxi. Do not run from ZIP preview, Program Files, a read-only USB, or a network share.'}
    }
    # Ignore another project's Java/model/database environment; never change user/machine settings.
    foreach($entry in @(Get-ChildItem Env:)) {
        if($entry.Name -match '^(LLM_|LOCAL_|TONGXI_|SPRING_|SERVER_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$|CLASSPATH$|JAVA_HOME$|JRE_HOME$|DATABASE_URL$|JDBC_URL$|DB_USER$|DB_PASSWORD$|REDIS_URL$|HOST$|PORT$|ALLOW_REMOTE_SETTINGS$|TRUST_PROXY$|RATE_LIMIT_MS$|DAILY_LIMIT$|SESSION_TTL$|ENDED_TTL$|RETENTION_DAYS$|HTTP_PROXY$|HTTPS_PROXY$|ALL_PROXY$|NO_PROXY$)') {
            $savedEnv[$entry.Name]=$entry.Value
            [Environment]::SetEnvironmentVariable($entry.Name,$null,'Process')
        }
    }
    $java=Join-Path $root '.tools\jdk21\bin\java.exe'
    $jar=Join-Path $root 'app\tongxi-web.jar'
    foreach($required in @($java,$jar)){if(!(Test-Path -LiteralPath $required -PathType Leaf)){throw "Required file missing: $required. Fully extract the ZIP again."}}
    $env:JAVA_HOME=Join-Path $root '.tools\jdk21'
    $env:PATH=(Join-Path $root 'runtime\native')+';'+$env:PATH
    $previousPreference=$ErrorActionPreference
    $ErrorActionPreference='Continue'
    $javaVersion=& $java -version 2>&1
    $ErrorActionPreference=$previousPreference
    $javaVersion | ForEach-Object {Write-Host $_}
    if($LASTEXITCODE -ne 0){throw 'Bundled Java failed to start. Check Windows version and security software quarantine.'}
    $env:LLM_MODE=$Mode
    $env:TONGXI_LAUNCH_MODE=$Mode
    $env:TONGXI_PARENT_PID=[string]$PID
    $python=Join-Path $root 'runtime\python\python.exe'
    $localOk=$false
    $localDetail='Bundled Python is missing. Fully extract the ZIP again.'
    if(Test-Path -LiteralPath $python) {
        try {
            $previousErrorPreference=$ErrorActionPreference
            $ErrorActionPreference='Continue'
            $raw=& $python -I (Join-Path $root 'scripts\check-local.py') 2>&1
            $probeExit=$LASTEXITCODE
            $ErrorActionPreference=$previousErrorPreference
            $status=($raw | Out-String) | ConvertFrom-Json
            $localOk=$probeExit -eq 0 -and $status.ok
            $localDetail=$status.detail
        } catch { $ErrorActionPreference='Stop';$localDetail='Local runtime failed to load. Check complete extraction, CPU AVX2 support and security quarantine.' }
    }
    $env:LOCAL_DISABLED_REASON=if($localOk){''}else{$localDetail}
    Write-Host "Local AI: $localDetail"
    Write-Host 'Cloud API requires your own key, a working HTTPS provider and Internet access.'
    Write-Host 'Demo does not require a model or network. Modes can be switched in the settings page.'
    if($Check){if(!$localOk){exit 2};Write-Host 'Portable prerequisites PASS. No model weights were loaded.';exit 0}
    if($Mode -eq 'local' -and !$localOk){Write-Host 'Local AI is unavailable on this machine. The app will still open so you can explicitly select Cloud API or Demo.' -ForegroundColor Yellow}
    . (Join-Path $root 'desktop.ps1')
    Start-TongxiDesktop -JavaExe $java -Jar $jar -Workspace $root -PreferredPort $Port -NoBrowser:$NoBrowser
} catch {
    Write-Host "Startup failed: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
} finally {
    $env:PATH=$previousPath
    foreach($name in @('LLM_MODE','TONGXI_LAUNCH_MODE','TONGXI_PARENT_PID','LOCAL_DISABLED_REASON','JAVA_HOME')){[Environment]::SetEnvironmentVariable($name,$null,'Process')}
    foreach($name in $savedEnv.Keys){[Environment]::SetEnvironmentVariable($name,$savedEnv[$name],'Process')}
}
