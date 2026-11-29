# Verify packaged immutable files; runtime data and logs are intentionally not listed.
[CmdletBinding()]
param([string]$Root='')
$ErrorActionPreference='Stop'
if(!$Root){$Root=Split-Path -Parent $PSScriptRoot}
$rootPath=[IO.Path]::GetFullPath($Root)
$count=0
foreach($line in [IO.File]::ReadAllLines((Join-Path $rootPath 'SHA256SUMS.txt'))) {
    if($line -notmatch '^([a-fA-F0-9]{64})  (.+)$'){throw 'Invalid SHA256 manifest line.'}
    $expected=$Matches[1];$relative=$Matches[2]
    $file=[IO.Path]::GetFullPath((Join-Path $rootPath $relative))
    if(!$file.StartsWith($rootPath.TrimEnd('\')+'\',[StringComparison]::OrdinalIgnoreCase)){throw 'Unsafe manifest path.'}
    if(!(Test-Path -LiteralPath $file -PathType Leaf)){throw "Missing: $relative"}
    if((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $expected){throw "SHA256 mismatch: $relative"}
    $count++
}
Write-Host "SHA256 PASS: $count immutable files. User data/logs are not part of the package manifest."
