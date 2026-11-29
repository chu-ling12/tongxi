# Compatibility entry: automatically prepare both JDK and Maven.
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'start.ps1') -SetupOnly
exit $LASTEXITCODE
