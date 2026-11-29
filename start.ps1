# Automatically prepares a project-local JDK/Maven when needed (Windows PS 5.1+).
[CmdletBinding()]
param(
    [ValidateRange(1,65535)][int]$Port,
    [string]$BindAddress,
    [string]$JavaHome,
    [switch]$Check,
    [switch]$Build,
    [switch]$Test,
    [switch]$SetupOnly,
    [switch]$NoDownload,
    [switch]$Desktop,
    [switch]$NoBrowser
)
$ErrorActionPreference = 'Stop'
$workspace = $PSScriptRoot
try {
    . (Join-Path $PSScriptRoot 'bootstrap.ps1')
    $jar = Join-Path $PSScriptRoot 'app\tongxi-web.jar'
    $needsBuild = $Build -or $Test -or !(Test-Path -LiteralPath $jar -PathType Leaf)
    $environment = Resolve-TongxiEnvironment -ToolsDirectory (Join-Path $PSScriptRoot '.tools') -PreferredHome $JavaHome -NeedMaven:($needsBuild -or $SetupOnly) -Check:$Check -NoDownload:$NoDownload
    if ($Check) {
        Write-Host "JDK: $($environment.JavaHome)"
        Write-Host "Maven: $($environment.Maven)"
        Write-Host "Built JAR available: $(Test-Path -LiteralPath $jar)"
        Write-Host 'Check only: no downloads, no database/Redis/model connections.'
        if (!$environment.Ready) { Write-Host 'Required tools are missing; normal startup will download them automatically.'; exit 1 }
        exit 0
    }
    if ($SetupOnly) { Write-Host 'Environment ready. No service was started.'; exit 0 }
    $javaExe = Join-Path $environment.JavaHome 'bin\java.exe'
    if ($needsBuild) {
        $previousJavaHome = $env:JAVA_HOME
        try {
            $env:JAVA_HOME = $environment.JavaHome
            $mavenArgs = @('-f', (Join-Path $PSScriptRoot 'pom.xml'), "-Dmaven.repo.local=$(Join-Path $PSScriptRoot '.m2')", '-B', '-ntp', 'package')
            if (!$Test) { $mavenArgs += '-DskipTests' }
            if ($NoDownload) { $mavenArgs += '--offline' }
            Write-Host 'Building application. Missing project dependencies are downloaded by Maven unless -NoDownload is set.'
            & $environment.Maven @mavenArgs
            if ($LASTEXITCODE -ne 0) { throw 'Build failed. Check the Maven messages above (network/proxy, dependencies, or source errors), then retry.' }
            New-Item -ItemType Directory -Force -Path (Join-Path $PSScriptRoot 'app') | Out-Null
            Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'target\tongxi-web-1.0.0.jar') -Destination $jar -Force
        } finally { $env:JAVA_HOME = $previousJavaHome }
    }
    if ($Test) { exit 0 }
    if ($Desktop) {
        . (Join-Path $PSScriptRoot 'desktop.ps1')
        Start-TongxiDesktop -JavaExe $javaExe -Jar $jar -Workspace $workspace -PreferredPort $Port -NoBrowser:$NoBrowser
        exit 0
    }
    $launchArgs = @("-Dtongxi.home=$workspace", '-Dfile.encoding=UTF-8', '-jar', $jar)
    if ($PSBoundParameters.ContainsKey('Port')) { $launchArgs += "--server.port=$Port" }
    if ($PSBoundParameters.ContainsKey('BindAddress')) { $launchArgs += "--server.address=$BindAddress" }
    Write-Host 'Starting Tongxi Java Web. Press Ctrl+C to stop.'
    & $javaExe @launchArgs
    exit $LASTEXITCODE
} catch {
    Write-Host "Startup failed: $($_.Exception.Message)" -ForegroundColor Red
    Write-Host 'No global environment was changed. Check network/proxy or specify an installed JDK with -JavaHome.'
    exit 1
}
