// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

internal object StatusBarClockPower {
    // BatteryManager reports signed microamps and the battery broadcast reports millivolts.
    fun watts(microamps: Int, millivolts: Int): Double? {
        if (microamps == Int.MIN_VALUE || millivolts <= 0) return null
        return microamps.toDouble() * millivolts / 1_000_000_000.0
    }

    fun read(context: Context): Double? = runCatching {
        val battery = context.getSystemService(BatteryManager::class.java) ?: return null
        val voltage = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: return null
        watts(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW), voltage)
    }.getOrNull()

    fun display(value: Double?, tr: (String, String) -> String): String {
        if (value == null) return tr("statusBarClockPowerUnavailable", "— W")
        val pattern = if (value > 0) tr("statusBarClockPowerCharging", "+%.2f W")
            else tr("statusBarClockPowerWatts", "%.2f W")
        return String.format(Locale.getDefault(), pattern, abs(value))
    }
}

/** The sheet preview and SystemUI use the same row scaling, spacing and alignment. */
internal fun renderStatusClockRows(
    view: TextView,
    text: String,
    options: StatusBarClockLayoutSettings.Options,
) {
    val horizontal = when (options.alignment) {
        StatusBarClockLayoutSettings.LEFT -> Gravity.LEFT
        StatusBarClockLayoutSettings.RIGHT -> Gravity.RIGHT
        else -> Gravity.CENTER_HORIZONTAL
    }
    val gravity = Gravity.CENTER_VERTICAL or horizontal
    if (view.gravity != gravity) view.gravity = gravity

    val height = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
    val line = view.paint.fontSpacing.coerceAtLeast(1f)
    val base = if (height > 0) (height / (2f * line)).coerceAtMost(.78f) else .7f
    val first = 1f + options.firstSize / 100f
    val second = 1f + options.secondSize / 100f
    // Negative gaps pull the rows together. Limit overlap to the smaller row.
    val gap = options.lineGap / 100f * minOf(1f, first, second)
    val total = first + second + gap
    val scale = if (height > 0 && total > 0f) minOf(base, height / (line * total)) else base
    val extra = line * scale * gap
    if (view.lineSpacingExtra != extra || view.lineSpacingMultiplier != 1f) view.setLineSpacing(extra, 1f)

    val split = text.indexOf('\n')
    if (split < 0) {
        view.text = text
        return
    }
    val rows = when {
        first == 0f && second == 0f -> ""
        first == 0f -> text.substring(split + 1)
        second == 0f -> text.substring(0, split)
        else -> text
    }
    view.text = SpannableString(rows).apply {
        if (first > 0f) setSpan(RelativeSizeSpan(scale * first), 0, split, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (second > 0f) setSpan(RelativeSizeSpan(scale * second), if (first > 0f) split + 1 else 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
