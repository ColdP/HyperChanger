// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_OVERLAY_ANIM_ENABLED = "overlay_anim_enabled"
internal const val KEY_LOCKSCREEN_HIDE_STATUS_BAR = "lockscreen_hide_status_bar"

/**
 * Settings for the HyperOverlayAnim port (负一屏 / 全局搜索 open-close transition) and the
 * lock-screen status-bar hider. Kept in its own file (not HookSettings) on purpose.
 */
internal data class OverlayAnimSettings(
    val overlayAnimEnabled: Boolean = true,
    val lockScreenHideStatusBar: Boolean = false,
)

internal fun readOverlayAnimSettings(p: SharedPreferences): OverlayAnimSettings =
    OverlayAnimSettings(
        overlayAnimEnabled = p.getBoolean(KEY_OVERLAY_ANIM_ENABLED, true),
        lockScreenHideStatusBar = p.getBoolean(KEY_LOCKSCREEN_HIDE_STATUS_BAR, false),
    )

internal fun completeOverlayAnimPreset(values: JSONObject) {
    if (!values.has(KEY_OVERLAY_ANIM_ENABLED)) {
        values.put(
            KEY_OVERLAY_ANIM_ENABLED,
            JSONObject().put("type", "boolean").put("value", true),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_HIDE_STATUS_BAR)) {
        values.put(
            KEY_LOCKSCREEN_HIDE_STATUS_BAR,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
}

internal class OverlayAnimSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: OverlayAnimSettings = readOverlayAnimSettings(local)
        private set

    fun reload() {
        settings = readOverlayAnimSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = if (local.contains(KEY_OVERLAY_ANIM_ENABLED) || local.contains(KEY_LOCKSCREEN_HIDE_STATUS_BAR)) {
            readOverlayAnimSettings(local)
        } else {
            readOverlayAnimSettings(remote)
        }
        write(local, settings)
        write(remote, settings)
    }

    fun update(
        service: XposedService?,
        transform: (OverlayAnimSettings) -> OverlayAnimSettings,
    ) {
        val updated = transform(settings)
        settings = updated
        write(local, updated)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, updated) }
    }

    private fun write(p: SharedPreferences, value: OverlayAnimSettings) {
        p.edit()
            .putBoolean(KEY_OVERLAY_ANIM_ENABLED, value.overlayAnimEnabled)
            .putBoolean(KEY_LOCKSCREEN_HIDE_STATUS_BAR, value.lockScreenHideStatusBar)
            .apply()
    }
}
