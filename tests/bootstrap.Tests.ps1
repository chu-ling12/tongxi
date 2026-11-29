# Offline bootstrap regression tests, no Pester or external tools required.
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'bootstrap.ps1')
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('tongxi-bootstrap-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testRoot | Out-Null
$script:passed = 0

function Assert-True { param($Value, [string]$Message) if (!$Value) { throw $Message } }
function Assert-Throws {
    param([scriptblock]$Action, [string]$Pattern)
    $caught = $null
    try { & $Action } catch { $caught = $_.Exception.Message }
    if (!$caught -or $caught -notmatch $Pattern) { throw "Expected error /$Pattern/, got: $caught" }
}
function Test-Case {
    param([string]$Name, [scriptblock]$Action)
    & $Action
    $script:passed++
    Write-Host "PASS: $Name"
}

Test-Case 'Check mode never installs missing tools' {
    function Find-TongxiJdk { return $null }
    function Find-TongxiMaven { return $null }
    function Install-TongxiJdk { throw 'MUST NOT INSTALL' }
    function Install-TongxiMaven { throw 'MUST NOT INSTALL' }
    $result = Resolve-TongxiEnvironment -ToolsDirectory $testRoot -NeedMaven -Check
    Assert-True (!$result.Ready) 'Missing tools must be reported'
}
Test-Case 'NoDownload rejects missing JDK' {
    function Find-TongxiJdk { return $null }
    function Install-TongxiJdk { throw 'MUST NOT INSTALL' }
    Assert-Throws { Resolve-TongxiEnvironment -ToolsDirectory $testRoot -NoDownload } 'JDK 17\+ is missing'
}
Test-Case 'Missing JDK and Maven are automatically installed, JAVA_HOME restored' {
    $previous = $env:JAVA_HOME
    function Find-TongxiJdk { return $null }
    function Find-TongxiMaven { return $null }
    function Install-TongxiJdk { return 'X:\project-jdk' }
    function Install-TongxiMaven { Assert-True ($env:JAVA_HOME -eq 'X:\project-jdk') 'Maven installer must see selected JDK'; return 'X:\maven\mvn.cmd' }
    $result = Resolve-TongxiEnvironment -ToolsDirectory $testRoot -NeedMaven
    Assert-True $result.Ready 'Automatic setup should succeed'
    Assert-True ($result.JavaHome -eq 'X:\project-jdk') 'Wrong JDK selected'
    Assert-True ($env:JAVA_HOME -eq $previous) 'JAVA_HOME was not restored'
}
Test-Case 'Packaged application does not require Maven' {
    function Find-TongxiJdk { return 'X:\jdk' }
    function Find-TongxiMaven { throw 'MAVEN SHOULD NOT BE CHECKED' }
    function Install-TongxiJdk { throw 'MUST NOT INSTALL' }
    $result = Resolve-TongxiEnvironment -ToolsDirectory $testRoot -NoDownload
    Assert-True $result.Ready 'JAR should run without Maven'
}
Test-Case 'NoDownload rejects missing Maven and restores JAVA_HOME' {
    $previous = $env:JAVA_HOME
    function Find-TongxiJdk { return 'X:\jdk' }
    function Find-TongxiMaven { return $null }
    Assert-Throws { Resolve-TongxiEnvironment -ToolsDirectory $testRoot -NeedMaven -NoDownload } 'Maven 3.9\+ is missing'
    Assert-True ($env:JAVA_HOME -eq $previous) 'JAVA_HOME not restored on error'
}
Test-Case 'Available tools are reused without downloads' {
    function Find-TongxiJdk { return 'X:\jdk' }
    function Find-TongxiMaven { return 'X:\mvn.cmd' }
    function Install-TongxiJdk { throw 'MUST NOT INSTALL' }
    function Install-TongxiMaven { throw 'MUST NOT INSTALL' }
    Assert-True (Resolve-TongxiEnvironment -ToolsDirectory $testRoot -NeedMaven).Ready 'Existing tools should be reused'
}
Test-Case 'HTTP download is rejected' {
    Assert-Throws { Get-TongxiDownload 'http://example.org/tool.zip' (Join-Path $testRoot 'bad.zip') } 'HTTPS'
}
Test-Case 'Download network failures are retried and actionable' {
    $script:attempts = 0
    function Invoke-WebRequest { $script:attempts++; throw 'simulated offline' }
    function Start-Sleep {}
    Assert-Throws { Get-TongxiDownload 'https://example.org/tool.zip' (Join-Path $testRoot 'offline.zip') } 'Check network/proxy'
    Assert-True ($script:attempts -eq 3) 'Expected three attempts'
}
Test-Case 'SHA256/SHA512 validation accepts correct and rejects invalid hashes' {
    $file = Join-Path $testRoot 'checksum.txt'
    [IO.File]::WriteAllText($file, 'bootstrap test')
    Assert-TongxiHash $file (Get-FileHash $file -Algorithm SHA256).Hash SHA256
    Assert-TongxiHash $file (Get-FileHash $file -Algorithm SHA512).Hash SHA512
    Assert-Throws { Assert-TongxiHash $file ('0' * 64) SHA256 } 'Checksum mismatch'
    Assert-Throws { Assert-TongxiHash $file 'invalid' SHA512 } 'Invalid checksum'
}
Test-Case 'ZIP extraction rejects path traversal before writing anything' {
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = Join-Path $testRoot 'unsafe.zip'
    $zip = [IO.Compression.ZipFile]::Open($archive, [IO.Compression.ZipArchiveMode]::Create)
    $null = $zip.CreateEntry('../escape.txt')
    $zip.Dispose()
    $destination = Join-Path $testRoot 'unsafe-extracted'
    Assert-Throws { Expand-TongxiArchive $archive $destination } 'Unsafe ZIP'
    Assert-True (!(Test-Path $destination)) 'Unsafe archive must not be extracted'
}
Test-Case 'Safe ZIP extracts once and never overwrites' {
    $archive = Join-Path $testRoot 'safe.zip'
    $zip = [IO.Compression.ZipFile]::Open($archive, [IO.Compression.ZipArchiveMode]::Create)
    $null = $zip.CreateEntry('tool/bin/tool.cmd')
    $zip.Dispose()
    $destination = Join-Path $testRoot 'safe-extracted'
    Expand-TongxiArchive $archive $destination
    Assert-True (Test-Path (Join-Path $destination 'tool\bin\tool.cmd')) 'Safe ZIP not extracted'
    Assert-Throws { Expand-TongxiArchive $archive $destination } 'already exists'
}
Test-Case 'JDK installer selects official asset, verifies SHA256 and returns extracted JDK' {
    $script:fakeHome = Join-Path $testRoot 'jdk-install'
    $script:hashChecked = $false
    function Get-TongxiDownload {
        param($Uri,$Destination)
        if ($Uri -match '/assets/latest/') {
            $json = '[{"binary":{"package":{"link":"https://github.com/adoptium/temurin21-binaries/releases/download/test/jdk.zip","checksum":"' + ('a'*64) + '"}}}]'
            [IO.File]::WriteAllText($Destination,$json)
        } else { [IO.File]::WriteAllText($Destination,'mock zip') }
    }
    function Assert-TongxiHash { param($Archive,$Expected,$Algorithm) Assert-True ($Expected -eq ('a'*64) -and $Algorithm -eq 'SHA256') 'Wrong checksum'; $script:hashChecked=$true }
    function Expand-TongxiArchive { param($Archive,$Destination) Assert-True $script:hashChecked 'Must check hash before extraction'; New-Item -ItemType Directory -Path (Join-Path $Destination 'jdk-21') -Force | Out-Null }
    function Test-TongxiJdk { return $true }
    $homePath = Install-TongxiJdk $script:fakeHome
    Assert-True ($homePath -like '*jdk-21') 'Installer did not return JDK'
}
Test-Case 'Untrusted JDK metadata is rejected before archive download' {
    function Get-TongxiDownload { param($Uri,$Destination) [IO.File]::WriteAllText($Destination,'[{"binary":{"package":{"link":"https://evil.example/jdk.zip","checksum":"bad"}}}]') }
    Assert-Throws { Install-TongxiJdk (Join-Path $testRoot 'untrusted') } 'Unexpected JDK download provider'
}
Test-Case 'Maven installer verifies SHA512 before extraction' {
    $script:mavenHashChecked = $false
    function Get-TongxiDownload { param($Uri,$Destination) [IO.File]::WriteAllText($Destination,('b'*128)) }
    function Assert-TongxiHash { param($Archive,$Expected,$Algorithm) Assert-True ($Expected -eq ('b'*128) -and $Algorithm -eq 'SHA512') 'Wrong Maven checksum';$script:mavenHashChecked=$true }
    function Expand-TongxiArchive { Assert-True $script:mavenHashChecked 'Hash not verified' }
    function Test-TongxiMaven { return $true }
    $exe = Install-TongxiMaven (Join-Path $testRoot 'maven-install')
    Assert-True ($exe -like '*apache-maven-3.9.9\bin\mvn.cmd') 'Wrong Maven path'
}
Write-Host "Bootstrap tests passed: $script:passed. Temporary fixtures: $testRoot"
