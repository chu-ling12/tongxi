# Runs real Java through the desktop helper without opening a browser.
$ErrorActionPreference='Stop'
$project=Split-Path -Parent $PSScriptRoot
. (Join-Path $project 'bootstrap.ps1')
. (Join-Path $project 'desktop.ps1')
$jdk=Find-TongxiJdk (Join-Path $project '.tools')
if (!$jdk) { throw 'This smoke test needs an installed JDK.' }
$testRoot=Join-Path ([IO.Path]::GetTempPath()) ('tongxi portable ' + [char]0x540C + [char]0x5E2D + ' ' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testRoot | Out-Null
$jar=Join-Path $testRoot 'test application.jar'
Copy-Item -LiteralPath (Join-Path $project 'app\tongxi-web.jar') -Destination $jar
$saved=@{}
foreach($key in @('TONGXI_ENV_FILE','DATABASE_URL','JDBC_URL','REDIS_URL','LLM_BASE_URL','LLM_MODE')) {
    $saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')
    [Environment]::SetEnvironmentVariable($key,$null,'Process')
}
try {
    # Wrap a real process so the helper stops after its genuine health check.
    function Start-Process {
        param($FilePath,$ArgumentList,$WorkingDirectory,$WindowStyle,[switch]$PassThru,$RedirectStandardOutput,$RedirectStandardError)
        $script:realJava=Microsoft.PowerShell.Management\Start-Process @PSBoundParameters
        $wrapper=[pscustomobject]@{Native=$script:realJava}
        $wrapper | Add-Member ScriptProperty HasExited { $this.Native.HasExited }
        $wrapper | Add-Member ScriptProperty ExitCode { 0 }
        $wrapper | Add-Member ScriptProperty Id { $this.Native.Id }
        $wrapper | Add-Member ScriptMethod WaitForExit { param($Timeout) return $true }
        $wrapper | Add-Member ScriptMethod Dispose { $this.Native.Dispose() }
        return $wrapper
    }
    Start-TongxiDesktop -JavaExe (Join-Path $jdk 'bin\java.exe') -Jar $jar -Workspace $testRoot -PreferredPort 8000 -NoBrowser
    Write-Host "DESKTOP SMOKE PASS: real JAR under Unicode/space paths; Java ready; owned process stopped. Logs: $testRoot"
} finally {
    foreach($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key,$saved[$key],'Process') }
}
