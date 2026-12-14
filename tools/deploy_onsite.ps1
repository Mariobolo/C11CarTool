# deploy_onsite.ps1 —— 上机一键部署 + 诊断
#
# 用法：
#   cd D:\Stu\Android
#   .\C11Suite\tools\deploy_onsite.ps1
#
# 做 6 件事：
#   1. 连接车机
#   2. 安装最新 APK（含新 dfx 和 token）
#   3. 推送并部署所有二进制到 /dev（tmpfs，可执行）
#   4. 打 DF hook
#   5. 跑完整诊断
#   6. 输出结果

param(
    [string]$Device = "8.134.126.23:25500",
    [string]$Adb = "C:\Users\Mario\AppData\Local\Android\Sdk\platform-tools\adb.exe",
    [string]$Pkg = "D:\Stu\Android\_onsite_pkg",
    [switch]$SkipInstall
)

$ErrorActionPreference = "Continue"
function Say($msg, $color = "Gray") { Write-Host $msg -ForegroundColor $color }

Say "==========================================" "Cyan"
Say " C11 SOME/IP 上机部署与诊断" "Cyan"
Say "==========================================" "Cyan"

# ── 1. 连接 ──
Say "`n[1] 连接设备" "Yellow"
& $Adb disconnect 2>&1 | Out-Null
Start-Sleep -Seconds 2
$c = & $Adb connect $Device 2>&1
Say "    $($c -join ' ')"
Start-Sleep -Seconds 4
$devs = (& $Adb devices 2>&1) -join "`n"
if ($devs -notmatch [regex]::Escape($Device) + "\s+device") {
    Say "    ❌ 连接失败" "Red"; exit 1
}
Say "    ✅ 已连接" "Green"
$upt = (& $Adb -s $Device shell "cat /proc/uptime" 2>&1) -join ""
Say "    uptime: $($upt.Trim())"

# ── 2. 安装 APK ──
if (-not $SkipInstall) {
    Say "`n[2] 安装最新 APK" "Yellow"
    $apk = Join-Path $Pkg "C11Privilege.apk"
    if (-not (Test-Path $apk)) {
        $apk = "D:\Stu\Android\C11Suite\apps\C11Privilege\app\build\outputs\apk\debug\app-debug.apk"
    }
    if (Test-Path $apk) {
        & $Adb -s $Device push $apk /data/local/tmp/p.apk 2>&1 | Out-Null
        $r = (& $Adb -s $Device shell "CLASSPATH=/data/local/tmp/shellinstall.dex app_process /system/bin ShellInstall /data/local/tmp/p.apk com.c11.privilege" 2>&1) -join " "
        Say "    $($r.Substring(0, [Math]::Min(60, $r.Length)))"
        & $Adb -s $Device shell "pm grant com.c11.privilege android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null; pm grant com.c11.privilege android.permission.READ_EXTERNAL_STORAGE 2>/dev/null" 2>&1 | Out-Null
        Say "    ✅ 已安装" "Green"
    } else {
        Say "    ⚠ 找不到 APK，跳过" "Yellow"
    }
} else {
    Say "`n[2] 跳过安装" "DarkGray"
}

# ── 3. 启动底座 ──
Say "`n[3] 启动底座" "Yellow"
& $Adb -s $Device shell "am force-stop com.c11.privilege 2>/dev/null; sleep 1; am start -n com.c11.privilege/com.c11.cartool.MainActivity" 2>&1 | Out-Null
Start-Sleep -Seconds 14
$port = (& $Adb -s $Device shell "netstat -tln 2>/dev/null | grep 8092" 2>&1) -join ""
if ($port.Trim()) { Say "    ✅ 8092 监听中" "Green" }
else { Say "    ❌ 底座未启动，退出" "Red"; exit 1 }

# 看今日 token
$info = (& $Adb -s $Device shell "curl -s -m 15 'http://127.0.0.1:8092/api/info'" 2>&1) -join ""
if ($info -match '"token":"([^"]+)"') {
    Say "    今日 token: $($Matches[1])" "Cyan"
}

# ── 4. 部署二进制 ──
Say "`n[4] 部署二进制到 /dev" "Yellow"
$bins = @("c11handler", "sdsub", "vsmc", "ck4", "uni", "h2", "sl", "leapfinal", "leapappv")
foreach ($b in $bins) {
    $local = Join-Path $Pkg $b
    if (Test-Path $local) {
        & $Adb -s $Device push $local "/sdcard/.c/$b" 2>&1 | Out-Null
        Say "    推送 $b"
    }
}
& $Adb -s $Device push "D:\Stu\Android\C11Suite\tools\probe_someip.sh" /sdcard/.c/probe_someip.sh 2>&1 | Out-Null

# 用 shellcode 复制到 /dev（需要 leapmotor 域才有权限）
$deploy = @'
for f in c11handler sdsub vsmc ck4 uni h2 sl leapfinal leapappv; do
  if [ -f /sdcard/.c/$f ]; then
    cp -f /sdcard/.c/$f /dev/$f 2>/dev/null && chmod 755 /dev/$f 2>/dev/null
  fi
done
ls -l /dev/ | grep -E "c11handler|sdsub|vsmc|ck4|uni|h2|sl|leapfinal|leapappv"
'@

# ── 5. 打 hook + 部署 ──
Say "`n[5] 打 DF hook" "Yellow"
$r = (& $Adb -s $Device shell "curl -s -m 120 'http://127.0.0.1:8092/api/df-run'" 2>&1) -join ""
Say "    $($r.Substring(0, [Math]::Min(70, $r.Length)))"
Start-Sleep -Seconds 3
$hk = (& $Adb -s $Device shell "dd if=/system/lib64/libleaplogcat.so bs=1 skip=49316 count=4 2>/dev/null | od -An -tx1" 2>&1) -join ""
Say "    0xc0a4 = $($hk.Trim())"
if ($hk -match "ed 20 00 14") { Say "    ✅ hook 成功" "Green" }

# 启动 logserver 并执行部署脚本
Say "`n[6] 部署到 /dev（leapmotor 域）" "Yellow"
& $Adb -s $Device shell "curl -s -m 30 'http://127.0.0.1:8092/api/logserver?op=open'" 2>&1 | Out-Null
Start-Sleep -Seconds 8

$b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($deploy))
& $Adb -s $Device shell "echo '$b64' | base64 -d > /sdcard/.c/_dep.sh; echo '. /sdcard/.c/_dep.sh > /sdcard/.c/_dep.log 2>&1' > /sdcard/.c/run" 2>&1 | Out-Null
& $Adb -s $Device shell "curl -s -m 60 'http://127.0.0.1:8092/api/leap-bridge?sync=system_log_service'" 2>&1 | Out-Null
Start-Sleep -Seconds 10
$depLog = (& $Adb -s $Device shell "cat /sdcard/.c/_dep.log 2>&1" 2>&1) -join "`n"
Say $depLog

# ── 6. 诊断 ──
Say "`n[7] 执行完整诊断" "Yellow"
& $Adb -s $Device shell "curl -s -m 30 'http://127.0.0.1:8092/api/logserver?op=open'" 2>&1 | Out-Null
Start-Sleep -Seconds 8
& $Adb -s $Device shell "echo '. /sdcard/.c/probe_someip.sh' > /sdcard/.c/run" 2>&1 | Out-Null
& $Adb -s $Device shell "curl -s -m 60 'http://127.0.0.1:8092/api/leap-bridge?sync=system_log_service'" 2>&1 | Out-Null
Say "    等待 20 秒..."
Start-Sleep -Seconds 20

$out = "D:\Stu\Android\_probe_result.log"
& $Adb -s $Device pull /sdcard/.c/probe.log $out 2>&1 | Out-Null
if (Test-Path $out) {
    Say "`n==========================================" "Cyan"
    Say " 诊断结果" "Cyan"
    Say "==========================================" "Cyan"
    Get-Content $out -Encoding UTF8 | ForEach-Object { Say $_ }
} else {
    Say "    ⚠ 未拿到结果" "Yellow"
    & $Adb -s $Device shell "cat /sdcard/.c/probe.log 2>&1" 2>&1 | ForEach-Object { Say $_ }
}

Say "`n✅ 部署与诊断完成" "Green"
