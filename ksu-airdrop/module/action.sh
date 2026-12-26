#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# KernelSU Action button: report live status and recover stuck exclusive-radio state.
MODDIR=${0%/*}
. "$MODDIR/common.sh"

echo "=== HyperChanger AirDrop Companion ==="
echo "Device:      $(getprop ro.product.device) (SDK $(getprop ro.build.version.sdk))"
echo "Kernel:      $(uname -r)"
echo "Channel:     $(read_channel_mode)"
echo "Companion:   $(getprop sys.xos.companion)"
echo "Exclusive:   $(getprop sys.xos.exclusive)"
echo "RadioState:  $(radio_state)"
echo "WonderNode:  $(cat /proc/sys/net/wonder/wonder_enable 2>/dev/null || echo missing)"
echo "xos0:        $(ip -br link show xos0 2>/dev/null || echo missing)"
echo "XOS Binder:  $(service check "$XOS_BINDER_SERVICE" 2>/dev/null || echo unavailable)"

state=$(radio_state)
excl=$(getprop sys.xos.exclusive)
if [ "$state" = "RESTORE_FAILED" ] || [ "$excl" = "1" ] || [ -f "$SAVED_ENV" ]; then
    echo "Attempting recovery restore..."
    stop_bridge || true
    radio_restore || restore_settings_only
    echo "Recovery complete. RadioState=$(radio_state)"
fi
