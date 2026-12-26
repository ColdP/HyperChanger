#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Boot service for HyperChanger AirDrop Companion.
MODDIR=${0%/*}
. "$MODDIR/common.sh"

while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 2
done

mkdir -p "$NATIVE_DIR" "$RUNTIME_DIR/state" "$CONFIG_DIR"
trim_log "$MODULE_LOG"

disable_self() {
    reason=$1
    mlog "disabling module: $reason"
    setprop sys.xos.companion 0
    setprop sys.xos.exclusive 0
    restore_settings_only
    touch "$MODDIR/disable"
    exit 0
}

device=$(getprop ro.product.device)
sdk=$(getprop ro.build.version.sdk)
kernel=$(uname -r)

device_ok "$device" || disable_self "unsupported device $device"
[ "$sdk" = "$EXPECTED_SDK" ] || disable_self "unexpected sdk $sdk"
kernel_ok "$kernel" || disable_self "unexpected kernel $kernel"
[ "$(sha_of "$STOCK_AMSS")" = "$STOCK_AMSS_SHA" ] || disable_self "stock amss20.bin hash mismatch"

if [ -r "$BUILD_ID_PATH" ]; then
    stock_note_ok "$(sha_of "$BUILD_ID_PATH")" || disable_self "stock driver build-id mismatch"
fi

# Recover from an interrupted session across reboot.
if [ -f "$SAVED_ENV" ]; then
    restore_settings_only
fi

# Apply runtime SELinux allow rules for Android 16/17 MiShare domains if ksud is available.
if command -v ksud >/dev/null 2>&1; then
    boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null || echo "")
    if [ "$(cat "$RUNTIME_DIR/state/sepolicy.boot_id" 2>/dev/null)" != "$boot_id" ]; then
        ksud sepolicy patch "allow platform_app default_android_service service_manager find" >/dev/null 2>&1 || true
        ksud sepolicy patch "allow platform_app_36 default_android_service service_manager find" >/dev/null 2>&1 || true
        ksud sepolicy patch "allow platform_app xoscomm_service service_manager find" >/dev/null 2>&1 || true
        ksud sepolicy patch "allow platform_app_36 xoscomm_service service_manager find" >/dev/null 2>&1 || true
        echo "$boot_id" > "$RUNTIME_DIR/state/sepolicy.boot_id"
    fi
fi

# Watch the module disable flag so toggling in KernelSU pauses/resumes cleanly.
start_watcher() {
    if [ -n "$BB" ]; then
        (
            while true; do
                "$BB" inotifyd - "$MODDIR:d" 2>/dev/null | while read -r _ _ file; do
                    if [ "$file" = "disable" ]; then
                        if [ -f "$MODDIR/disable" ]; then
                            mlog "disable flag created; stopping bridge and restoring radio"
                            setprop sys.xos.companion 0
                            stop_bridge
                            radio_restore
                            unload_idle || true
                        fi
                    fi
                done
                sleep 2
            done
        ) &
    fi
}

[ -f "$MODDIR/disable" ] && exit 0

if [ ! -f "$RUNTIME_DIR/installation.sha256" ] && [ -f "$MODDIR/payload/installation.sha256" ]; then
    sync_runtime "$MODDIR/payload" || disable_self "failed to sync runtime payload"
fi

channel=$(read_channel_mode)
mlog "boot start: device=$device kernel=$kernel channel=$channel"
setprop sys.xos.companion 1

if [ "$channel" = "mosey" ]; then
    # Dual-channel hook: leave XOS idle modules off when user pins Mosey channel.
    if pm path "$MOSEY_PKG" >/dev/null 2>&1; then
        mlog "channel=mosey active; skipping XOS bridge startup"
        echo "MOSEY_MODE" > "$STATUS_FILE"
        exit 0
    fi
    mlog "channel=mosey requested but $MOSEY_PKG missing; falling back to xos"
fi

radio_idle || mlog "radio_idle returned non-zero (check module.log)"
start_watcher

while [ ! -f "$MODDIR/disable" ]; do
    if [ -f "$RUNTIME_DIR/bridge-supervisor.sh" ]; then
        /system/bin/sh "$RUNTIME_DIR/bridge-supervisor.sh" >>"$MODULE_LOG" 2>&1 || true
    fi
    [ -f "$MODDIR/disable" ] && break
    sleep 5
done
