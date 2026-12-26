#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Supervises the XosBridge Binder daemon under an exclusive flock and restores Wi-Fi on exit/screen-off.
set -u

RUNTIME_DIR=/data/local/tmp/xos/hc-airdrop
NATIVE_DIR=/data/local/tmp/xos/native
SUPERVISOR_LOCK=$NATIVE_DIR/supervisor.lock
BRIDGE_DEX=$RUNTIME_DIR/xos-bridge.dex
RADIO_SCRIPT=$RUNTIME_DIR/radio.sh
MISHARE_PKG=com.miui.mishare.connectivity
SCREEN_OFF_GRACE_SEC=5

BB=""
for cand in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    if [ -x "$cand" ]; then BB="$cand"; break; fi
done

mkdir -p "$NATIVE_DIR"
if [ -n "$BB" ]; then
    exec 8>"$SUPERVISOR_LOCK"
    if ! "$BB" flock -n 8; then
        echo "[supervisor] another instance holds $SUPERVISOR_LOCK"
        exit 0
    fi
fi

bridge_pid=""
cleanup() {
    echo "[supervisor] shutting down; stopping XosBridge and restoring radio"
    if [ -n "$bridge_pid" ] && kill -0 "$bridge_pid" 2>/dev/null; then
        kill -TERM "$bridge_pid" 2>/dev/null || true
        wait "$bridge_pid" 2>/dev/null || true
    fi
    /system/bin/sh "$RADIO_SCRIPT" restore || true
    exit 0
}
trap cleanup TERM INT

uid=$(pm list packages -U "$MISHARE_PKG" 2>/dev/null | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
if [ -z "$uid" ]; then
    echo "[supervisor] ERROR: could not resolve UID for $MISHARE_PKG"
    exit 1
fi
if [ ! -f "$BRIDGE_DEX" ]; then
    echo "[supervisor] ERROR: missing $BRIDGE_DEX"
    exit 1
fi

echo "[supervisor] launching XosBridge for uid=$uid"
XOS_RADIO_SCRIPT="$RADIO_SCRIPT" CLASSPATH="$BRIDGE_DEX" \
    /system/bin/app_process /system/bin com.hyperchanger.airdrop.XosBridge "$uid" &
bridge_pid=$!

asleep_since=0
while kill -0 "$bridge_pid" 2>/dev/null; do
    if [ "$(getprop sys.xos.exclusive)" = "1" ]; then
        wake=$(dumpsys power 2>/dev/null | sed -n 's/.*mWakefulness=\([A-Za-z]*\).*/\1/p' | head -n 1)
        if [ "$wake" = "Asleep" ] || [ "$wake" = "Dozing" ]; then
            now=$(date +%s)
            if [ "$asleep_since" -eq 0 ]; then
                asleep_since=$now
            elif [ $((now - asleep_since)) -ge "$SCREEN_OFF_GRACE_SEC" ]; then
                echo "[supervisor] screen off for ${SCREEN_OFF_GRACE_SEC}s; restoring stock radio"
                /system/bin/sh "$RADIO_SCRIPT" restore || true
                asleep_since=0
            fi
        else
            asleep_since=0
        fi
    else
        asleep_since=0
    fi
    sleep 2
done

wait "$bridge_pid" 2>/dev/null || true
bridge_pid=""
/system/bin/sh "$RADIO_SCRIPT" restore || true
