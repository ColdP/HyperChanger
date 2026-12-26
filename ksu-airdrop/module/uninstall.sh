#!/system/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Clean uninstall: stop daemon, restore stock Wi-Fi/driver, unload idle modules, remove temp files.
MODDIR=${0%/*}
. "$MODDIR/common.sh"

stop_old_service || true
stop_bridge || true
radio_restore || restore_settings_only
unload_idle || true
setprop sys.xos.companion 0
setprop sys.xos.exclusive 0
rm -rf "$RUNTIME_DIR" "$NATIVE_DIR" "$CONFIG_DIR"
rmdir /data/local/tmp/xos 2>/dev/null || true
