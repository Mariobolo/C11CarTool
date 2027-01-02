param(
    [string]$Adb = 'C:\Mario\platform-tools\adb.exe',
    [string]$Serial = '192.168.43.1:5555',
    [int]$Minutes = 60,
    [int]$ExtraSeconds = 15,
    [int]$PollSeconds = 10,
    [int]$OfflineGraceSeconds = 120,
    [string]$OutDir = (Join-Path ([System.IO.Path]::GetTempPath()) 'c11-oncar-soak'),
    [switch]$SelfCheck
)

# ASCII-only on purpose (Windows PowerShell 5.1 parses BOM-less scripts as ANSI).
# Chinese UI labels are matched via .NET regex \uXXXX escapes.

function Get-UiTexts([string]$xml) {
    if (-not $xml) { return @() }
    $ms = [regex]::Matches($xml, 'text="([^"]*)"')
    $out = @()
    foreach ($m in $ms) { $out += $m.Groups[1].Value }
    return $out
}

function Get-StatusText([string]$xml) {
    $pat = '\u5f55\u5236\u4e2d|\u505c\u6b62\u4e2d|\u5df2\u505c\u6b62|\u7a7a\u95f2|\u542f\u52a8\u4e2d|\u65e0\u6cd5|\u5931\u8d25'
    foreach ($t in (Get-UiTexts $xml)) {
        if ($t -match $pat) { return $t }
    }
    return ''
}

function Get-TapCenter([string]$xml, [string]$textRegex) {
    if (-not $xml) { return $null }
    $rx = 'text="' + $textRegex + '"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
    $m = [regex]::Match($xml, $rx)
    if (-not $m.Success) { return $null }
    $x = ([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2
    $y = ([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2
    return [pscustomobject]@{ X = [int]$x; Y = [int]$y }
}

if ($SelfCheck) {
    $start = [string][char]0x5F00 + [char]0x59CB
    $stop = [string][char]0x505C + [char]0x6B62
    $rec = [string][char]0x5F55 + [char]0x5236 + [char]0x4E2D
    $sample = '<node text="' + $start + '" bounds="[10,20][110,80]" /><node text="' + $stop + '" bounds="[200,400][300,460]" /><node text="' + $rec + '  -  fg" bounds="[0,0][100,30]" />'
    $c1 = Get-TapCenter $sample '\u5f00\u59cb'
    $c2 = Get-TapCenter $sample '\u505c\u6b62'
    $st = Get-StatusText $sample
    if (-not $c1 -or $c1.X -ne 60 -or $c1.Y -ne 50) { throw 'SelfCheck start button center failed' }
    if (-not $c2 -or $c2.X -ne 250 -or $c2.Y -ne 430) { throw 'SelfCheck stop button center failed' }
    if ($st -notmatch $rec) { throw 'SelfCheck status extraction failed' }
    Write-Output 'SELFCHECK_OK start=(60,50) stop=(250,430) status_matched=recording'
    exit 0
}

$ErrorActionPreference = 'Continue'
if (-not (Test-Path -LiteralPath $Adb)) { Write-Output "ERROR missing adb: $Adb"; exit 2 }
$runId = Get-Date -Format 'yyyyMMdd_HHmmss'
$runDir = Join-Path $OutDir ("soak_" + $runId)
New-Item -ItemType Directory -Force -Path $runDir | Out-Null
$runLog = Join-Path $runDir 'run.log'
$script:callId = 0
$script:runLog = $runLog

function Log([string]$msg) {
    $line = "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $msg"
    Write-Output $line
    Add-Content -LiteralPath $script:runLog -Value $line -Encoding UTF8
}

function Invoke-Adb([string[]]$AdbArgs, [int]$TimeoutMs = 10000) {
    # Use System.Diagnostics.Process directly: Windows PowerShell 5.1 Start-Process -PassThru
    # can leave .ExitCode $null even after exit, which made the first version reject success taps.
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Adb
    $quoted = @()
    foreach ($a in $AdbArgs) {
        $t = [string]$a
        if ($t -match '[\s"]') { $quoted += ('"' + ($t -replace '"', '\"') + '"') } else { $quoted += $t }
    }
    $psi.Arguments = ($quoted -join ' ')
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    try { [void]$proc.Start() } catch {
        return [pscustomobject]@{ ExitCode = -2; StdOut = ''; StdErr = [string]$_.Exception.Message; TimedOut = $false }
    }
    $outTask = $proc.StandardOutput.ReadToEndAsync()
    $errTask = $proc.StandardError.ReadToEndAsync()
    if (-not $proc.WaitForExit($TimeoutMs)) {
        try { $proc.Kill() } catch { }
        return [pscustomobject]@{ ExitCode = -1; StdOut = ''; StdErr = 'timeout'; TimedOut = $true }
    }
    $proc.WaitForExit()
    $o = ''; $e = ''
    try { $o = $outTask.Result } catch { }
    try { $e = $errTask.Result } catch { }
    return [pscustomobject]@{ ExitCode = [int]$proc.ExitCode; StdOut = [string]$o; StdErr = [string]$e; TimedOut = $false }
}

function Test-DeviceOnline {
    $r = Invoke-Adb @('devices') 5000
    if ($r.TimedOut) { return $false }
    $escaped = [regex]::Escape($Serial)
    return ($r.StdOut -match ($escaped + '\s+device\b'))
}

function Get-ServiceText {
    $r = Invoke-Adb @('-s', $Serial, 'shell', 'dumpsys', 'activity', 'services', 'com.c11.dvr') 8000
    if ($r.TimedOut) { return '' }
    return $r.StdOut
}

function Get-UiXml {
    $r1 = Invoke-Adb @('-s', $Serial, 'shell', 'uiautomator', 'dump', '/data/local/tmp/ui_c11_soak.xml') 10000
    if ($r1.TimedOut) { return '' }
    $r2 = Invoke-Adb @('-s', $Serial, 'shell', 'cat', '/data/local/tmp/ui_c11_soak.xml') 8000
    if ($r2.TimedOut) { return '' }
    return $r2.StdOut
}

$totalSeconds = $Minutes * 60 + $ExtraSeconds
Log "soak harness start serial=$Serial planned_seconds=$totalSeconds out=$runDir"
if (-not (Test-DeviceOnline)) { Log 'ERROR device offline at start; abort before any start action'; exit 2 }

$wakeHeld = $false
$cap = $null
try {
    try {
        Add-Type -Namespace C11Native -Name Power -MemberDefinition '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint esFlags);' -ErrorAction Stop
        [void][C11Native.Power]::SetThreadExecutionState([uint32]2147483651)  # ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED
        $wakeHeld = $true
        Log 'host wake lock requested (system+display required, continuous)'
    } catch { Log ("WARN host wake lock unavailable: " + $_.Exception.Message) }

    $r = Invoke-Adb @('-s', $Serial, 'shell', 'am', 'start', '-n', 'com.c11.dvr/com.c11.dvr.rec.RecordingActivity') 8000
    Start-Sleep -Seconds 2
    $xml = Get-UiXml
    $status = Get-StatusText $xml
    Log "status before start=[$status]"
    if ($status -match '\u5f55\u5236\u4e2d') { Log 'ERROR already recording; refusing to start another session'; exit 3 }
    $tap = Get-TapCenter $xml '\u5f00\u59cb'
    if (-not $tap) { Set-Content -LiteralPath (Join-Path $runDir 'ui_before_start.xml') -Value $xml -Encoding UTF8; Log 'ERROR start button not found; see ui_before_start.xml'; exit 4 }

    $tagLog = Join-Path $runDir 'dvr_tags.log'
    $tagErr = Join-Path $runDir 'dvr_tags.err'
    $cap = Start-Process -FilePath $Adb -ArgumentList @('-s', $Serial, 'logcat', '-v', 'time', '-s', 'DvrSvc:V', 'MuxSink:V', 'SafeMp4Writer:V') -NoNewWindow -PassThru -RedirectStandardOutput $tagLog -RedirectStandardError $tagErr
    Log "tag logcat capture started pid=$($cap.Id) file=$tagLog"

    $r = Invoke-Adb @('-s', $Serial, 'shell', 'input', 'tap', "$($tap.X)", "$($tap.Y)") 5000
    if ($r.TimedOut -or $r.ExitCode -ne 0) { Log 'ERROR tap start timed out/failed'; exit 5 }
    $started = Get-Date
    Log "TAPPED START at ($($tap.X),$($tap.Y))"

    $recording = $false
    $startupOffline = $false
    for ($i = 0; $i -lt 8; $i++) {
        Start-Sleep -Seconds 2
        if (-not (Test-DeviceOnline)) { $startupOffline = $true; continue }
        $svc = Get-ServiceText
        if ($svc -match 'RecordService') { $recording = $true; break }
    }
    if (-not $recording) {
        if ($startupOffline) {
            Log 'ERROR device offline while confirming RecordService after start; abort (recording unconfirmed; no stop tap sent)'
        } else {
            Log 'ERROR RecordService not observed after start; abort'
        }
        exit 5
    }
    Log 'RecordService observed running; soak timer active'

    $nextProgress = 60
    $offlineSince = $null
    while ($true) {
        $elapsed = [int]((Get-Date) - $started).TotalSeconds
        if ($elapsed -ge $totalSeconds) { break }
        $sleep = [Math]::Min($PollSeconds, $totalSeconds - $elapsed)
        if ($sleep -gt 0) { Start-Sleep -Seconds $sleep }
        $elapsed = [int]((Get-Date) - $started).TotalSeconds
        if (-not (Test-DeviceOnline)) {
            if ($null -eq $offlineSince) {
                $offlineSince = Get-Date
                Log "WARN device offline at elapsed=${elapsed}s; waiting up to ${OfflineGraceSeconds}s for recovery (recording may continue on car)"
            }
            $offlineFor = [int]((Get-Date) - $offlineSince).TotalSeconds
            if ($offlineFor -ge $OfflineGraceSeconds) {
                Log "ERROR device offline for ${offlineFor}s; cannot guarantee safe stop. DVR may still be recording. Abort without further adb commands."
                exit 6
            }
            continue
        }
        if ($null -ne $offlineSince) {
            Log "INFO device online again after $([int]((Get-Date) - $offlineSince).TotalSeconds)s"
            $offlineSince = $null
        }
        if ($elapsed -ge $nextProgress) {
            $svc = Get-ServiceText
            $on = ($svc -match 'RecordService')
            Log "progress elapsed=${elapsed}s service_running=$on"
            $nextProgress += 60
        }
    }

    Log "duration target reached elapsed=$totalSeconds s; bringing RecordingActivity to front"
    if (-not (Test-DeviceOnline)) { Log 'ERROR device offline at stop time; no tap sent'; exit 6 }
    [void](Invoke-Adb @('-s', $Serial, 'shell', 'am', 'start', '-n', 'com.c11.dvr/com.c11.dvr.rec.RecordingActivity') 8000)
    Start-Sleep -Seconds 2
    $xml = Get-UiXml
    $status = Get-StatusText $xml
    Log "status before stop=[$status]"
    if ($status -notmatch '\u5f55\u5236\u4e2d') { Set-Content -LiteralPath (Join-Path $runDir 'ui_before_stop.xml') -Value $xml -Encoding UTF8; Log 'ERROR not in recording state; refusing to tap. See ui_before_stop.xml'; exit 7 }
    $stopTap = Get-TapCenter $xml '\u505c\u6b62'
    if (-not $stopTap) { Set-Content -LiteralPath (Join-Path $runDir 'ui_before_stop.xml') -Value $xml -Encoding UTF8; Log 'ERROR stop button not found; no tap sent'; exit 7 }
    $r = Invoke-Adb @('-s', $Serial, 'shell', 'input', 'tap', "$($stopTap.X)", "$($stopTap.Y)") 5000
    if ($r.TimedOut -or $r.ExitCode -ne 0) { Log 'ERROR tap stop timed out/failed'; exit 8 }
    Log "TAPPED STOP at ($($stopTap.X),$($stopTap.Y))"

    $stopped = $false
    for ($i = 1; $i -le 30; $i++) {
        Start-Sleep -Milliseconds 1500
        if (-not (Test-DeviceOnline)) { Log 'WARN device went offline while waiting for stop'; break }
        $svc = Get-ServiceText
        if ($svc -notmatch 'RecordService') { $stopped = $true; Log "RecordService gone after ~$([int]($i * 1.5))s poll"; break }
    }
    Start-Sleep -Seconds 2
    if (Test-DeviceOnline) {
        $xml2 = Get-UiXml
        $status2 = Get-StatusText $xml2
        Set-Content -LiteralPath (Join-Path $runDir 'ui_after_stop.xml') -Value $xml2 -Encoding UTF8
        Log "status after stop=[$status2]"
        if ($status2 -match '\u5df2\u505c\u6b62|\u7a7a\u95f2') { $stopped = $true }
        $ring = Invoke-Adb @('-s', $Serial, 'logcat', '-d', '-v', 'time', '-s', 'DvrSvc:V', 'MuxSink:V', 'SafeMp4Writer:V') 15000
        if (-not $ring.TimedOut) { Set-Content -LiteralPath (Join-Path $runDir 'dvr_stop_ring.log') -Value $ring.StdOut -Encoding UTF8 }
        else { Log 'WARN post-stop ring logcat timed out' }
    }
    Start-Sleep -Seconds 1
    if ($cap -and -not $cap.HasExited) { try { Stop-Process -Id $cap.Id -Force -ErrorAction SilentlyContinue } catch { } }
    if (Test-Path -LiteralPath $tagLog) {
        $tl = Get-Content -LiteralPath $tagLog -Encoding UTF8 -ErrorAction SilentlyContinue
        $fin = @($tl | Select-String -Pattern 'finalizeSaf ok').Count
        $done = @($tl | Select-String -Pattern 'segment done:').Count
        $err = @($tl | Select-String -Pattern 'E/MuxSink|E/DvrSvc|E/SafeMp4Writer|W/MuxSink|W/DvrSvc|W/SafeMp4Writer|stopOk=false|aborted=true|finalizeSaf fail|deadline fallback|\u5207\u6bb5\u5931\u8d25' | Where-Object { $_.Line -notmatch 'fallback=0' }).Count
        Log "captured tags: finalizeSaf_ok=$fin segment_done=$done error_lines=$err"
    }
    if ($stopped) { Log 'SOAK_OK stopped_and_idle'; exit 0 } else { Log 'WARN stop not fully confirmed; inspect logs'; exit 9 }
} finally {
    if ($cap -and -not $cap.HasExited) { try { Stop-Process -Id $cap.Id -Force -ErrorAction SilentlyContinue } catch { } }
    if ($wakeHeld) { try { [void][C11Native.Power]::SetThreadExecutionState([uint32]2147483648) } catch { } ; Log 'host wake lock released' }
}
