# ZIP64 packaging, no Compress-Archive 2GB entry limit. Never includes developer data or keys.
[CmdletBinding()]
param([string]$ReleaseDirectory='',
      [string]$StageRoot,[switch]$StageOnly)
$ErrorActionPreference='Stop'
$source=Split-Path -Parent $PSScriptRoot
if(!$ReleaseDirectory){$ReleaseDirectory=Join-Path (Split-Path -Parent $source) 'release'}
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
New-Item -ItemType Directory -Force -Path $ReleaseDirectory | Out-Null
if(!$StageRoot) {
    $StageRoot=Join-Path $ReleaseDirectory ('staging-'+[guid]::NewGuid().ToString('N')+'\Tongxi')
    New-Item -ItemType Directory -Path $StageRoot -Force | Out-Null
    $fileList=@()
    foreach($directory in @('app','src','tests','scripts','models','.tools\jdk21','runtime\python','runtime\native')) {
        $fileList+=Get-ChildItem -LiteralPath (Join-Path $source $directory) -Recurse -File
    }
    foreach($name in @('portable.ps1','desktop.ps1','start.cmd','start-local.ps1','start.ps1','bootstrap.ps1','bootstrap-maven.ps1','pom.xml','LICENSE','THIRD_PARTY_NOTICES.md','runtime\runtime-manifest.json','runtime\requirements-local.txt')) {
        $fileList+=Get-Item -LiteralPath (Join-Path $source $name)
    }
    $fileList+=Get-ChildItem -LiteralPath $source -Filter '*.cmd' -File
    foreach($file in $fileList | Sort-Object FullName -Unique) {
        $relative=$file.FullName.Substring($source.Length+1)
        if($relative -match '(\\__pycache__\\|\.pyc$|\\direct_url\.json$)' -or $relative -match '^runtime\\python\\site-packages\\(pip(?:-[^\\]+\.dist-info)?|bin|include|lib)\\'){continue}
        $destination=Join-Path $StageRoot $relative
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destination) | Out-Null
        Copy-Item -LiteralPath $file.FullName -Destination $destination
        if($file.Extension -eq '.ps1') {
            # Windows PowerShell 5.1 requires a BOM for scripts containing non-ASCII.
            [IO.File]::WriteAllText($destination,[IO.File]::ReadAllText($destination),[Text.UTF8Encoding]::new($true))
        }
    }
    Copy-Item -LiteralPath (Join-Path $source 'README_PORTABLE.md') -Destination (Join-Path $StageRoot 'README.md')
    [IO.File]::WriteAllText((Join-Path $StageRoot '.env'),(@(
        '# Clean portable defaults; no personal credentials or absolute paths.',
        'LLM_MODE=local','HOST=127.0.0.1','PORT=8001','LOCAL_TIMEOUT=240',
        'LOCAL_CONTEXT=8192','LOCAL_BATCH=512','LOCAL_MAX_TOKENS=192','LOCAL_TEMPERATURE=0.65'
    ) -join "`r`n")+"`r`n",[Text.UTF8Encoding]::new($false))
    Write-Host "Stage ready: $StageRoot"
}
if($StageOnly){return}
if(!(Test-Path -LiteralPath (Join-Path $StageRoot 'PORTABLE_VALIDATION.md'))){throw 'Add the release validation report before finalizing.'}
# Staging is never used as the QA working directory, so no generated data may be present.
foreach($directory in @('data','logs','target','.m2','runtime\downloads','runtime\venv')) {
    if(Test-Path -LiteralPath (Join-Path $StageRoot $directory)){throw "Unexpected private/developer files in stage: $directory"}
}
$lines=@(Get-ChildItem -LiteralPath $StageRoot -Recurse -File | Where-Object Name -ne 'SHA256SUMS.txt' | Sort-Object FullName | ForEach-Object {
    (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()+'  '+$_.FullName.Substring($StageRoot.Length+1).Replace('\','/')
})
[IO.File]::WriteAllLines((Join-Path $StageRoot 'SHA256SUMS.txt'),$lines,[Text.UTF8Encoding]::new($false))
$archivePath=Join-Path $ReleaseDirectory (([char]0x540C)+([char]0x5E2D)+'_ThreeModes_Windows_x64_20261127.zip')
if(Test-Path -LiteralPath $archivePath){throw "Release already exists; choose a new release directory: $archivePath"}
$stream=[IO.File]::Open($archivePath,[IO.FileMode]::CreateNew)
$archive=[IO.Compression.ZipArchive]::new($stream,[IO.Compression.ZipArchiveMode]::Create,$false,[Text.Encoding]::UTF8)
try {
    foreach($file in Get-ChildItem -LiteralPath $StageRoot -Recurse -File | Sort-Object FullName) {
        $name='Tongxi/'+$file.FullName.Substring($StageRoot.Length+1).Replace('\','/')
        $level=if($file.Extension -eq '.gguf'){[IO.Compression.CompressionLevel]::NoCompression}else{[IO.Compression.CompressionLevel]::Fastest}
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$name,$level) | Out-Null
    }
} finally {$archive.Dispose();$stream.Dispose()}
$hash=(Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash.ToLowerInvariant()
[IO.File]::WriteAllText($archivePath+'.sha256.txt',$hash+'  '+[IO.Path]::GetFileName($archivePath)+"`r`n",[Text.UTF8Encoding]::new($false))
Write-Host "Final ZIP: $archivePath"
Write-Host "SHA256: $hash"
Write-Host "Files: $($lines.Count); Bytes: $((Get-Item -LiteralPath $archivePath).Length)"
