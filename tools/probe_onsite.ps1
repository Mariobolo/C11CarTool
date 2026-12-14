# probe_onsite.ps1 —— 上机一键诊断（本机侧执行）
#
# 用法（PowerShell）：
#   cd D:\Stu\Android
#   .\C11Suite\tools\probe_onsite.ps1 -Device "8.134.126.23:25500"
#
# 会做的事：
#   1. 连接车机
#   2. 推诊断脚本
#   3. 打 hook + 启动 logserver（进入 leapmotor 域）
#   4. 执行诊断脚本（拿全部信息）
#   5. 拉回结果
#
# 全部只读，不改任何状态（除 DF hook 的页缓存写，可重启恢复）

param(
    [string]$Device = "8.134.126.23:25500",
    [string]$Adb = "C:\Users\Mario\AppData\Local\Android\Sdk\platform-tools\adb.exe"
)

$ErrorActionPreference = "Continue"

Write-Host "===== SOME/IP 上机诊断 =====" -ForegroundColor Cyan

# 1. 连接
Write-Host "[1] 连接 $Device" -ForegroundColor Yellow
& $Adb disconnect 2>&1 | Out-Null
Start-Sleep -Seconds 2
$c = & $Adb connect $Device 2>&1
Write-Host "    $($c -join ' ')"

Start-Sleep -Seconds 3
$dev = (& $Adb devices 2>&1) -join "`n"
if ($dev -notmatch [regex]::Escape($Device) + "\s+device") {
    Write-Host "    ❌ 设备未连接" -ForegroundColor Red
    exit 1
}
Write-Host "    ✅ 已连接" -ForegroundColor Green

# 2. 推脚本
Write-Host "[2] 推送诊断脚本" -ForegroundColor Yellow
& $Adb -s $Device push "D:\Stu\Android\C11Suite\tools\probe_someip.sh" /sdcard/.c/probe_someip.sh 2>&1 | Out-Null
Write-Host "    ✅ 已推送"

# 3. 底座检查
Write-Host "[3] 检查底座" -ForegroundColor Yellow
$port = (& $Adb -s $Device shell "netstat -tln 2>/dev/null | grep 8092" 2>&1) -join ""
if (-not $port.Trim()) {
    Write-Host "    启动底座..."
    & $Adb -s $Device shell "am start -n com.c11.privilege/com.c11.cartool.MainActivity" 2>&1 | Out-Null
    Start-Sleep -Seconds 12
    $port = (& $Adb -s $Device shell "netstat -tln 2>/dev/null | grep 8092" 2>&1) -join ""
}
if ($port.Trim()) { Write-Host "    ✅ 8092 在监听" -ForegroundColor Green }
else { Write-Host "    ❌ 底座未启动" -ForegroundColor Red; exit 1 }

# 4. 打 hook
Write-Host "[4] 打 DF hook" -ForegroundColor Yellow
$r = (& $Adb -s $Device shell "curl -s -m 120 'http://127.0.0.1:8092/api/df-run'" 2>&1) -join ""
Write-Host "    $($r.Substring(0, [Math]::Min(80, $r.Length)))"
Start-Sleep -Seconds 3
$hk = (& $Adb -s $Device shell "dd if=/system/lib64/libleaplogcat.so bs=1 skip=49316 count=4 2>/dev/null | od -An -tx1" 2>&1) -join ""
Write-Host "    hook: $($hk.Trim())"
if ($hk -match "ed 20 00 14") { Write-Host "    ✅ hook 成功" -ForegroundColor Green }
else { Write-Host "    ⚠ hook 可能失败" -ForegroundColor Yellow }

# 5. 启动 logserver（进入 leapmotor 域）
Write-Host "[5] 启动 logserver" -ForegroundColor Yellow
& $Adb -s $Device shell "curl -s -m 30 'http://127.0.0.1:8092/api/logserver?op=open'" 2>&1 | Out-Null
Start-Sleep -Seconds 8
$lp = (& $Adb -s $Device shell "pidof leap_logcat" 2>&1) -join ""
Write-Host "    leap_logcat pid: $($lp.Trim())"

# 6. 执行诊断（通过 shellcode 在 leapmotor 域跑）
Write-Host "[6] 执行诊断脚本（leapmotor 域）" -ForegroundColor Yellow
$run = '. /sdcard/.c/probe_someip.sh'
& $Adb -s $Device shell "echo '$run' > /sdcard/.c/run" 2>&1 | Out-Null
& $Adb -s $Device shell "curl -s -m 60 'http://127.0.0.1:8092/api/leap-bridge?sync=system_log_service'" 2>&1 | Out-Null
Write-Host "    等待 15 秒..."
Start-Sleep -Seconds 15

# 7. 拉结果
Write-Host "[7] 拉取结果" -ForegroundColor Yellow
$out = "D:\Stu\Android\_probe_result.log"
& $Adb -s $Device pull /sdcard/.c/probe.log $out 2>&1 | Out-Null
if (Test-Path $out) {
    Write-Host "    ✅ 结果: $out" -ForegroundColor Green
    Write-Host ""
    Write-Host "===== 诊断结果 =====" -ForegroundColor Cyan
    Get-Content $out -Encoding UTF8 | ForEach-Object { Write-Host $_ }
} else {
    Write-Host "    ❌ 未拿到结果，直接从设备读：" -ForegroundColor Red
    & $Adb -s $Device shell "cat /sdcard/.c/probe.log 2>&1" 2>&1 | ForEach-Object { Write-Host $_ }
}
