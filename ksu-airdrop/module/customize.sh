#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# KernelSU installer for HyperChanger AirDrop Companion. Writes nothing to system/vendor partitions.
SKIPUNZIP=0
. "$MODPATH/common.sh"

# Zero partition overlay.
touch "$MODPATH/skip_mount"

ui_print "=========================================="
ui_print "  HyperChanger AirDrop Companion"
ui_print "  $(grep '^version=' "$MODPATH/module.prop" | cut -d= -f2)  (zero partition modification)"
ui_print "=========================================="

[ -n "$BB" ] || abort "! BusyBox not found (KernelSU / APatch / Magisk required)"

device=$(getprop ro.product.device)
sdk=$(getprop ro.build.version.sdk)
os=$(getprop ro.mi.os.version.incremental)
kernel=$(uname -r)
ui_print "- Device: $(getprop ro.product.marketname) ($device)"
ui_print "- System: HyperOS $os (SDK $sdk)"
ui_print "- Kernel: $kernel"

device_ok "$device" || abort "! Unsupported device: $device (supported: $SUPPORTED_DEVICES)"
[ "$sdk" = "$EXPECTED_SDK" ] || abort "! Android SDK $EXPECTED_SDK required (found $sdk)"
if ! kernel_ok "$kernel"; then
    ui_print "! Kernel mismatch. Expected: $EXPECTED_KERNEL_DESC"
    abort "! Aborted without modifying device state"
fi

if [ -e "$SAVED_ENV" ] || [ -e /sys/class/net/xos0 ] || \
   [ -e /sys/module/qca_cld3_peach_v2/parameters/pt_activate ]; then
    abort "! An AirDrop session appears active. Close AirDrop before installing."
fi
if grep -q " $STOCK_AMSS " /proc/1/mountinfo 2>/dev/null; then
    abort "! Stock WLAN firmware is currently bind-mounted. Reboot before installing."
fi

[ "$(sha_of "$STOCK_AMSS")" = "$STOCK_AMSS_SHA" ] || abort "! Stock WLAN firmware hash mismatch (OTA changed firmware)"
if [ -r "$BUILD_ID_PATH" ]; then
    stock_note_ok "$(sha_of "$BUILD_ID_PATH")" || abort "! Stock WLAN driver build-id mismatch (OTA changed driver)"
else
    ui_print "- Stock WLAN driver not loaded yet; build-id will be rechecked after boot"
fi

vc=$(dumpsys package "$MISHARE_PKG" 2>/dev/null | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -n 1)
[ -n "$vc" ] || abort "! MiShare ($MISHARE_PKG) not found"
case " $MISHARE_VC_TESTED " in
    *" $vc "*) ui_print "- MiShare versionCode=$vc (verified)" ;;
    *) ui_print "! MiShare versionCode=$vc is untested (tested: $MISHARE_VC_TESTED)" ;;
esac

if ! pm path "$HYPERCHANGER_PKG" >/dev/null 2>&1; then
    ui_print "! HyperChanger ($HYPERCHANGER_PKG) is not installed; install it and enable its LSPosed scopes."
fi
if [ ! -d /data/adb/modules/zygisk_lsposed ] && [ ! -d /data/adb/lspd ]; then
    ui_print "! LSPosed not detected. Exclusive Wi-Fi masking requires HyperChanger via LSPosed."
fi

if [ ! -f "$MODPATH/payload/installation.sha256" ]; then
    abort "! Missing payload/installation.sha256 (this is not a full flashable ZIP)"
fi

if [ ! -f "$MODPATH/payload/$S26U_FW_REL" ]; then
    ui_print "- Searching for user-supplied S26U amss20.bin..."
    fw=""
    for cand in $S26U_FW_SEARCH; do
        if [ -f "$cand" ] && [ "$(sha_of "$cand")" = "$S26U_FW_SHA" ]; then
            fw="$cand"
            break
        fi
    done
    if [ -z "$fw" ]; then
        ui_print "! Verified S26U WLAN firmware not found."
        ui_print "  Expected SHA-256: $S26U_FW_SHA"
        ui_print "  Place the file at /sdcard/Download/s26u-amss20.bin and retry."
        abort "! Aborted without modifying device state"
    fi
    mkdir -p "$MODPATH/payload/firmware"
    cp "$fw" "$MODPATH/payload/$S26U_FW_REL" || abort "! Failed to copy firmware"
    ui_print "  Using firmware: $fw"
fi

ui_print "- Verifying module payload checksums..."
(cd "$MODPATH/payload" && sha256sum -c installation.sha256 >/dev/null) || abort "! Payload checksum verification failed"

ui_print "- Stopping previous daemon instance..."
stop_old_service
if ! stop_bridge; then
    abort "! Previous XosBridge daemon did not exit. Reboot, disable this module, and retry."
fi
[ "$(radio_state)" = "RESTORE_FAILED" ] && abort "! Previous Wi-Fi restore failed. Reboot first."

mkdir -p "$CONFIG_DIR"
if [ ! -f "$CHANNEL_CONFIG" ]; then
    echo "xos" > "$CHANNEL_CONFIG"
fi

ui_print "- Deploying runtime payload to $RUNTIME_DIR..."
sync_runtime "$MODPATH/payload" || abort "! Failed to deploy runtime payload"
if [ -f "$MODPATH/payload/$S26U_FW_REL" ]; then
    cp "$MODPATH/payload/$S26U_FW_REL" "$RUNTIME_DIR/$S26U_FW_REL" || abort "! Failed to stage firmware"
    chmod 600 "$RUNTIME_DIR/$S26U_FW_REL"
fi
rm -f "$RUNTIME_DIR/state/sepolicy.boot_id"

set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/common.sh" 0 0 0644
mlog "installed $(grep '^version=' "$MODPATH/module.prop")"

ui_print "=========================================="
ui_print "Installation complete. Reboot to activate."
ui_print "Ensure HyperChanger LSPosed scopes include:"
ui_print "  - com.miui.mishare.connectivity"
ui_print "  - com.android.intentresolver"
ui_print "  - com.google.android.gms"
ui_print "=========================================="
