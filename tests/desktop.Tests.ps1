# Windows desktop launcher regression, no Pester or network downloads.
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'desktop.ps1')
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('tongxi desktop test ' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testRoot | Out-Null
$passed = 0
function Assert-True { param($Value,[string]$Message) if (!$Value) { throw $Message } }
function Test-Case { param([string]$Name,[scriptblock]$Action) & $Action; $script:passed++;Write-Host "PASS: $Name" }

Test-Case 'Invalid ports are rejected' {
    $caught=$false
    try { Find-TongxiDesktopPort 70000 } catch { $caught=$true }
    Assert-True $caught 'Invalid port accepted'
}
Test-Case 'Occupied port is skipped without stopping another service' {
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
    $listener.Start()
    try {
        $port=$listener.LocalEndpoint.Port
        Assert-True ((Find-TongxiDesktopPort $port) -ne $port) 'Occupied port was not skipped'
        Assert-True $listener.Server.IsBound 'Original listener was affected'
    } finally { $listener.Stop() }
}
Test-Case 'Preferred command-line port wins' { Assert-True ((Get-TongxiDesktopPort $testRoot 9001) -eq 9001) 'CLI port ignored' }
Test-Case 'Configuration file quotes and BOM are handled' {
    $oldPort=$env:PORT;$oldFile=$env:TONGXI_ENV_FILE
    try {
        $env:PORT=$null;$env:TONGXI_ENV_FILE=$null
        [IO.File]::WriteAllText((Join-Path $testRoot '.env'),([char]0xFEFF+'PORT="8901"'))
        Assert-True ((Get-TongxiDesktopPort $testRoot 0) -eq 8901) 'Config port not parsed'
        $env:PORT='8902'
        Assert-True ((Get-TongxiDesktopPort $testRoot 0) -eq 8902) 'Environment must win'
    } finally { $env:PORT=$oldPort;$env:TONGXI_ENV_FILE=$oldFile }
}
Test-Case 'Browser opens only after health check and paths are quoted' {
    $script:ready=$false;$script:opened=$false
    function Get-TongxiDesktopPort { return 8000 }
    function Find-TongxiDesktopPort { return 8001 }
    function Start-Process {
        param($FilePath,$ArgumentList,$WorkingDirectory,$WindowStyle,[switch]$PassThru,$RedirectStandardOutput,$RedirectStandardError)
        if ($FilePath -like 'http*') {
            Assert-True $script:ready 'Browser opened before ready';$script:opened=$true;return
        }
        Assert-True ($ArgumentList[0].StartsWith('"-Dtongxi.home=')) 'Workspace path not quoted'
        Assert-True ($ArgumentList[4].StartsWith('"')) 'JAR path not quoted'
        Assert-True ($WindowStyle -eq 'Hidden') 'Java helper must be hidden'
        $p=[pscustomobject]@{HasExited=$true;ExitCode=0}
        $p | Add-Member ScriptMethod WaitForExit { param($Timeout) return $true }
        $p | Add-Member ScriptMethod Dispose {}
        return $p
    }
    function Wait-TongxiDesktopReady { $script:ready=$true }
    Start-TongxiDesktop -JavaExe 'java.exe' -Jar 'C:\test folder\app.jar' -Workspace $testRoot
    Assert-True $script:opened 'Browser never opened'
}
Test-Case 'NoBrowser never opens GUI' {
    function Get-TongxiDesktopPort { return 8000 }
    function Find-TongxiDesktopPort { return 8000 }
    function Start-Process {
        param($FilePath)
        if ($FilePath -like 'http*') { throw 'Browser must not open' }
        $p=[pscustomobject]@{HasExited=$true;ExitCode=0}
        $p | Add-Member ScriptMethod WaitForExit { param($Timeout) return $true }
        $p | Add-Member ScriptMethod Dispose {}
        return $p
    }
    function Wait-TongxiDesktopReady {}
    Start-TongxiDesktop -JavaExe 'java.exe' -Jar 'app.jar' -Workspace $testRoot -NoBrowser
}
Test-Case 'Early Java exit is reported' {
    $caught=$false
    try { Wait-TongxiDesktopReady ([pscustomobject]@{HasExited=$true;ExitCode=1}) 'http://127.0.0.1:1' } catch { $caught=$_.Exception.Message -match 'Java exited' }
    Assert-True $caught 'Early exit not reported'
}
Write-Host "Desktop launcher tests passed: $passed"
