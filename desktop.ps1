# Windows desktop helpers; compatible with Windows PowerShell 5.1.
function Get-TongxiDesktopPort {
    param([string]$Workspace, [int]$PreferredPort)
    if ($PreferredPort) { return $PreferredPort }
    if ($env:PORT) { return [int]$env:PORT }
    $file = if ($env:TONGXI_ENV_FILE) { $env:TONGXI_ENV_FILE } else { Join-Path $Workspace '.env' }
    if (Test-Path -LiteralPath $file) {
        foreach ($raw in Get-Content -LiteralPath $file -Encoding UTF8) {
            $line = $raw.TrimStart([char]0xFEFF).Trim()
            if ($line -match '^PORT\s*=\s*(.+)$') {
                $value = $Matches[1].Trim().Trim('"', "'")
                if ($value) { return [int]$value }
            }
        }
    }
    return 8000
}

function Find-TongxiDesktopPort {
    param([int]$PreferredPort)
    if ($PreferredPort -lt 1 -or $PreferredPort -gt 65535) { throw 'Invalid PORT: use a number between 1 and 65535.' }
    for ($offset=0; $offset -lt 100; $offset++) {
        $candidate = 1 + (($PreferredPort - 1 + $offset) % 65535)
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $candidate)
        try { $listener.Start(); return $candidate } catch { } finally { $listener.Stop() }
    }
    throw 'No available local port found. Close unused applications and retry.'
}

function Wait-TongxiDesktopReady {
    param($Process, [string]$Url, [int]$TimeoutSeconds=90)
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        if ($Process.HasExited) { throw "Java exited before startup completed (exit code $($Process.ExitCode))." }
        try {
            $health = Invoke-RestMethod -Uri "$Url/api/health" -TimeoutSec 2 -ErrorAction Stop
            if ($health.ok -and $health.runtime -eq 'java') { return }
        } catch { }
        Start-Sleep -Milliseconds 300
    }
    throw "Startup timed out after $TimeoutSeconds seconds. Check the logs."
}

function Start-TongxiDesktop {
    param([string]$JavaExe, [string]$Jar, [string]$Workspace, [int]$PreferredPort, [switch]$NoBrowser)
    $port = Find-TongxiDesktopPort (Get-TongxiDesktopPort $Workspace $PreferredPort)
    $url = "http://127.0.0.1:$port"
    $logDirectory = Join-Path $Workspace 'logs'
    New-Item -ItemType Directory -Force -Path $logDirectory | Out-Null
    $runId = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $stdout = Join-Path $logDirectory "$runId.stdout.log"
    $stderr = Join-Path $logDirectory "$runId.stderr.log"
    $process = $null
    try {
        Write-Host "Starting Tongxi at $url ..."
        Write-Host "Logs: $logDirectory"
        # Quotes are necessary because Start-Process joins argument arrays on Windows.
        $process = Start-Process -FilePath $JavaExe -ArgumentList @("`"-Dtongxi.home=$Workspace`"", '-Dfile.encoding=UTF-8', '-Djava.net.useSystemProxies=true', '-jar', "`"$Jar`"", '--server.address=127.0.0.1', "--server.port=$port") -WorkingDirectory $Workspace -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
        Wait-TongxiDesktopReady $process $url
        Write-Host "Ready: $url" -ForegroundColor Green
        Write-Host 'Keep this window open while using the app.'
        Write-Host 'Press Q to stop the server and close this launcher cleanly.'
        if (!$NoBrowser) {
            try { Start-Process $url | Out-Null } catch { Write-Host "Browser could not be opened automatically. Open $url manually." -ForegroundColor Yellow }
        }
        while (!$process.WaitForExit(300)) {
            if (![Console]::IsInputRedirected -and [Console]::KeyAvailable) {
                if ([Console]::ReadKey($true).Key -eq [ConsoleKey]::Q) { return }
            }
        }
        if ($process.ExitCode -ne 0) { throw "Java exited with code $($process.ExitCode)." }
    } catch {
        throw "$($_.Exception.Message) Logs: $stdout ; $stderr"
    } finally {
        if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id -ErrorAction SilentlyContinue; $process.WaitForExit() }
        if ($process) { $process.Dispose() }
    }
}
