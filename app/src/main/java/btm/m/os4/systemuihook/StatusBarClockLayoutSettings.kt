// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal object StatusBarClockLayoutSettings {
    private const val FIRST_SIZE = "status_bar_clock_first_size_percent"
    private const val SECOND_SIZE = "status_bar_clock_second_size_percent"
    private const val LINE_GAP = "status_bar_clock_line_gap_percent"
    private const val ALIGNMENT = "status_bar_clock_alignment"
    private const val POWER = "status_bar_clock_second_power"
    const val CENTER = 0
    const val LEFT = 1
    const val RIGHT = 2

    data class Options(
        val firstSize: Int = 0,
        val secondSize: Int = 0,
        val lineGap: Int = 0,
        val alignment: Int = CENTER,
        val power: Boolean = false,
    ) {
        fun normalized() = copy(
            firstSize = firstSize.coerceIn(-100, 100),
            secondSize = secondSize.coerceIn(-100, 100),
            lineGap = lineGap.coerceIn(-100, 100),
            alignment = alignment.takeIf { it in CENTER..RIGHT } ?: CENTER,
        )
    }

    fun isLayoutKey(key: String) = when (key) {
        FIRST_SIZE, SECOND_SIZE, LINE_GAP, ALIGNMENT, POWER -> true
        else -> false
    }

    fun read(prefs: SharedPreferences) = Options(
        firstSize = prefs.getInt(FIRST_SIZE, 0),
        secondSize = prefs.getInt(SECOND_SIZE, 0),
        lineGap = prefs.getInt(LINE_GAP, 0),
        alignment = prefs.getInt(ALIGNMENT, CENTER),
        power = prefs.getBoolean(POWER, false),
    ).normalized()

    private fun local(context: Context) = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    fun read(context: Context) = read(local(context))

    fun syncRemote(context: Context, service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), read(context))
    }

    fun save(context: Context, service: XposedService?, options: Options): Options {
        val next = options.normalized()
        write(local(context), next)
        service?.let { write(it.getRemotePreferences(REMOTE_PREFERENCE_GROUP), next) }
        return next
    }

    private fun write(prefs: SharedPreferences, options: Options) {
        prefs.edit()
            .putInt(FIRST_SIZE, options.firstSize)
            .putInt(SECOND_SIZE, options.secondSize)
            .putInt(LINE_GAP, options.lineGap)
            .putInt(ALIGNMENT, options.alignment)
            .putBoolean(POWER, options.power)
            .apply()
    }

    fun completePreset(values: JSONObject) {
        fun number(key: String) = values.optJSONObject(key)?.optInt("value", 0) ?: 0
        fun put(key: String, value: Int) {
            values.put(key, JSONObject().put("type", "int").put("value", value))
        }
        val options = Options(
            firstSize = number(FIRST_SIZE),
            secondSize = number(SECOND_SIZE),
            lineGap = number(LINE_GAP),
            alignment = number(ALIGNMENT),
            power = values.optJSONObject(POWER)?.optBoolean("value", false) ?: false,
        ).normalized()
        put(FIRST_SIZE, options.firstSize)
        put(SECOND_SIZE, options.secondSize)
        put(LINE_GAP, options.lineGap)
        put(ALIGNMENT, options.alignment)
        values.put(POWER, JSONObject().put("type", "boolean").put("value", options.power))
    }
}
