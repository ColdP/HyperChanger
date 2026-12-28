#!/system/bin/sh
# HyperChanger 桌面时钟图标秒针：root 部署 / 诊断 / 开机重放脚本。
# 由 App 释放到 filesDir/clock/clock_root.sh，经 su（必要时 nsenter -t 1 -m
# 进入 PID1 主挂载命名空间）运行。
#
# 用法：
#   clock_root.sh enable  <src_dynamicicons> <sha256>
#   clock_root.sh disable
#   clock_root.sh diag    <src_dynamicicons> <sha256>
#   clock_root.sh boot
#
# 不修改只读系统分区：把内置 dynamicicons（一个 ZIP）单文件 bind mount 到系统候选路径；
# disable 卸载并移除开机脚本，恢复原厂资源。enable 成功后安装
# /data/adb/post-fs-data.d 与 /data/adb/service.d 的幂等开机重放脚本。

ACT="$1"
SRC="$2"
SHA="$3"

BOOTDIR=/data/local/tmp/hyperchanger_clock
RES_DST="$BOOTDIR/dynamicicons"
CANDS="$BOOTDIR/candidates.txt"
BOOT_SCRIPT="$BOOTDIR/clock_root.sh"
POST_D=/data/adb/post-fs-data.d/hyperchanger-clock-second.sh
SVC_D=/data/adb/service.d/hyperchanger-clock-second.sh

# 固定兜底目标：不同机型 /product 与 /system/product 可能是同一目录的两种挂载或符号链接。
DEFAULT_TARGETS="/product/media/theme/default/dynamicicons /system/product/media/theme/default/dynamicicons /system/media/theme/default/dynamicicons"

log() { echo "[hyperchanger-clock] $*"; }

is_mounted() {
    t="$1"
    [ -n "$t" ] || return 1
    if [ -r /proc/self/mountinfo ] && grep -q " $t " /proc/self/mountinfo 2>/dev/null; then
        return 0
    fi
    if command -v mount >/dev/null 2>&1 && mount 2>/dev/null | grep -F " on $t " | grep -q bind; then
        return 0
    fi
    return 1
}

do_bind() {
    t="$1"
    src="$2"
    if mount --bind "$src" "$t" 2>/dev/null; then
        return 0
    fi
    bb=$(command -v busybox 2>/dev/null)
    if [ -n "$bb" ] && "$bb" mount --bind "$src" "$t" 2>/dev/null; then
        return 0
    fi
    return 1
}

# 枚举所有可能的 dynamicicons（默认主题、当前主题、主题管理数据目录等），解析符号链接并去重。
collect_candidates() {
    mkdir -p "$BOOTDIR" 2>/dev/null
    : > "$CANDS"
    for base in \
        /product/media/theme \
        /system/product/media/theme \
        /system/media/theme \
        /data/system/theme \
        /data/system/users/0/theme \
        /data/theme \
        /data/resource-cache \
        /data/user/0/com.android.thememanager \
        /data/user_de/0/com.android.thememanager \
        /data/data/com.android.thememanager ; do
        [ -e "$base" ] || continue
        find "$base" -maxdepth 6 -name dynamicicons 2>/dev/null
    done | while read -r p; do
        [ -e "$p" ] || continue
        readlink -f "$p" 2>/dev/null || echo "$p"
    done | sort -u > "$CANDS"

    # 固定兜底路径即使 find 未覆盖也加入。
    for t in $DEFAULT_TARGETS; do
        [ -e "$t" ] || continue
        real=$(readlink -f "$t" 2>/dev/null)
        if [ -n "$real" ] && [ -e "$real" ]; then
            t="$real"
        fi
        grep -qxF "$t" "$CANDS" 2>/dev/null || echo "$t" >> "$CANDS"
    done
}

# 开机重放：优先读 enable 时保存的候选清单（避免开机全盘 find），幂等 bind；
# 若桌面已在运行且本次确实新挂载，则强停桌面使其重读（post-fs-data 阶段桌面通常未启动）。
boot_apply() {
    if [ ! -f "$RES_DST" ]; then
        log "boot: 资源副本缺失 $RES_DST"
        return 1
    fi
    if [ ! -s "$CANDS" ]; then
        collect_candidates
    fi
    bound=0
    while read -r T; do
        [ -n "$T" ] || continue
        [ -f "$T" ] || continue
        if is_mounted "$T"; then
            continue
        fi
        if do_bind "$T" "$RES_DST"; then
            bound=$((bound + 1))
            chcon u:object_r:system_file:s0 "$T" 2>/dev/null
            log "boot BIND_OK $T"
        else
            log "boot BIND_FAIL $T"
        fi
    done < "$CANDS"

    if [ "$bound" -gt 0 ] && pidof com.miui.home >/dev/null 2>&1; then
        am force-stop com.miui.home 2>/dev/null
        log "boot: 桌面已运行，已强停以重读资源"
    fi
    return 0
}

install_boot_scripts() {
    mkdir -p "$BOOTDIR" /data/adb/post-fs-data.d /data/adb/service.d 2>/dev/null
    cp "$0" "$BOOT_SCRIPT" 2>/dev/null && chmod 755 "$BOOT_SCRIPT" 2>/dev/null

    for d in "$POST_D" "$SVC_D"; do
        cat > "$d" <<'EOF'
#!/system/bin/sh
# HyperChanger 桌面时钟秒针开机重放（由 HyperChanger App 生成，请勿手改）。
D=/data/local/tmp/hyperchanger_clock
[ -f "$D/clock_root.sh" ] && sh "$D/clock_root.sh" boot >/dev/null 2>&1
EOF
        chmod 755 "$d" 2>/dev/null
    done
    log "boot scripts installed"
}

remove_boot_scripts() {
    rm -f "$POST_D" "$SVC_D" 2>/dev/null
    log "boot scripts removed"
}

disable_all() {
    remove_boot_scripts

    if [ -s "$CANDS" ]; then
        while read -r T; do
            [ -n "$T" ] || continue
            if is_mounted "$T"; then
                umount "$T" 2>/dev/null || umount -l "$T" 2>/dev/null
                log "UMOUNT_OK $T"
            fi
        done < "$CANDS"
    fi
    for t in $DEFAULT_TARGETS; do
        if is_mounted "$t"; then
            umount "$t" 2>/dev/null || umount -l "$t" 2>/dev/null
            log "UMOUNT_OK $t"
        fi
    done
    echo "RESULT_DISABLED"
}

enable_all() {
    if [ ! -f "$SRC" ]; then
        echo "FAIL:no_src $SRC"
        echo "RESULT_FAILED"
        return 1
    fi

    mkdir -p "$BOOTDIR" 2>/dev/null
    cp "$SRC" "$RES_DST" 2>/dev/null && chmod 644 "$RES_DST" 2>/dev/null \
        && chcon u:object_r:system_file:s0 "$RES_DST" 2>/dev/null
    echo "dst_sha=$(sha256sum "$RES_DST" 2>/dev/null | cut -d' ' -f1) expect=${SHA:0:16}"

    collect_candidates
    echo "---- candidates ($(wc -l < "$CANDS" 2>/dev/null)) ----"
    cat "$CANDS" 2>/dev/null

    BIND_OK=0
    BIND_FAIL=0
    while read -r T; do
        [ -n "$T" ] || continue
        if [ -d "$T" ]; then
            echo "BIND_SKIP_DIR $T"
            continue
        fi
        if is_mounted "$T"; then
            umount "$T" 2>/dev/null || umount -l "$T" 2>/dev/null
        fi
        if do_bind "$T" "$RES_DST"; then
            echo "BIND_OK $T"
            BIND_OK=$((BIND_OK + 1))
            chcon u:object_r:system_file:s0 "$T" 2>/dev/null
        else
            echo "BIND_FAIL $T"
            BIND_FAIL=$((BIND_FAIL + 1))
        fi
    done < "$CANDS"
    echo "bind_summary ok=$BIND_OK fail=$BIND_FAIL"

    if [ "$BIND_OK" -gt 0 ]; then
        install_boot_scripts

        echo "---- restart launcher/theme ----"
        for P in com.miui.home com.android.thememanager com.miui.theme com.android.theme; do
            am force-stop "$P" 2>/dev/null && echo "stopped $P" || echo "stop_fail $P"
        done
        logcat -c 2>/dev/null
        am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1
        sleep 6

        echo "---- mountinfo ----"
        grep dynamicicons /proc/self/mountinfo 2>/dev/null
        echo "---- launcher fds after restart ----"
        for P in com.miui.home com.android.thememanager; do
            PID=$(pidof "$P" 2>/dev/null)
            if [ -n "$PID" ]; then
                echo "$P pid=$PID"
                ls -l /proc/$PID/fd 2>/dev/null | grep -i dynamicicons || echo "  (未打开 dynamicicons)"
            fi
        done
        echo "RESULT_ENABLED"
    else
        echo "RESULT_FAILED"
    fi
}

diag() {
    echo "=== HC_CLOCK_DIAG_BEGIN ==="
    echo "act=diag time=$(date 2>/dev/null)"
    echo "id=$(id 2>&1)"
    echo "mntns=$(readlink /proc/self/ns/mnt 2>&1) pid1mntns=$(readlink /proc/1/ns/mnt 2>&1)"
    echo "selinux=$(getenforce 2>/dev/null)"
    echo "build=$(getprop ro.build.version.incremental 2>/dev/null) sdk=$(getprop ro.build.version.sdk 2>/dev/null) model=$(getprop ro.product.model 2>/dev/null)"
    echo "home=$(pm path com.miui.home 2>/dev/null | head -1)"
    echo "deskclock=$(pm path com.android.deskclock 2>/dev/null | head -1)"
    echo "thememanager=$(pm path com.android.thememanager 2>/dev/null | head -1)"

    collect_candidates
    echo "---- candidates ($(wc -l < "$CANDS" 2>/dev/null)) ----"
    while read -r T; do
        [ -n "$T" ] || continue
        if [ -f "$T" ]; then ty=file; elif [ -d "$T" ]; then ty=dir; else ty=other; fi
        sz=$(stat -c%s "$T" 2>/dev/null || echo "?")
        sh=$(sha256sum "$T" 2>/dev/null | cut -d' ' -f1)
        mnt=no
        grep -q " $T " /proc/self/mountinfo 2>/dev/null && mnt=yes
        echo "[$ty] $T size=$sz mount=$mnt sha=${sh:0:16}"
    done < "$CANDS"

    echo "---- theme settings ----"
    echo "secure=$(settings get secure theme 2>/dev/null) system=$(settings get system theme 2>/dev/null) global=$(settings get global theme 2>/dev/null)"
    ls -l /data/system/theme 2>/dev/null | head -15
    ls -l /data/system/users/0/theme 2>/dev/null | head -15

    echo "---- launcher fds (dynamicicons) ----"
    for P in com.miui.home com.android.thememanager com.android.deskclock; do
        PID=$(pidof "$P" 2>/dev/null)
        if [ -z "$PID" ]; then
            echo "$P: not running"
            continue
        fi
        echo "$P pid=$PID"
        ls -l /proc/$PID/fd 2>/dev/null | grep -i dynamicicons || echo "  (未打开 dynamicicons)"
    done

    echo "---- avc denied (mount/theme) ----"
    logcat -d -b all -t 600 2>/dev/null | grep -iE 'avc:.*denied' \
        | grep -iE 'mount|dynamicicon|theme|miui.home|thememanager' | tail -15

    echo "---- boot scripts ----"
    ls -l "$POST_D" "$SVC_D" 2>/dev/null || echo "no boot scripts"

    echo "RESULT_DIAG"
    echo "=== HC_CLOCK_DIAG_END ==="
}

case "$ACT" in
    enable) enable_all ;;
    disable) disable_all ;;
    boot) boot_apply ;;
    diag) diag ;;
    *) echo "unknown action: $ACT"; exit 2 ;;
esac
exit 0
