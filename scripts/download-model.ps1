[CmdletBinding()]
param([string]$Proxy='', [int]$Parallel=6)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$manifest=Get-Content -LiteralPath (Join-Path $root 'models\model-manifest.json') -Raw | ConvertFrom-Json
$target=Join-Path $root ('models\'+$manifest.file)
if ((Test-Path -LiteralPath $target) -and (Get-Item -LiteralPath $target).Length -eq $manifest.size_bytes) {
    if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLower() -eq $manifest.sha256) { Write-Host 'Model already verified.'; return }
    throw 'Existing model has incorrect SHA256; preserve it and inspect before retrying.'
}
$parts=Join-Path $root 'runtime\downloads\model-parts'
New-Item -ItemType Directory -Force -Path $parts | Out-Null
$chunk=32MB
$count=[int][Math]::Ceiling($manifest.size_bytes/$chunk)
$url='https://modelscope.cn/api/v1/models/unsloth/Qwen3-4B-Instruct-2507-GGUF/repo?Revision=master&FilePath='+$manifest.file
$running=@()
try {
    for($i=0;$i -lt $count;$i++) {
        $begin=[long]$i*$chunk
        $end=[Math]::Min($manifest.size_bytes-1,$begin+$chunk-1)
        $part=Join-Path $parts ('{0:D3}.part' -f $i)
        if ((Test-Path -LiteralPath $part) -and (Get-Item -LiteralPath $part).Length -eq ($end-$begin+1)) { continue }
        while($running.Count -ge $Parallel) {
            $finished=@($running | Where-Object {$_.Process.HasExited})
            $running=@($running | Where-Object {!$_.Process.HasExited})
            foreach($entry in $finished) { if($entry.Process.ExitCode -ne 0){throw "Download failed: part $($entry.Index)"}; $entry.Process.Dispose() }
            if($running.Count -ge $Parallel){Start-Sleep -Milliseconds 400}
        }
        $arguments=@('--fail','--location','--retry','5','--retry-all-errors','--connect-timeout','20','--max-time','300','--silent','--show-error','--range',"$begin-$end",'--output',('"'+$part+'"'),('"'+$url+'&part='+$i+'"'))
        if($Proxy){$arguments+=@('--proxy',$Proxy)}
        $proc=Start-Process -FilePath 'curl.exe' -ArgumentList $arguments -WindowStyle Hidden -PassThru
        $running+=@{Process=$proc;Index=$i}
        Write-Host "Scheduled part $($i+1)/$count"
    }
    foreach($entry in $running){$entry.Process.WaitForExit();if($entry.Process.ExitCode -ne 0){throw "Download failed: part $($entry.Index)"};$entry.Process.Dispose()}
    $running=@()
    $stream=[IO.File]::Create($target)
    try {
        for($i=0;$i -lt $count;$i++) {
            $part=Join-Path $parts ('{0:D3}.part' -f $i)
            $expected=[Math]::Min([long]$chunk,[long]$manifest.size_bytes-[long]$i*$chunk)
            if((Get-Item -LiteralPath $part).Length -ne $expected){throw "Incorrect part size: $i"}
            $inputPart=[IO.File]::OpenRead($part)
            try{$inputPart.CopyTo($stream)}finally{$inputPart.Dispose()}
        }
    }finally{$stream.Dispose()}
    $hash=(Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLower()
    if($hash -ne $manifest.sha256){throw "Model SHA256 mismatch: $hash"}
    Write-Host "Model verified: $hash"
}finally{foreach($entry in $running){if(!$entry.Process.HasExited){$entry.Process.Kill()}}}
