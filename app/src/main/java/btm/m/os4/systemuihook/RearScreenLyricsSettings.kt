// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import kotlin.math.roundToInt

internal const val KEY_REAR_SCREEN_LYRICS = "rear_screen_lyrics"

internal data class RearScreenLyricsSettings(
    val moreSources: Boolean = false,
    val translation: Boolean = false,
    val romanization: Boolean = false,
    val textScale: Float = 1f,
) {
    val anyActive: Boolean
        get() = moreSources || translation || romanization || textScale != 1f

    fun normalized(): RearScreenLyricsSettings {
        val safeScale = if (textScale.isFinite()) textScale.coerceIn(0.7f, 1.3f) else 1f
        val snapped = (safeScale * 20f).roundToInt() / 20f
        return copy(textScale = snapped)
    }

    fun json(): String = JSONObject()
        .put("moreSources", moreSources)
        .put("translation", translation)
        .put("romanization", romanization)
        .put("textScale", textScale.toDouble())
        .toString()

    companion object {
        fun parse(raw: String?): RearScreenLyricsSettings {
            val j = runCatching { JSONObject(raw.orEmpty()) }.getOrDefault(JSONObject())
            return RearScreenLyricsSettings(
                moreSources = j.optBoolean("moreSources", false),
                translation = j.optBoolean("translation", false),
                romanization = j.optBoolean("romanization", false),
                textScale = j.optDouble("textScale", 1.0).toFloat(),
            ).normalized()
        }
    }
}

internal fun readRearScreenLyricsSettings(prefs: SharedPreferences): RearScreenLyricsSettings =
    RearScreenLyricsSettings.parse(prefs.getString(KEY_REAR_SCREEN_LYRICS, null))

internal class RearScreenLyricsSettingsStore internal constructor(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))

    var settings: RearScreenLyricsSettings = readRearScreenLyricsSettings(local)
        private set

    fun reload() {
        settings = readRearScreenLyricsSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = readRearScreenLyricsSettings(
            if (local.contains(KEY_REAR_SCREEN_LYRICS)) local else remote
        )
        write(local)
        write(remote)
    }

    fun update(service: XposedService?, transform: (RearScreenLyricsSettings) -> RearScreenLyricsSettings) {
        settings = transform(readRearScreenLyricsSettings(local)).normalized()
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }

    private fun write(prefs: SharedPreferences) {
        prefs.edit().putString(KEY_REAR_SCREEN_LYRICS, settings.json()).apply()
    }
}

internal fun completeRearScreenLyricsPreset(values: JSONObject) {
    val settings = RearScreenLyricsSettings.parse(
        values.optJSONObject(KEY_REAR_SCREEN_LYRICS)?.optString("value")
    )
    values.put(
        KEY_REAR_SCREEN_LYRICS,
        JSONObject().put("type", "string").put("value", settings.json()),
    )
}

@Composable
internal fun RearScreenLyricsCardContent(openLyricLibrary: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { RearScreenLyricsSettingsStore(context) }
    var state by remember { mutableStateOf(store.settings) }
    LaunchedEffect(service) {
        service?.let {
            store.syncRemote(it)
            state = store.settings
        }
    }
    fun update(transform: (RearScreenLyricsSettings) -> RearScreenLyricsSettings) {
        store.update(service, transform)
        state = store.settings
    }
    Column {
        InterfaceSwitchPreference(
            title = tr("rearLyricsMoreSources", "为背屏歌词添加更多的歌词来源"),
            summary = tr("rearLyricsMoreSourcesSummary", "接入 HyperChanger 锁屏歌词同款歌词来源，并解除支持应用限制"),
            checked = state.moreSources,
            onCheckedChange = { enabled -> update { it.copy(moreSources = enabled) } },
        )
        InterfaceSwitchPreference(
            title = tr("rearLyricsTranslation", "为背屏歌词添加翻译功能"),
            summary = tr("rearLyricsTranslationSummary", "优先解析双语歌词，缺失时自动在线匹配翻译"),
            checked = state.translation,
            onCheckedChange = { enabled -> update { it.copy(translation = enabled) } },
        )
        InterfaceSwitchPreference(
            title = tr("rearLyricsRomanization", "为背屏歌词添加罗马音"),
            summary = tr("rearLyricsRomanizationSummary", "为日韩、粤语等外语歌词显示罗马音或注音"),
            checked = state.romanization,
            onCheckedChange = { enabled -> update { it.copy(romanization = enabled) } },
        )
        EditableSliderPreference(
            title = tr("rearLyricsTextScale", "背屏歌词字号缩放"),
            value = state.textScale,
            valueRange = 0.7f..1.3f,
            steps = 11,
            defaultValue = 1f,
            valueText = "${(state.textScale * 100f).roundToInt()}%",
            onValueChange = { value -> state = state.copy(textScale = value) },
            onValueChangeFinished = { update { it.copy(textScale = state.textScale) } },
        )
        SharedViewArrowPreference(
            title = tr("歌词库", "歌词库"),
            onClick = openLyricLibrary,
        )
    }
}
