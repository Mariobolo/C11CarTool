$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = (Resolve-Path (Join-Path $here '..\..')).Path
$out = Join-Path $here 'build\classes'
if (Test-Path -LiteralPath $out) { Remove-Item -LiteralPath $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out | Out-Null

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\javac.exe' } else { 'javac' }

$src = @(
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\link\ActiveLinkManager.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\link\MiniJson.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\link\VehicleSignalNormalizer.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\vehicle\VehicleState.java'),
    (Join-Path $root 'shared\C11Privilege\ActiveLinkClient.java'),
    (Join-Path $root 'shared\C11Privilege\BaseClient.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\BootAdbManager.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\PumpBudget.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\ChannelFallback.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\C11dClient.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\car\CarCommands.java'),
    (Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool\car\CarControlManager.java')
)
$sources = @()
$sources += $src
$sources += Get-ChildItem -LiteralPath (Join-Path $here 'stubs') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName }
$sources += Get-ChildItem -LiteralPath (Join-Path $here 'tests') -Filter '*.java' | Where-Object { $_.Name -ne 'FanoutBench.java' } | ForEach-Object { $_.FullName }

& $javac -nowarn -encoding UTF-8 -d $out @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

$tests = @('BootAdbManagerTest','ActiveLinkManagerTest','HighRateTest','NormalizerTest','RawPassthroughTest','LinkFanoutV2Test','ActiveLinkClientResumeTest','ClientMockTest','LinkStressTest','VehicleStateCoalesceTest','AuditRegressionTest','PumpBudgetTest','ChannelFallbackTest','CarControlQueueTest','C11dClientTest','BaseClientTokenBoundaryTest','BaseClientApiSurfaceTest')
$failed = 0
foreach ($t in $tests) {
    $log = Join-Path $here "build\$t.log"
    & $java '-Dfile.encoding=UTF-8' -cp $out $t *> $log
    $code = $LASTEXITCODE
    $tail = (Get-Content -LiteralPath $log -Encoding UTF8 | Select-Object -Last 2) -join ' | '
    Write-Output ("{0} exit={1} {2}" -f $t, $code, $tail)
    if ($code -ne 0) { $failed++ }
}
if ($failed -ne 0) { throw "$failed baseline test group(s) failed" }

# Native2 self-tests stay in their own pure-JVM closure so the legacy stubs cannot shadow production classes.
# Expected closure: nativepublish (excluding the Android composition root), the fake-transport someip types it
# references, MiniJson and the self tests themselves. The real C11dChannelTransport is not compiled or called.
$native2Dir = Join-Path $here 'build\native2'
$native2Out = Join-Path $native2Dir 'classes'
$native2Reports = Join-Path $native2Dir 'reports'
foreach ($dir in @($native2Out, $native2Reports)) {
    if (Test-Path -LiteralPath $dir) { Remove-Item -LiteralPath $dir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}

$cartool = Join-Path $root 'apps\C11Privilege\app\src\main\java\com\c11\cartool'
$testRoot = Join-Path $root 'apps\C11Privilege\app\src\test\java\com\c11\cartool'
$native2Sources = @()
$native2Sources += Get-ChildItem -LiteralPath (Join-Path $cartool 'nativepublish') -Recurse -Filter '*.java' |
    Where-Object { $_.Name -ne 'Native2Module.java' } | ForEach-Object { $_.FullName }
foreach ($name in @('EnhancedHelperGuard','C11dHelperStarter','Native2JobManager','Native2Params','Native2Api','Native2Json','PrivilegedCommandTransport','GetpropRouteState','SomeIpRoute','PubinitGuard','PubinitResultParser','LogFileReader')) {
    $native2Sources += Join-Path $cartool "someip\$name.java"
}
$native2Sources += Join-Path $cartool 'link\MiniJson.java'

$native2Tests = [ordered]@{
    'NativePublishCoreSelfTest' = @('com.c11.cartool.nativepublish.NativePublishCoreSelfTest', 'nativepublish\NativePublishCoreSelfTest.java')
    'LegacyNativeResultMapperSelfTest' = @('com.c11.cartool.nativepublish.compat.LegacyNativeResultMapperSelfTest', 'nativepublish\compat\LegacyNativeResultMapperSelfTest.java')
    'Native2PolicyGateSelfTest' = @('com.c11.cartool.nativepublish.compat.Native2PolicyGateSelfTest', 'nativepublish\compat\Native2PolicyGateSelfTest.java')
    'EvidenceAuditSelfTest' = @('com.c11.cartool.nativepublish.evidence.EvidenceAuditSelfTest', 'nativepublish\evidence\EvidenceAuditSelfTest.java')
    'RuntimeGovernanceSelfTest' = @('com.c11.cartool.nativepublish.runtime.RuntimeGovernanceSelfTest', 'nativepublish\runtime\RuntimeGovernanceSelfTest.java')
    'C11dHelperBackendSelfTest' = @('com.c11.cartool.nativepublish.execution.c11d.C11dHelperBackendSelfTest', 'nativepublish\execution\c11d\C11dHelperBackendSelfTest.java')
    'JobEngineSelfTest' = @('com.c11.cartool.nativepublish.jobs.JobEngineSelfTest', 'nativepublish\jobs\JobEngineSelfTest.java')
    'ProfilePolicySelfTest' = @('com.c11.cartool.nativepublish.profile.ProfilePolicySelfTest', 'nativepublish\profile\ProfilePolicySelfTest.java')
    'ProviderSelectionSelfTest' = @('com.c11.cartool.nativepublish.selection.ProviderSelectionSelfTest', 'nativepublish\selection\ProviderSelectionSelfTest.java')
    'Native2SelfTest' = @('com.c11.cartool.someip.Native2SelfTest', 'someip\Native2SelfTest.java')
    'Native2HardeningSelfTest' = @('com.c11.cartool.someip.Native2HardeningSelfTest', 'someip\Native2HardeningSelfTest.java')
    'EnhancedHelperGuardSelfTest' = @('EnhancedHelperGuardSelfTest', 'someip\EnhancedHelperGuardSelfTest.java')
    'PubinitGuardSelfTest' = @('PubinitGuardSelfTest', 'someip\PubinitGuardSelfTest.java')
}
foreach ($entry in $native2Tests.Values) { $native2Sources += Join-Path $testRoot $entry[1] }
$native2Sources += Join-Path $testRoot 'someip\Native2PolicyTestSupport.java'

& $javac -nowarn -encoding UTF-8 -d $native2Out @native2Sources
if ($LASTEXITCODE -ne 0) { throw "native2 javac failed ($LASTEXITCODE)" }

$native2Cp = "$native2Out$([System.IO.Path]::PathSeparator)$(Join-Path $root 'apps\C11Privilege\app\src\main\resources')"
$native2Failures = 0
$native2Checks = 0
foreach ($name in $native2Tests.Keys) {
    $report = Join-Path $native2Reports "$name-result.txt"
    $log = Join-Path $native2Dir "$name.log"
    & $java '-Dfile.encoding=UTF-8' '-Djava.awt.headless=true' -cp $native2Cp $native2Tests[$name][0] $report *> $log
    $code = $LASTEXITCODE
    $passed = 0
    $failedChecks = -1
    $summary = '<missing report>'
    if (Test-Path -LiteralPath $report) {
        $lines = [System.IO.File]::ReadAllLines($report)
        $summaryLine = @($lines | Where-Object { $_ -match 'passed=\d+ failed=\d+' } | Select-Object -Last 1)
        if ($summaryLine -and ($summaryLine[0] -match 'passed=(\d+) failed=(\d+)')) {
            $passed = [int]$Matches[1]
            $failedChecks = [int]$Matches[2]
            $summary = $summaryLine[0]
        }
    }
    if ($passed -le 0 -or $failedChecks -ne 0) { $summary = "<invalid report summary> $summary" }
    Write-Output ("{0} exit={1} passed={2} failed={3} report={4} | {5}" -f $name, $code, $passed, $failedChecks, $report, $summary)
    $native2Checks += $passed
    if ($code -ne 0 -or $failedChecks -ne 0 -or $passed -le 0) { $native2Failures++ }
}
if ($native2Failures -ne 0) { throw "$native2Failures native2 test group(s) failed" }

# DVR component self-tests use the same no-Android-JDK approach in a separate output directory.
$dvrDir = Join-Path $here 'build\dvr'
$dvrOut = Join-Path $dvrDir 'classes'
if (Test-Path -LiteralPath $dvrOut) { Remove-Item -LiteralPath $dvrOut -Recurse -Force }
New-Item -ItemType Directory -Force -Path $dvrOut | Out-Null
$dvrRec = Join-Path $root 'apps\C11Dvr\app\src\main\java\com\c11\dvr\rec'
$dvrTools = Join-Path $root 'apps\C11Dvr\tools'
$dvrTests = @('SentrySessionSelfTest','StandbyDetectorSelfTest')
$dvrSources = @(
    (Join-Path $dvrRec 'SentrySession.java'),
    (Join-Path $dvrRec 'StandbyDetector.java'),
    (Join-Path $dvrRec 'MotionDetector.java')
)
foreach ($name in $dvrTests) { $dvrSources += Join-Path $dvrTools "$name.java" }
& $javac -nowarn -encoding UTF-8 -d $dvrOut @dvrSources
if ($LASTEXITCODE -ne 0) { throw "dvr javac failed ($LASTEXITCODE)" }

$dvrFailures = 0
$dvrChecks = 0
foreach ($name in $dvrTests) {
    $log = Join-Path $dvrDir "$name.log"
    & $java '-Dfile.encoding=UTF-8' -cp $dvrOut $name *> $log
    $code = $LASTEXITCODE
    $passed = 0
    $failedChecks = -1
    $summary = '<missing summary>'
    if (Test-Path -LiteralPath $log) {
        $lines = [System.IO.File]::ReadAllLines($log)
        $summaryLine = @($lines | Where-Object { $_ -match '^RESULT pass=\d+ fail=\d+$' } | Select-Object -Last 1)
        if ($summaryLine -and ($summaryLine[0] -match '^RESULT pass=(\d+) fail=(\d+)$')) {
            $passed = [int]$Matches[1]
            $failedChecks = [int]$Matches[2]
            $summary = $summaryLine[0]
        }
    }
    if ($passed -le 0 -or $failedChecks -ne 0) { $summary = "<invalid summary> $summary" }
    Write-Output ("{0} exit={1} passed={2} failed={3} log={4} | {5}" -f $name, $code, $passed, $failedChecks, $log, $summary)
    $dvrChecks += $passed
    if ($code -ne 0 -or $failedChecks -ne 0 -or $passed -le 0) { $dvrFailures++ }
}
if ($dvrFailures -ne 0) { throw "$dvrFailures dvr test group(s) failed" }

# C11CarTool pure-JVM theme expression hardening self-test (no Android/org.json/device).
$carToolDir = Join-Path $here 'build\cartool'
$carToolOut = Join-Path $carToolDir 'classes'
if (Test-Path -LiteralPath $carToolOut) { Remove-Item -LiteralPath $carToolOut -Recurse -Force }
New-Item -ItemType Directory -Force -Path $carToolOut | Out-Null
$carToolDeps = @(
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\Expr.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\ThemeIdPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\ThemeAssetPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\OemAssets.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\ThemeImportCore.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\TextFitPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\SteeringHorizonPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\WaterMotion.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\MotionFxPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\ChargingPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\FaultPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\WaterLayout.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\DashboardBootPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\FlickerPolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\dashboard\ThemeModel.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\api\ApiWritePolicy.java'),
    (Join-Path $root 'apps\C11CarTool\app\src\main\java\com\c11\cartool\api\AcPowerPolicy.java')
)
$carToolTests = [ordered]@{
    'ExprHardeningSelfTest' = 'com.c11.cartool.dashboard.ExprHardeningSelfTest'
    'ThemeHardeningSelfTest' = 'com.c11.cartool.dashboard.ThemeHardeningSelfTest'
    'TextFitPolicySelfTest' = 'com.c11.cartool.dashboard.TextFitPolicySelfTest'
    'SteeringHorizonPolicySelfTest' = 'com.c11.cartool.dashboard.SteeringHorizonPolicySelfTest'
    'WaterMotionSelfTest' = 'com.c11.cartool.dashboard.WaterMotionSelfTest'
    'WaterLayoutSelfTest' = 'com.c11.cartool.dashboard.WaterLayoutSelfTest'
    'FlickerPolicySelfTest' = 'com.c11.cartool.dashboard.FlickerPolicySelfTest'
    'DashboardBootPolicySelfTest' = 'com.c11.cartool.dashboard.DashboardBootPolicySelfTest'
    'AcPowerPolicySelfTest' = 'com.c11.cartool.api.AcPowerPolicySelfTest'
    'ApiWritePolicySelfTest' = 'com.c11.cartool.api.ApiWritePolicySelfTest'
    'OemAssetsSelfTest' = 'com.c11.cartool.dashboard.OemAssetsSelfTest'
    'MotionFxPolicySelfTest' = 'com.c11.cartool.dashboard.MotionFxPolicySelfTest'
    'WaterSurfaceSelfTest' = 'com.c11.cartool.dashboard.WaterSurfaceSelfTest'
    'ChargingPolicySelfTest' = 'com.c11.cartool.dashboard.ChargingPolicySelfTest'
}
$carToolTools = Join-Path $root 'apps\C11CarTool\tools'
$carToolSources = @($carToolDeps)
$carToolJson = @(Get-ChildItem -LiteralPath (Join-Path $here 'build\cartool') -Filter 'json-*.jar' -ErrorAction SilentlyContinue) + @(Get-ChildItem -LiteralPath 'C:\Users\Mario\.gradle\caches\jars-9' -Filter 'json-*.jar' -Recurse -ErrorAction SilentlyContinue)
if ($carToolJson.Count -eq 0) { throw 'offline org.json JAR missing for policy gates' }
$carToolJson = $carToolJson[0].FullName
foreach ($name in $carToolTests.Keys) { $carToolSources += Join-Path $carToolTools "$name.java" }
& $javac -nowarn -encoding UTF-8 -cp $carToolJson -d $carToolOut @carToolSources
if ($LASTEXITCODE -ne 0) { throw "cartool javac failed ($LASTEXITCODE)" }

$carToolFailures = 0
$carToolChecks = 0
foreach ($name in $carToolTests.Keys) {
    $log = Join-Path $carToolDir "$name.log"
    & $java '-Dfile.encoding=UTF-8' -cp "$carToolOut$([System.IO.Path]::PathSeparator)$carToolJson" $carToolTests[$name] *> $log
    $code = $LASTEXITCODE
    $passed = 0
    $failedChecks = -1
    $summary = '<missing summary>'
    if (Test-Path -LiteralPath $log) {
        $lines = [System.IO.File]::ReadAllLines($log)
        $summaryLine = @($lines | Where-Object { $_ -match '^RESULT pass=\d+ fail=\d+$' } | Select-Object -Last 1)
        if ($summaryLine -and ($summaryLine[0] -match '^RESULT pass=(\d+) fail=(\d+)$')) {
            $passed = [int]$Matches[1]
            $failedChecks = [int]$Matches[2]
            $summary = $summaryLine[0]
        }
    }
    if ($passed -le 0 -or $failedChecks -ne 0) { $summary = "<invalid summary> $summary" }
    Write-Output ("{0} exit={1} passed={2} failed={3} log={4} | {5}" -f $name, $code, $passed, $failedChecks, $log, $summary)
    $carToolChecks += $passed
    if ($code -ne 0 -or $failedChecks -ne 0 -or $passed -le 0) { $carToolFailures++ }
}
if ($carToolFailures -ne 0) { throw "$carToolFailures cartool test group(s) failed" }
Write-Output "ALL OFFLINE JVM TEST GROUPS PASSED ($($tests.Count) baseline + $($native2Tests.Count) native2 + $($dvrTests.Count) dvr + $($carToolTests.Count) cartool = $($tests.Count + $native2Tests.Count + $dvrTests.Count + $carToolTests.Count) groups; native2 checks=$native2Checks; dvr checks=$dvrChecks; cartool checks=$carToolChecks)"
