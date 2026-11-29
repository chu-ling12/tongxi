# Shared Windows PowerShell 5.1+ environment bootstrap. Dot-source to use.
function Test-TongxiJdk {
    param([string]$HomePath)
    if (!$HomePath) { return $false }
    $release = Join-Path $HomePath 'release'
    $java = Join-Path $HomePath 'bin\java.exe'
    if (!(Test-Path -LiteralPath $release -PathType Leaf) -or !(Test-Path -LiteralPath $java -PathType Leaf) -or !(Test-Path -LiteralPath (Join-Path $HomePath 'bin\javac.exe') -PathType Leaf)) { return $false }
    $version = Get-Content -LiteralPath $release | Where-Object { $_ -match '^JAVA_VERSION=' } | Select-Object -First 1
    if ($version -notmatch '"(\d+)' -or [int]$Matches[1] -lt 17) { return $false }
    $previous = $ErrorActionPreference
    try { $ErrorActionPreference = 'Continue'; $null = & $java -version 2>&1; return $LASTEXITCODE -eq 0 } catch { return $false } finally { $ErrorActionPreference = $previous }
}

function Find-TongxiJdk {
    param([string]$ToolsDirectory, [string]$PreferredHome)
    $candidates = @($PreferredHome, $env:JAVA_HOME)
    if (Test-Path -LiteralPath $ToolsDirectory) {
        foreach ($folder in Get-ChildItem -LiteralPath $ToolsDirectory -Directory -Filter 'jdk*') {
            $candidates += $folder.FullName
            $candidates += @(Get-ChildItem -LiteralPath $folder.FullName -Directory | Select-Object -ExpandProperty FullName)
        }
    }
    foreach ($commandName in @('javac.exe', 'java.exe')) {
        foreach ($command in @(Get-Command $commandName -All -ErrorAction SilentlyContinue)) {
            $candidates += Split-Path -Parent (Split-Path -Parent $command.Source)
        }
    }
    foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)})) {
        if (!$base) { continue }
        foreach ($vendor in @('Java', 'Eclipse Adoptium', 'Microsoft')) {
            $vendorPath = Join-Path $base $vendor
            if (Test-Path -LiteralPath $vendorPath) { $candidates += @(Get-ChildItem -LiteralPath $vendorPath -Directory -Filter '*jdk*' | Select-Object -ExpandProperty FullName) }
        }
    }
    foreach ($candidate in ($candidates | Where-Object { $_ } | Select-Object -Unique)) {
        if (Test-TongxiJdk $candidate) { return $candidate }
    }
    return $null
}

function Test-TongxiMaven {
    param([string]$Executable)
    if (!$Executable -or !(Test-Path -LiteralPath $Executable -PathType Leaf)) { return $false }
    $previous = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $output = (& $Executable -version 2>&1 | Out-String)
        if ($LASTEXITCODE -ne 0) { return $false }
        if ($output -match 'Apache Maven (\d+)\.(\d+)') { return ([int]$Matches[1] -gt 3 -or ([int]$Matches[1] -eq 3 -and [int]$Matches[2] -ge 9)) }
        return $false
    } catch { return $false } finally { $ErrorActionPreference = $previous }
}

function Find-TongxiMaven {
    param([string]$ToolsDirectory)
    $candidates = @()
    $command = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if ($command) { $candidates += $command.Source }
    if (Test-Path -LiteralPath $ToolsDirectory) {
        foreach ($folder in Get-ChildItem -LiteralPath $ToolsDirectory -Directory) {
            $candidates += Join-Path $folder.FullName 'bin\mvn.cmd'
            if ($folder.Name -like 'maven-*') {
                foreach ($child in Get-ChildItem -LiteralPath $folder.FullName -Directory) { $candidates += Join-Path $child.FullName 'bin\mvn.cmd' }
            }
        }
    }
    foreach ($candidate in $candidates) { if (Test-TongxiMaven $candidate) { return $candidate } }
    return $null
}

function Get-TongxiDownload {
    param([string]$Uri, [string]$Destination)
    if ([uri]$Uri -and ([uri]$Uri).Scheme -ne 'https') { throw 'Only HTTPS downloads are allowed.' }
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        try {
            Write-Host "Downloading ($attempt/3): $Uri"
            Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $Destination -TimeoutSec 600 -ErrorAction Stop
            return
        } catch {
            if ($attempt -eq 3) { throw "Download failed. Check network/proxy and retry. URL: $Uri. $($_.Exception.Message)" }
            Start-Sleep -Milliseconds 500
        }
    }
}

function Assert-TongxiHash {
    param([string]$Archive, [string]$Expected, [ValidateSet('SHA256','SHA512')][string]$Algorithm)
    $length = if ($Algorithm -eq 'SHA256') { 64 } else { 128 }
    if ($Expected -notmatch "^[a-fA-F0-9]{$length}$") { throw 'Invalid checksum from download provider.' }
    if ((Get-FileHash -LiteralPath $Archive -Algorithm $Algorithm).Hash -ne $Expected) { throw 'Checksum mismatch. The downloaded archive will not be extracted or executed. Retry on a trusted network.' }
}

function Expand-TongxiArchive {
    param([string]$Archive, [string]$Destination)
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $target = [IO.Path]::GetFullPath($Destination).TrimEnd('\','/') + [IO.Path]::DirectorySeparatorChar
    $zip = [IO.Compression.ZipFile]::OpenRead($Archive)
    try {
        foreach ($entry in $zip.Entries) {
            $name = $entry.FullName.Replace('/', '\')
            if ($name.Contains(':') -or [IO.Path]::IsPathRooted($name)) { throw 'Unsafe absolute ZIP entry.' }
            $resolved = [IO.Path]::GetFullPath((Join-Path $Destination $name))
            if (!$resolved.StartsWith($target, [StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe ZIP entry outside installation directory.' }
        }
    } finally { $zip.Dispose() }
    # Destination is unique; do not overwrite existing installations.
    if (Test-Path -LiteralPath $Destination) { throw 'Installation destination already exists.' }
    Expand-Archive -LiteralPath $Archive -DestinationPath $Destination -ErrorAction Stop
}

function Install-TongxiJdk {
    param([string]$ToolsDirectory)
    $arch = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString()
    if ($arch -eq 'X64') { $arch = 'x64' } elseif ($arch -eq 'Arm64') { $arch = 'aarch64' } else { throw 'Automatic JDK setup requires Windows x64 or ARM64.' }
    New-Item -ItemType Directory -Force -Path $ToolsDirectory | Out-Null
    $id = [guid]::NewGuid().ToString('N')
    $metadata = Join-Path $ToolsDirectory "jdk-$id.metadata.json"
    Get-TongxiDownload "https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=$arch&image_type=jdk&os=windows&vendor=eclipse" $metadata
    $assets = @(Get-Content -LiteralPath $metadata -Raw | ConvertFrom-Json)
    if (!$assets.Count) { throw 'No compatible JDK was returned by Adoptium.' }
    $package = $assets[0].binary.package
    if (!$package.link -or $package.link -notmatch '^https://github\.com/adoptium/temurin21-binaries/releases/download/') { throw 'Unexpected JDK download provider.' }
    $archive = Join-Path $ToolsDirectory "jdk-$id.zip"
    Get-TongxiDownload $package.link $archive
    Assert-TongxiHash $archive $package.checksum SHA256
    $destination = Join-Path $ToolsDirectory "jdk-21-$id"
    Expand-TongxiArchive $archive $destination
    foreach ($folder in Get-ChildItem -LiteralPath $destination -Directory) {
        if (Test-TongxiJdk $folder.FullName) { return $folder.FullName }
    }
    throw 'Downloaded JDK failed validation. No global environment was changed.'
}

function Install-TongxiMaven {
    param([string]$ToolsDirectory)
    New-Item -ItemType Directory -Force -Path $ToolsDirectory | Out-Null
    $id = [guid]::NewGuid().ToString('N')
    $archive = Join-Path $ToolsDirectory "maven-$id.zip"
    $checksum = "$archive.sha512"
    $uri = 'https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip'
    Get-TongxiDownload "$uri.sha512" $checksum
    Get-TongxiDownload $uri $archive
    $expected = ((Get-Content -LiteralPath $checksum -Raw).Trim() -split '\s+')[0]
    Assert-TongxiHash $archive $expected SHA512
    $destination = Join-Path $ToolsDirectory "maven-3.9.9-$id"
    Expand-TongxiArchive $archive $destination
    $executable = Join-Path $destination 'apache-maven-3.9.9\bin\mvn.cmd'
    if (!(Test-TongxiMaven $executable)) { throw 'Downloaded Maven failed validation.' }
    return $executable
}

function Resolve-TongxiEnvironment {
    param([string]$ToolsDirectory, [string]$PreferredHome, [switch]$NeedMaven, [switch]$NoDownload, [switch]$Check)
    $jdk = Find-TongxiJdk $ToolsDirectory $PreferredHome
    if (!$jdk -and !$Check) {
        if ($NoDownload) { throw 'JDK 17+ is missing and downloads are disabled. Set JAVA_HOME or pass -JavaHome.' }
        Write-Host 'JDK 17+ not found. Installing project-local Temurin JDK 21...'
        $jdk = Install-TongxiJdk $ToolsDirectory
    }
    $maven = $null
    $previousJavaHome = $env:JAVA_HOME
    try {
        if ($jdk) { $env:JAVA_HOME = $jdk }
        if ($NeedMaven -or $Check) { $maven = Find-TongxiMaven $ToolsDirectory }
        if ($NeedMaven -and !$maven -and !$Check) {
            if ($NoDownload) { throw 'Maven 3.9+ is missing and downloads are disabled.' }
            Write-Host 'Maven 3.9+ not found. Installing project-local Maven...'
            $maven = Install-TongxiMaven $ToolsDirectory
        }
    } finally { $env:JAVA_HOME = $previousJavaHome }
    return [pscustomobject]@{ JavaHome=$jdk; Maven=$maven; Ready=([bool]$jdk -and (!$NeedMaven -or [bool]$maven)) }
}
