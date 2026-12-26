#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Exclusive-radio state machine for HyperChanger AirDrop Companion.
# Subcommands: idle | enter | restore | status
set -u

RUNTIME_DIR=/data/local/tmp/xos/hc-airdrop
NATIVE_DIR=/data/local/tmp/xos/native
STATUS_FILE=$NATIVE_DIR/status
SAVED_ENV=$NATIVE_DIR/saved.env
RADIO_LOCK=$NATIVE_DIR/radio.lock
OWLY_PID=$NATIVE_DIR/owly.pid
STOCK_AMSS=/vendor/firmware_mnt/image/peach/amss20.bin
STOCK_KO=/vendor_dlkm/lib/modules/qca_cld3_peach_v2.ko
S26U_FW=$RUNTIME_DIR/firmware/s26u-amss20.bin
S26U_FW_SHA=71fc5c2eb2df048b6c4b494564cfbef730db879a3d8b4426c31ad23b5d448860
PASSTHRU_KO=$RUNTIME_DIR/qca_cld3_peach_v2.ko
WONDER_KO=$RUNTIME_DIR/wonder.ko
BRIDGE_KO=$RUNTIME_DIR/hc_wonder_bridge.ko
MHI_KO=$RUNTIME_DIR/hc_mhi_fw.ko
WONDER_INIT=$RUNTIME_DIR/wonder-init
OWLY_BIN=$RUNTIME_DIR/owly-xosd
DEFAULT_FREQ=5745
DEFAULT_BW=80
DEFAULT_CC=US

BB=""
for cand in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    if [ -x "$cand" ]; then BB="$cand"; break; fi
done

log() {
    echo "$(date '+%m-%d %H:%M:%S') [radio] $*"
}

sha_of() {
    sha256sum "$1" 2>/dev/null | awk '{print $1}'
}

set_status() {
    mkdir -p "$NATIVE_DIR"
    echo "$1" > "$STATUS_FILE"
}

load_module_if_missing() {
    name=$1
    path=$2
    shift 2
    [ -e "/sys/module/$name" ] && return 0
    [ -f "$path" ] || { log "missing module: $path"; return 1; }
    insmod "$path" "$@"
}

unload_module_if_loaded() {
    name=$1
    [ ! -e "/sys/module/$name" ] && return 0
    rmmod "$name"
}

is_fw_mounted() {
    grep -q " $STOCK_AMSS " /proc/1/mountinfo 2>/dev/null
}

wait_for_interface() {
    ifname=$1
    timeout_ds=$2
    i=0
    while [ "$i" -lt "$timeout_ds" ]; do
        if ip link show "$ifname" >/dev/null 2>&1; then
            return 0
        fi
        i=$((i + 1))
        sleep 0.1
    done
    return 1
}

wait_for_ipv6_ll() {
    ifname=$1
    timeout_ds=$2
    i=0
    while [ "$i" -lt "$timeout_ds" ]; do
        if ip -6 addr show dev "$ifname" scope link 2>/dev/null | grep -q 'inet6 fe80::'; then
            return 0
        fi
        i=$((i + 1))
        sleep 0.1
    done
    return 1
}

do_idle() {
    load_module_if_missing hc_mhi_fw "$MHI_KO" || log "hc_mhi_fw not loaded"
    load_module_if_missing hc_wonder_bridge "$BRIDGE_KO" || return 1
    if [ -f /proc/sys/net/wonder/wonder_enable ]; then
        echo 1 > /proc/sys/net/wonder/wonder_enable 2>/dev/null || true
    fi
    set_status "IDLE"
    log "idle ready (wonder_enable=$(cat /proc/sys/net/wonder/wonder_enable 2>/dev/null || echo missing))"
}

stop_owly() {
    if [ -f "$OWLY_PID" ]; then
        pid=$(cat "$OWLY_PID" 2>/dev/null || true)
        if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
            kill -TERM "$pid" 2>/dev/null || true
            i=0
            while [ "$i" -lt 30 ] && kill -0 "$pid" 2>/dev/null; do
                i=$((i + 1))
                sleep 0.1
            done
            kill -0 "$pid" 2>/dev/null && kill -KILL "$pid" 2>/dev/null || true
        fi
        rm -f "$OWLY_PID"
    fi
}

do_restore() {
    log "restoring stock WLAN state"
    stop_owly
    ip link set xos0 down 2>/dev/null || true
    ip link set wonder0 down 2>/dev/null || true
    unload_module_if_loaded wonder || log "warn: wonder still loaded"

    if [ -e /sys/module/qca_cld3_peach_v2/parameters/pt_activate ]; then
        echo 0 > /sys/module/qca_cld3_peach_v2/parameters/pt_activate 2>/dev/null || true
    fi

    unload_module_if_loaded qca_cld3_peach_v2 || log "warn: qca_cld3_peach_v2 unload failed"
    if is_fw_mounted; then
        if [ -n "$BB" ]; then
            "$BB" nsenter -t 1 -m umount "$STOCK_AMSS" 2>/dev/null || umount -l "$STOCK_AMSS" 2>/dev/null || true
        else
            umount "$STOCK_AMSS" 2>/dev/null || umount -l "$STOCK_AMSS" 2>/dev/null || true
        fi
    fi

    if [ ! -e /sys/module/qca_cld3_peach_v2 ]; then
        if ! insmod "$STOCK_KO"; then
            log "ERROR: failed to reload stock WLAN driver $STOCK_KO"
            set_status "RESTORE_FAILED"
            return 1
        fi
    fi

    saved_wifi=1
    saved_scan=0
    if [ -f "$SAVED_ENV" ]; then
        . "$SAVED_ENV"
        rm -f "$SAVED_ENV"
    fi
    setprop sys.xos.exclusive 0
    if [ "$saved_scan" = "1" ]; then
        cmd wifi set-scan-always-available enabled >/dev/null 2>&1 || true
    fi
    if [ "$saved_wifi" = "1" ]; then
        cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || true
    fi
    do_idle || set_status "IDLE"
    log "stock WLAN restored"
    return 0
}

do_enter() {
    if [ -e /sys/class/net/xos0 ] && ip link show xos0 2>/dev/null | grep -q 'UP'; then
        log "xos0 already up"
        set_status "ACTIVE"
        return 0
    fi
    if [ ! -f "$S26U_FW" ] || [ "$(sha_of "$S26U_FW")" != "$S26U_FW_SHA" ]; then
        log "ERROR: verified S26U firmware missing at $S26U_FW"
        return 1
    fi
    [ -f "$PASSTHRU_KO" ] && [ -f "$WONDER_KO" ] && [ -x "$OWLY_BIN" ] || {
        log "ERROR: incomplete runtime payload in $RUNTIME_DIR"
        return 1
    }

    mkdir -p "$NATIVE_DIR"
    wifi_on=0
    if settings get global wifi_on 2>/dev/null | grep -q '^1$'; then wifi_on=1; fi
    scan_on=0
    if settings get global wifi_scan_always_enabled 2>/dev/null | grep -q '^1$'; then scan_on=1; fi
    cat > "$SAVED_ENV" <<EOF
saved_wifi=$wifi_on
saved_scan=$scan_on
EOF

    setprop sys.xos.exclusive 1
    set_status "ENTERING"
    cmd wifi set-scan-always-available disabled >/dev/null 2>&1 || true
    cmd wifi set-wifi-enabled disabled >/dev/null 2>&1 || true
    sleep 0.5

    if ! unload_module_if_loaded qca_cld3_peach_v2; then
        log "ERROR: could not unload stock qca_cld3_peach_v2"
        do_restore || true
        return 1
    fi

    if ! is_fw_mounted; then
        if [ -n "$BB" ]; then
            "$BB" nsenter -t 1 -m mount -o bind "$S26U_FW" "$STOCK_AMSS" || { do_restore || true; return 1; }
        else
            mount -o bind "$S26U_FW" "$STOCK_AMSS" || { do_restore || true; return 1; }
        fi
    fi

    load_module_if_missing hc_mhi_fw "$MHI_KO" || true
    load_module_if_missing hc_wonder_bridge "$BRIDGE_KO" || { do_restore || true; return 1; }

    if ! insmod "$PASSTHRU_KO" pt_vendor_chan=1 pt_dynamic_rate=1 pt_rx_ezif_marked=1 pt_remote_reo=2; then
        log "ERROR: failed to load PASSTHRU qca_cld3_peach_v2.ko"
        do_restore || true
        return 1
    fi
    if [ -e /sys/module/qca_cld3_peach_v2/parameters/pt_activate ]; then
        echo 1 > /sys/module/qca_cld3_peach_v2/parameters/pt_activate || { do_restore || true; return 1; }
    fi

    if ! insmod "$WONDER_KO"; then
        log "ERROR: failed to load wonder.ko"
        do_restore || true
        return 1
    fi

    if ! wait_for_interface wonder0 50; then
        log "ERROR: wonder0 did not appear"
        do_restore || true
        return 1
    fi
    ip link set wonder0 up || { do_restore || true; return 1; }
    if [ -x "$WONDER_INIT" ]; then
        "$WONDER_INIT" wonder0 init "$DEFAULT_FREQ" "$DEFAULT_BW" "$DEFAULT_CC" || {
            log "ERROR: wonder-init failed"
            do_restore || true
            return 1
        }
    fi

    "$OWLY_BIN" --interface wonder0 --xos-if xos0 --channel 149 >>"$NATIVE_DIR/owly.log" 2>&1 &
    echo $! > "$OWLY_PID"
    if ! wait_for_interface xos0 50; then
        log "ERROR: xos0 did not appear"
        do_restore || true
        return 1
    fi
    ip link set xos0 up || { do_restore || true; return 1; }
    wait_for_ipv6_ll xos0 50 || log "warn: xos0 link-local IPv6 not ready yet"

    set_status "ACTIVE"
    log "AWDL session active on ch149 (xos0 up)"
    return 0
}

run_locked() {
    action=$1
    case "$action" in
        idle) do_idle ;;
        enter) do_enter ;;
        restore) do_restore ;;
        status) cat "$STATUS_FILE" 2>/dev/null || echo "UNKNOWN" ;;
        *) echo "usage: $0 {idle|enter|restore|status}" >&2; return 2 ;;
    esac
}

action=${1:-status}
mkdir -p "$NATIVE_DIR"
if [ -n "$BB" ]; then
    exec 9>"$RADIO_LOCK"
    "$BB" flock 9
    run_locked "$action"
else
    run_locked "$action"
fi
