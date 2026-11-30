// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text

internal enum class LockscreenTallWidget(
    val id: String,
    val wide: Boolean,
    val category: LockscreenWidgetCategory,
    val titleKey: String,
    val fallback: String,
    val icon: Int,
    val sample: LockscreenTallWidgetContent,
) {
    WEATHER("tall_weather", true, LockscreenWidgetCategory.WEATHER, "lockscreenTallWeather", "天气概览",
        R.drawable.ic_widget_weather_preview, LockscreenTallWidgetContent("24°", "H 27° · L 19°", "64% · UV 5")),
    BATTERY("tall_battery", true, LockscreenWidgetCategory.DEVICE, "lockscreenTallBattery", "电池状态",
        R.drawable.ic_widget_battery_bolt, LockscreenTallWidgetContent("82%", "32.5°C", progress = .82f)),
    AGENDA("tall_agenda", true, LockscreenWidgetCategory.TIME, "lockscreenTallAgenda", "日程概览",
        R.drawable.ic_widget_memo, LockscreenTallWidgetContent("10:30", "12/01")),
    ACTIVITY("tall_activity", true, LockscreenWidgetCategory.HEALTH, "lockscreenTallActivity", "活动进度",
        R.drawable.ic_widget_steps, LockscreenTallWidgetContent("6,420", "6,420 / 8,000", "6 / 12", .80f, .50f)),
    SUN("tall_sun", false, LockscreenWidgetCategory.WEATHER, "lockscreenTallSun", "日出与日落",
        R.drawable.ic_widget_sunrise, LockscreenTallWidgetContent("06:42", "17:28")),
    CLOCK("tall_clock", false, LockscreenWidgetCategory.TIME, "lockscreenTallClock", "双时区时钟",
        R.drawable.ic_widget_world_clock, LockscreenTallWidgetContent("09:41", "10:41", "TYO")),
    DATE("tall_date", false, LockscreenWidgetCategory.TIME, "lockscreenTallDate", "日历与闹钟",
        R.drawable.ic_widget_alarm, LockscreenTallWidgetContent("30", "MON", "07:30"));

    fun title() = tr(titleKey, fallback)
    fun title(context: Context) = UnlockIslandRuntime.tr(context, titleKey, fallback)

    companion object {
        private val byId = entries.associateBy { it.id }
        fun find(id: String) = byId[id]
    }
}

internal data class LockscreenTallWidgetContent(
    val primary: String,
    val secondary: String,
    val detail: String = "",
    val progress: Float? = null,
    val secondaryProgress: Float? = null,
    val icon: Drawable? = null,
)

internal class LockscreenTallWidgetView(
    context: Context,
    private val widget: LockscreenTallWidget,
    private val iconDrawable: Drawable?,
) : LinearLayout(context) {
    private val icon = ImageView(context)
    private val title = label(10f)
    private val primary = label(if (widget.wide) 25f else 16f)
    private val secondary = label(11f)
    private val detail = label(10f)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val secondaryProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        val side = dp(if (widget.wide) 15 else 5)
        setPadding(side, dp(5), side, dp(5))
        addView(icon, LayoutParams(dp(22), dp(22)).apply { bottomMargin = dp(4) })
        if (widget.wide) {
            title.text = widget.title(context)
            addView(title, LayoutParams(-1, -2))
        }
        addView(primary, LayoutParams(-1, -2))
        addView(secondary, LayoutParams(-1, -2).apply { topMargin = dp(2) })
        addView(progress, LayoutParams(-1, dp(5)).apply { topMargin = dp(3) })
        addView(detail, LayoutParams(-1, -2).apply { topMargin = dp(3) })
        addView(secondaryProgress, LayoutParams(-1, dp(5)).apply { topMargin = dp(3) })
    }

    fun bind(content: LockscreenTallWidgetContent, color: Int) {
        icon.setImageDrawable(content.icon ?: iconDrawable)
        icon.imageTintList = ColorStateList.valueOf(color)
        listOf(title, primary, secondary, detail).forEach { it.setTextColor(color) }
        primary.text = content.primary
        secondary.text = content.secondary
        secondary.visibility = if (content.secondary.isBlank()) GONE else VISIBLE
        detail.text = content.detail
        detail.visibility = if (content.detail.isBlank()) GONE else VISIBLE
        fun bindProgress(view: ProgressBar, value: Float?) {
            view.visibility = if (value == null) GONE else VISIBLE
            view.progress = ((value ?: 0f).coerceIn(0f, 1f) * 100).roundToInt()
            view.progressTintList = ColorStateList.valueOf(color)
        }
        bindProgress(progress, content.progress)
        bindProgress(secondaryProgress, content.secondaryProgress)
    }

    private fun label(size: Float) = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        textSize = size
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
}

@Composable
internal fun LockscreenTallWidgetPreview(widget: LockscreenTallWidget, color: Color, modifier: Modifier) {
    val sample = widget.sample
    Column(
        modifier.padding(horizontal = if (widget.wide) 15.dp else 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Image(painterResource(widget.icon), null, Modifier.size(22.dp), colorFilter = ColorFilter.tint(color))
        if (widget.wide) TallWidgetPreviewLabel(widget.title(), color, 10)
        TallWidgetPreviewLabel(sample.primary, color, if (widget.wide) 25 else 16)
        TallWidgetPreviewLabel(sample.secondary, color, 11)
        sample.progress?.let { TallWidgetPreviewProgress(it, color) }
        if (sample.detail.isNotBlank()) TallWidgetPreviewLabel(sample.detail, color, 10)
        sample.secondaryProgress?.let { TallWidgetPreviewProgress(it, color) }
    }
}

@Composable
private fun TallWidgetPreviewLabel(value: String, color: Color, size: Int) {
    Text(value, color = color, fontSize = size.sp, lineHeight = (size + 1).sp,
        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun TallWidgetPreviewProgress(progress: Float, color: Color) {
    Box(Modifier.fillMaxWidth().height(4.dp).background(color.copy(alpha = .25f), CircleShape)) {
        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(color, CircleShape))
    }
}
