#!/system/bin/sh
# probe_someip.sh —— SOME/IP 权限攻坚：一键诊断
#
# 用法（在车机上，通过命令泵或 adb shell 执行）：
#   sh /sdcard/.c/probe_someip.sh
#
# 输出：/sdcard/.c/probe.log
#
# 目的：一次拿到所有关键信息，避免反复上机

OUT=/sdcard/.c/probe.log
rm -f $OUT
exec >> $OUT 2>&1

echo "=========================================="
echo "SOME/IP 权限诊断 $(date)"
echo "uptime: $(cat /proc/uptime 2>/dev/null)"
echo "=========================================="

# ── 1. 当前域 ──
echo ""
echo "【1】执行域"
cat /proc/self/attr/current
echo "uid=$(id -u 2>/dev/null)"

# ── 2. leap_logcat 状态 ──
echo ""
echo "【2】leap_logcat 状态"
echo "  persist.sys.leap.logcat = $(getprop persist.sys.leap.logcat)"
echo "  init.svc.leap_logcat    = $(getprop init.svc.leap_logcat)"
LP=$(pidof leap_logcat)
echo "  pid = ${LP:-none}"
if [ -n "$LP" ]; then
    echo "  ppid = $(grep PPid /proc/$LP/status 2>/dev/null | cut -f2)"
    echo "  ctx  = $(cat /proc/$LP/attr/current 2>/dev/null)"
fi

# ── 3. vsomeip socket 清单 ──
echo ""
echo "【3】vsomeip socket（/proc/net/unix）"
echo "  总数: $(cat /proc/net/unix 2>/dev/null | grep -c vsomeip)"
echo "  名单:"
cat /proc/net/unix 2>/dev/null | grep vsomeip | sed 's|.*/mnt/vsomeip/vsomeip-|    vsomeip-|' | sort -u | head -50

# ── 4. 网络连接 ──
echo ""
echo "【4】SOME/IP 网络连接"
netstat -un 2>/dev/null | grep -E "30490|30509|30515|30516" | head -10

# ── 5. someip_route ──
echo ""
echo "【5】someip_route"
SR=$(pidof someip_route)
echo "  pid = ${SR:-none}"
if [ -n "$SR" ]; then
    echo "  ctx = $(cat /proc/$SR/attr/current 2>/dev/null)"
    echo "  线程数 = $(ls /proc/$SR/task 2>/dev/null | wc -l)"
fi

# ── 6. leapmotor 域全部常驻进程（找可注入宿主）──
echo ""
echo "【6】leapmotor 域常驻进程"
for p in $(ls /proc 2>/dev/null | grep -E "^[0-9]+$"); do
    c=$(cat /proc/$p/attr/current 2>/dev/null)
    case "$c" in
        *leapmotor*)
            n=$(cat /proc/$p/comm 2>/dev/null)
            pp=$(grep PPid /proc/$p/status 2>/dev/null | cut -f2)
            u=$(grep ^Uid /proc/$p/status 2>/dev/null | cut -f2)
            echo "    pid=$p ppid=$pp uid=$u name=$n"
            ;;
    esac
done

# ── 7. 哪个进程真的连着 vsomeip（通过 fd 反查）──
echo ""
echo "【7】有 vsomeip fd 的进程（可能读不到，SELinux 限制）"
for p in $(ls /proc 2>/dev/null | grep -E "^[0-9]+$"); do
    n=$(ls -l /proc/$p/fd 2>/dev/null | grep -c "socket:")
    if [ "$n" -gt 0 ] 2>/dev/null; then
        nm=$(cat /proc/$p/comm 2>/dev/null)
        ctx=$(cat /proc/$p/attr/current 2>/dev/null)
        case "$nm" in
            *leap*|*someip*|*carcontrol*|*autonavi*)
                echo "    $nm (pid=$p) socket_fd=$n ctx=$ctx"
                ;;
        esac
    fi
done

# ── 8. 配置文件 ──
echo ""
echo "【8】someip.json 服务声明"
grep -E '"service"|"instance"|"unreliable"' /vendor/etc/vsomeip/someip.json 2>/dev/null | head -20

# ── 9. hook 状态 ──
echo ""
echo "【9】DF hook 状态"
echo -n "  0xc0a4 = "
dd if=/system/lib64/libleaplogcat.so bs=1 skip=49316 count=4 2>/dev/null | od -An -tx1
echo "  （f4 4f be a9 = 未打，ed 20 00 14 = 已打）"

# ── 10. /dev 里的部署 ──
echo ""
echo "【10】/dev 下的部署"
ls -l /dev/ 2>/dev/null | grep -E "c11|handler|sdsub|ck|h2"

# ── 11. 最近 avc 拒绝 ──
echo ""
echo "【11】最近 SOME/IP 相关 avc 拒绝"
logcat -d 2>/dev/null | grep -iE "avc.*vsomeip|denied.*leapmotor_data" | tail -8

echo ""
echo "=========================================="
echo "诊断结束 $(date)"
echo "=========================================="
