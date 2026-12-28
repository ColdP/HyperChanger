// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context

/**
 * 桌面时钟图标秒针开关。
 *
 * 独立 SharedPreferences，不并入 [HomeCustomIconSettings] 的序列化 / 云同步，
 * 避免为一个 root 系统能力改动图标包设置的读写与迁移。
 *
 * 默认关闭：开启会 bind 系统动态图标资源并强停桌面，属于有可见副作用的操作，
 * 不应在升级后擅自生效；实际挂载 / 卸载由 [ClockSecondRoot] 完成。
 */
internal object ClockSecondPrefs {
    private const val PREFS = "home_clock_second"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
