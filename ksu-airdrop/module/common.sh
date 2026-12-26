#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Shared constants and helpers for the HyperChanger AirDrop companion KernelSU module.
# Zero system/vendor partition modifications: runtime artifacts live under /data/local/tmp/xos/hc-airdrop,
# firmware substitution uses a session-scoped bind mount in mount namespace 1, and all .ko modules load in RAM.

MODULE_DIR=/data/adb/modules/hyperchanger_airdrop
CONFIG_DIR=/data/adb/hyperchanger_airdrop
CHANNEL_CONFIG=$CONFIG_DIR/channel.conf
RUNTIME_DIR=/data/local/tmp/xos/hc-airdrop
NATIVE_DIR=/data/local/tmp/xos/native
MODULE_LOG=$NATIVE_DIR/module.log
STATUS_FILE=$NATIVE_DIR/status
SAVED_ENV=$NATIVE_DIR/saved.env
SUPERVISOR_LOCK=$NATIVE_DIR/supervisor.lock
RADIO_LOCK=$NATIVE_DIR/radio.lock

SUPPORTED_DEVICES="pandora pudding popsicle nezha myron"
EXPECTED_SDK=37
EXPECTED_KERNEL_DESC='6.12.69-android16-6-*-4k (or custom 6.12.69*-4k)'

STOCK_AMSS=/vendor/firmware_mnt/image/peach/amss20.bin
STOCK_AMSS_SHA=8d0ac09be5489393ed23c19ace3ea9e44ceff5e29c4bb75ea3d22acf26d92e8f
STOCK_KO=/vendor_dlkm/lib/modules/qca_cld3_peach_v2.ko
BUILD_ID_PATH=/sys/module/qca_cld3_peach_v2/notes/.note.gnu.build-id
# Verified stock qca_cld3_peach_v2.ko .note.gnu.build-id SHA-256 allowlist:
# - e2db5a4c... : HyperOS OS4.0.6.0 / OS4.0.8.0
# - 5e493a1c... : HyperOS OS4.0.10.0
STOCK_NOTE_SHAS="e2db5a4c55b3664d2aa3d5ce4dc24af67df31f58d88f4e65121fd5aa0b050ecd 5e493a1c8dc219e6e2f2c6bc502ee6a5b0211bfd313e23cf0f5237d790e3c976"

# User-supplied Samsung Galaxy S26 Ultra (SM-S948B, S948BXXS6BZK1) WLAN firmware (never bundled).
S26U_FW_REL=firmware/s26u-amss20.bin
S26U_FW_SHA=71fc5c2eb2df048b6c4b494564cfbef730db879a3d8b4426c31ad23b5d448860
S26U_FW_SEARCH="/sdcard/Download/s26u-amss20.bin /sdcard/Download/amss20.bin /data/local/tmp/s26u-amss20.bin $RUNTIME_DIR/$S26U_FW_REL"

HYPERCHANGER_PKG=btm.m.os4.systemuihook
MISHARE_PKG=com.miui.mishare.connectivity
MISHARE_VC_TESTED="50401 50404 50500"
MOSEY_PKG=com.google.android.mosey
XOS_BINDER_SERVICE="com.domestic.xoscomm.IDomesticXOsComm/default"

BB=""
for cand in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    if [ -x "$cand" ]; then
        BB="$cand"
        break
    fi
done

kernel_ok() {
    case "${1%-dirty}" in
        6.12.69-4k|6.12.69-4k-*|6.12.69-*-4k|6.12.69-*-4k-*) return 0 ;;
    esac
    return 1
}

stock_note_ok() {
    [ -n "$1" ] || return 1
    case " $STOCK_NOTE_SHAS " in
        *" $1 "*) return 0 ;;
    esac
    return 1
}

device_ok() {
    case " $SUPPORTED_DEVICES " in
        *" $1 "*) return 0 ;;
    esac
    return 1
}

read_channel_mode() {
    if [ -f "$CHANNEL_CONFIG" ]; then
        val=$(sed -n '1p' "$CHANNEL_CONFIG" 2>/dev/null | tr -d '\r\n ')
        case "$val" in
            xos|mosey) echo "$val"; return 0 ;;
        esac
    fi
    echo "xos"
}

mlog() {
    mkdir -p "$NATIVE_DIR" 2>/dev/null
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$MODULE_LOG"
}

sha_of() {
    sha256sum "$1" 2>/dev/null | awk '{print $1}'
}

radio_state() {
    cat "$STATUS_FILE" 2>/dev/null || echo "UNKNOWN"
}

trim_log() {
    [ -f "$1" ] || return 0
    sz=$(wc -c < "$1" 2>/dev/null || echo 0)
    if [ "$sz" -gt 524288 ]; then
        tail -n 2000 "$1" > "$1.tmp" && mv "$1.tmp" "$1"
    fi
}

kill_matching() {
    sig=$1
    pattern=$2
    /system/bin/ps -A -o PID,ARGS 2>/dev/null | while read -r pid args; do
        case "$pid" in ''|*[!0-9]*) continue ;; esac
        [ "$pid" = "$$" ] && continue
        printf '%s\n' "$args" | grep -qE -- "$pattern" && kill "-$sig" "$pid" 2>/dev/null
    done
    return 0
}

stop_bridge() {
    i=0
    while [ "$i" -lt 150 ]; do
        sig=TERM
        [ "$i" -ge 33 ] && sig=KILL
        kill_matching "$sig" '(^|/)sh [^ ]*/bridge-supervisor[.]sh'
        kill_matching "$sig" 'com[.]hyperchanger[.]airdrop[.]XosBridge'
        if { [ ! -d "$NATIVE_DIR" ] || [ -z "$BB" ] || "$BB" flock -n "$SUPERVISOR_LOCK" true 2>/dev/null; } && \
           ! /system/bin/ps -A -o ARGS 2>/dev/null | grep -qE 'com[.]hyperchanger[.]airdrop[.]XosBridge'; then
            return 0
        fi
        i=$((i + 1))
        sleep 0.3
    done
    return 1
}

stop_old_service() {
    kill_matching TERM '/data/adb/modules/hyperchanger_airdrop/service[.]sh'
    kill_matching TERM 'inotifyd - /data/adb/modules/hyperchanger_airdrop( |:)'
    sleep 0.5
    return 0
}

radio_restore() {
    [ -f "$RUNTIME_DIR/radio.sh" ] || return 0
    if [ -n "$BB" ]; then
        "$BB" nsenter -t 1 -m /system/bin/sh "$RUNTIME_DIR/radio.sh" restore >>"$MODULE_LOG" 2>&1
    else
        /system/bin/sh "$RUNTIME_DIR/radio.sh" restore >>"$MODULE_LOG" 2>&1
    fi
}

radio_idle() {
    j=0
    while [ "$j" -lt 30 ] && [ ! -e /sys/module/qca_cld3_peach_v2 ]; do
        j=$((j + 1))
        sleep 1
    done
    [ -f "$RUNTIME_DIR/radio.sh" ] || return 1
    if [ -n "$BB" ]; then
        "$BB" nsenter -t 1 -m /system/bin/sh "$RUNTIME_DIR/radio.sh" idle >>"$MODULE_LOG" 2>&1
    else
        /system/bin/sh "$RUNTIME_DIR/radio.sh" idle >>"$MODULE_LOG" 2>&1
    fi
}

restore_settings_only() {
    [ -f "$SAVED_ENV" ] || return 0
    saved_wifi=1
    saved_scan=0
    . "$SAVED_ENV"
    setprop sys.xos.exclusive 0
    if [ "$saved_scan" = "1" ]; then
        cmd wifi set-scan-always-available enabled >/dev/null 2>&1 || true
    fi
    if [ "$saved_wifi" = "1" ]; then
        cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || true
    fi
    mkdir -p "$RUNTIME_DIR/state" 2>/dev/null
    mv "$SAVED_ENV" "$RUNTIME_DIR/state/previous-boot.env" 2>/dev/null || rm -f "$SAVED_ENV"
    mlog "restored saved Wi-Fi settings only"
}

unload_idle() {
    [ -e "$SAVED_ENV" ] && return 1
    [ -e /sys/module/qca_cld3_peach_v2/parameters/pt_activate ] && return 1
    if [ -e /sys/module/wonder ]; then rmmod wonder 2>/dev/null || return 1; fi
    if [ -e /sys/module/hc_wonder_bridge ]; then rmmod hc_wonder_bridge 2>/dev/null || return 1; fi
    if [ -e /sys/module/hc_mhi_fw ]; then rmmod hc_mhi_fw 2>/dev/null || true; fi
    return 0
}

sync_runtime() {
    src=$1
    [ -f "$src/installation.sha256" ] || return 1
    if [ -f "$RUNTIME_DIR/installation.sha256" ] && \
       cmp -s "$src/installation.sha256" "$RUNTIME_DIR/installation.sha256" && \
       (cd "$RUNTIME_DIR" && sha256sum -c installation.sha256 >/dev/null 2>&1); then
        return 0
    fi
    mkdir -p "$RUNTIME_DIR/state" "$RUNTIME_DIR/radio" "$RUNTIME_DIR/firmware" "$NATIVE_DIR" || return 1
    chmod 700 "$RUNTIME_DIR" "$RUNTIME_DIR/state" "$NATIVE_DIR"
    while read -r expected_sha rel_path; do
        [ -n "$rel_path" ] || continue
        mkdir -p "$(dirname "$RUNTIME_DIR/$rel_path")" || return 1
        cp "$src/$rel_path" "$RUNTIME_DIR/$rel_path.new" && mv "$RUNTIME_DIR/$rel_path.new" "$RUNTIME_DIR/$rel_path" || return 1
    done < "$src/installation.sha256"
    cp "$src/installation.sha256" "$RUNTIME_DIR/installation.sha256" || return 1
    for exec_file in radio.sh bridge-supervisor.sh owly-xosd wonder-init; do
        [ -f "$RUNTIME_DIR/$exec_file" ] && chmod 700 "$RUNTIME_DIR/$exec_file"
    done
    sync
    (cd "$RUNTIME_DIR" && sha256sum -c installation.sha256 >/dev/null)
}
