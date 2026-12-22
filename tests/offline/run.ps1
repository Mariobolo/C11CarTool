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

$tests = @('BootAdbManagerTest','ActiveLinkManagerTest','HighRateTest','NormalizerTest','RawPassthroughTest','LinkFanoutV2Test','ActiveLinkClientResumeTest','ClientMockTest','LinkStressTest','VehicleStateCoalesceTest','AuditRegressionTest','PumpBudgetTest','ChannelFallbackTest','CarControlQueueTest','C11dClientTest')
$failed = 0
foreach ($t in $tests) {
    $log = Join-Path $here "build\$t.log"
    & $java '-Dfile.encoding=UTF-8' -cp $out $t *> $log
    $code = $LASTEXITCODE
    $tail = (Get-Content -LiteralPath $log -Encoding UTF8 | Select-Object -Last 2) -join ' | '
    Write-Output ("{0} exit={1} {2}" -f $t, $code, $tail)
    if ($code -ne 0) { $failed++ }
}
if ($failed -ne 0) { throw "$failed test group(s) failed" }
Write-Output "ALL OFFLINE JVM TEST GROUPS PASSED ($($tests.Count) groups)"
