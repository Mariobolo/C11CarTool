param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$OutDir = (Join-Path ([System.IO.Path]::GetTempPath()) 'c11-dvr-selftests'),
    [switch]$IncludeTls
)

$ErrorActionPreference = 'Stop'
if (-not $JdkHome) {
    $jc = Get-Command javac -ErrorAction SilentlyContinue
    if ($jc) { $JdkHome = Split-Path -Parent (Split-Path -Parent $jc.Source) }
}
if (-not $JdkHome) { throw 'Provide -JdkHome <JDK17 home> or set JAVA_HOME.' }
$JdkBin = Join-Path $JdkHome 'bin'
$javac = Join-Path $JdkBin 'javac.exe'
$java = Join-Path $JdkBin 'java.exe'
$keytool = Join-Path $JdkBin 'keytool.exe'
foreach ($exe in @($javac, $java)) { if (-not (Test-Path -LiteralPath $exe)) { throw "Missing $exe" } }

$ToolsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$DvrRoot = Split-Path -Parent $ToolsDir
$RecDir = Join-Path $DvrRoot 'app\src\main\java\com\c11\dvr\rec'
$RemoteDir = Join-Path $DvrRoot 'app\src\main\java\com\c11\dvr\remote'

if (Test-Path -LiteralPath $OutDir) { Remove-Item -LiteralPath $OutDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$sources = @(
    (Join-Path $RecDir 'RecordingRestartPolicy.java'),
    (Join-Path $RecDir 'SentryStandbyGate.java'),
    (Join-Path $RecDir 'SentrySession.java'),
    (Join-Path $RecDir 'StandbyDetector.java'),
    (Join-Path $RecDir 'SentryMotionDetector.java'),
    (Join-Path $RecDir 'SentryMotionGate.java'),
    (Join-Path $RecDir 'FrameFeedHub.java'),
    (Join-Path $RecDir 'MotionDetector.java'),
    (Join-Path $RemoteDir 'AvccFraming.java'),
    (Join-Path $RemoteDir 'RemoteStreamPacket.java'),
    (Join-Path $RemoteDir 'RemoteStreamQueue.java'),
    (Join-Path $RemoteDir 'RemoteViewSession.java'),
    (Join-Path $RemoteDir 'RemoteViewControlCodec.java'),
    (Join-Path $RemoteDir 'RemoteRelayConfig.java'),
    (Join-Path $RemoteDir 'RemoteWebSocketHandshake.java'),
    (Join-Path $RemoteDir 'RemoteWebSocketFrame.java'),
    (Join-Path $RemoteDir 'RemoteWebSocketClient.java'),
    (Join-Path $RemoteDir 'ModelScopeDeviceBridge.java'),
    (Join-Path $RemoteDir 'ModelScopeDeviceSupervisor.java'),
    (Join-Path $RemoteDir 'ModelScopeAvcFeeder.java')
)
$testFiles = @(Get-ChildItem -LiteralPath $ToolsDir -Filter '*SelfTest.java' | Sort-Object Name | Select-Object -ExpandProperty FullName)
if ($testFiles.Count -eq 0) { throw 'No *SelfTest.java found.' }

Write-Output "Compiling $($sources.Count) sources + $($testFiles.Count) test files ..."
& $javac -encoding UTF-8 -d $OutDir @($sources + $testFiles)
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }

$tests = @(
    'RecordingRestartPolicySelfTest',
    'SentryStandbyGateSelfTest',
    'StandbyDetectorSelfTest',
    'SentryMotionDetectorSelfTest',
    'FrameFeedHubSelfTest',
    'SentrySessionSelfTest',
    'AvccFramingSelfTest',
    'RemoteStreamQueueSelfTest',
    'RemoteViewSessionSelfTest',
    'RemoteViewControlCodecSelfTest',
    'RemoteRelaySecuritySelfTest',
    'RemoteWebSocketFrameSelfTest',
    'com.c11.dvr.remote.RemoteWebSocketClientSelfTest',
    'com.c11.dvr.remote.ModelScopeDeviceBridgeSelfTest',
    'com.c11.dvr.remote.ModelScopeDeviceSupervisorSelfTest',
    'com.c11.dvr.remote.ModelScopeAvcFeederSelfTest'
)
$totalPass = 0
$failedClasses = 0
foreach ($t in $tests) {
    $output = & $java '-Dfile.encoding=UTF-8' -cp $OutDir $t 2>&1
    $code = $LASTEXITCODE
    $resultLine = ($output | Select-String -Pattern '^RESULT ' | Select-Object -Last 1).Line
    Write-Output ("{0} :: {1} (exit={2})" -f $t, $resultLine, $code)
    if ($resultLine -match 'pass=(\d+) fail=(\d+)') {
        $totalPass += [int]$Matches[1]
        if ([int]$Matches[2] -ne 0 -or $code -ne 0) {
            $failedClasses++
            $output | ForEach-Object { Write-Output $_ }
        }
    } else {
        $failedClasses++
        $output | ForEach-Object { Write-Output $_ }
    }
}
Write-Output ("TOTAL classes={0} pass={1} failed_classes={2}" -f $tests.Count, $totalPass, $failedClasses)
if ($failedClasses -ne 0) { exit 1 }

if ($IncludeTls) {
    if (-not (Test-Path -LiteralPath $keytool)) { throw "Missing $keytool for -IncludeTls" }
    # keytool writes normal informational messages to stderr; under Windows PowerShell 5.1
    # those become NativeCommandError records when EAP=Stop, so relax it for this block
    # and rely on explicit $LASTEXITCODE checks instead.
    $previousEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $tlsDir = Join-Path $OutDir 'tls-keystore'
    New-Item -ItemType Directory -Force -Path $tlsDir | Out-Null
    $server = Join-Path $tlsDir 'server.p12'
    $trust = Join-Path $tlsDir 'trust.p12'
    $crt = Join-Path $tlsDir 'server.crt'
    Write-Output 'Generating temporary self-signed test certificate (CN=localhost, SAN=dns:localhost) ...'
    & $keytool -genkeypair -alias dvr-tls-test -keyalg RSA -keysize 2048 -validity 3 -dname 'CN=localhost' -ext 'SAN=dns:localhost' -storetype PKCS12 -keystore $server -storepass changeit -keypass changeit -noprompt 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool genkeypair failed' }
    & $keytool -exportcert -rfc -alias dvr-tls-test -keystore $server -storepass changeit -file $crt 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool exportcert failed' }
    & $keytool -importcert -noprompt -alias dvr-tls-test -file $crt -storetype PKCS12 -keystore $trust -storepass changeit 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool importcert failed' }
    $tlsOut = & $java '-Dfile.encoding=UTF-8' "-Djavax.net.ssl.trustStore=$trust" '-Djavax.net.ssl.trustStorePassword=changeit' '-Djavax.net.ssl.trustStoreType=PKCS12' -cp $OutDir 'com.c11.dvr.remote.RemoteWebSocketTlsLoopbackSelfTest' $server changeit 2>&1
    $tlsCode = $LASTEXITCODE
    $tlsOut | ForEach-Object { Write-Output $_ }
    Write-Output ("TLS_LOOPBACK exit={0}" -f $tlsCode)
    $ErrorActionPreference = $previousEap
    if ($tlsCode -ne 0) { exit $tlsCode }
}
