// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object StatusBarClockSettings {
    private const val ENABLED = "status_bar_clock_custom_enabled"
    private const val TWO_LINES = "status_bar_clock_two_lines"
    private const val FIRST = "status_bar_clock_first_format"
    private const val SECOND = "status_bar_clock_second_format"
    private const val DEFAULT_FIRST = "HH:mm"
    private const val DEFAULT_SECOND = "MM-dd"

    data class Options(
        val enabled: Boolean = false,
        val twoLines: Boolean = false,
        val first: String = DEFAULT_FIRST,
        val second: String = DEFAULT_SECOND,
    ) {
        val pattern get() = if (twoLines) "$first\n$second" else first
    }

    fun isClockKey(key: String) = key == ENABLED || key == TWO_LINES || key == FIRST || key == SECOND

    fun preview(pattern: String): String? {
        if (pattern.isBlank() || pattern.length > 128 || pattern.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return null
        return runCatching {
            SimpleDateFormat(pattern, Locale.getDefault()).format(Date()).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // SimpleDateFormat treats quoted letters as literals. Two adjacent quotes cancel out.
    fun needsSeconds(pattern: String): Boolean {
        var quoted = false
        for (ch in pattern) {
            if (ch == '\'') quoted = !quoted
            if (!quoted && (ch == 's' || ch == 'S')) return true
        }
        return false
    }

    private fun Options.validated() = copy(
        first = if (preview(first) != null) first else DEFAULT_FIRST,
        second = if (preview(second) != null) second else DEFAULT_SECOND,
    )

    fun read(prefs: SharedPreferences) = Options(
        enabled = prefs.getBoolean(ENABLED, false),
        twoLines = prefs.getBoolean(TWO_LINES, false),
        first = prefs.getString(FIRST, DEFAULT_FIRST).orEmpty(),
        second = prefs.getString(SECOND, DEFAULT_SECOND).orEmpty(),
    ).validated()

    private fun local(context: Context) = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    fun read(context: Context) = read(local(context))

    fun syncRemote(context: Context, service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), read(context))
    }

    fun update(context: Context, service: XposedService?, transform: (Options) -> Options): Options {
        val next = transform(read(context)).validated()
        write(local(context), next)
        service?.let { write(it.getRemotePreferences(REMOTE_PREFERENCE_GROUP), next) }
        return next
    }

    private fun write(prefs: SharedPreferences, options: Options) {
        prefs.edit()
            .putBoolean(ENABLED, options.enabled)
            .putBoolean(TWO_LINES, options.twoLines)
            .putString(FIRST, options.first)
            .putString(SECOND, options.second)
            .apply()
    }

    fun completePreset(values: JSONObject) {
        fun put(key: String, type: String, value: Any) {
            values.put(key, JSONObject().put("type", type).put("value", value))
        }
        val options = Options(
            enabled = values.optJSONObject(ENABLED)?.optBoolean("value", false) ?: false,
            twoLines = values.optJSONObject(TWO_LINES)?.optBoolean("value", false) ?: false,
            first = values.optJSONObject(FIRST)?.opt("value") as? String ?: DEFAULT_FIRST,
            second = values.optJSONObject(SECOND)?.opt("value") as? String ?: DEFAULT_SECOND,
        ).validated()
        put(ENABLED, "boolean", options.enabled)
        put(TWO_LINES, "boolean", options.twoLines)
        put(FIRST, "string", options.first)
        put(SECOND, "string", options.second)
    }
}
