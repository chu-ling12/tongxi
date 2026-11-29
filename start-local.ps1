[CmdletBinding()]
param([int]$Port=8001,[switch]$NoBrowser)
& (Join-Path $PSScriptRoot 'portable.ps1') -Mode local -Port $Port -NoBrowser:$NoBrowser
