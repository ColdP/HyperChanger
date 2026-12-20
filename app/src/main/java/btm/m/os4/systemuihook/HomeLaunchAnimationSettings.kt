// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_HOME_IOS_LAUNCH_ANIMATION = "home_ios_launch_animation"
internal const val KEY_HOME_IOS_LAUNCH_BG_EFFECT = "home_ios_launch_bg_effect"
internal const val KEY_HOME_IOS_LAUNCH_TILT = "home_ios_launch_tilt"
internal const val KEY_HOME_LAUNCH_CURVE_USE_SYSTEM = "home_launch_curve_use_system"
internal const val KEY_HOME_LAUNCH_CURVE_DAMPING = "home_launch_curve_damping"
internal const val KEY_HOME_LAUNCH_CURVE_RESPONSE = "home_launch_curve_response"
internal const val KEY_HOME_LAUNCH_CURVE_VELOCITY = "home_launch_curve_velocity"
internal const val KEY_HOME_LAUNCH_CURVE_TILT_ANGLE = "home_launch_curve_tilt_angle"
internal const val KEY_HOME_LAUNCH_CURVE_TILT_ENVELOPE = "home_launch_curve_tilt_envelope"
internal const val KEY_HOME_LAUNCH_CURVE_CORNER_COMP = "home_launch_curve_corner_comp"
internal const val KEY_HOME_LAUNCH_CURVE_MAX_DURATION = "home_launch_curve_max_duration"
internal const val KEY_HOME_LAUNCH_CURVE_PRESETS = "home_launch_curve_presets_v1"
internal const val KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET = "home_launch_curve_applied_preset_v1"
internal const val KEY_HOME_PREDICTIVE_BACK_TO_HOME = "home_predictive_back_to_home"

private val HOME_LAUNCH_PREF_KEYS = setOf(
    KEY_HOME_IOS_LAUNCH_ANIMATION,
    KEY_HOME_IOS_LAUNCH_BG_EFFECT,
    KEY_HOME_IOS_LAUNCH_TILT,
    KEY_HOME_LAUNCH_CURVE_USE_SYSTEM,
    KEY_HOME_LAUNCH_CURVE_DAMPING,
    KEY_HOME_LAUNCH_CURVE_RESPONSE,
    KEY_HOME_LAUNCH_CURVE_VELOCITY,
    KEY_HOME_LAUNCH_CURVE_TILT_ANGLE,
    KEY_HOME_LAUNCH_CURVE_TILT_ENVELOPE,
    KEY_HOME_LAUNCH_CURVE_CORNER_COMP,
    KEY_HOME_LAUNCH_CURVE_MAX_DURATION,
    KEY_HOME_LAUNCH_CURVE_PRESETS,
    KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET,
    KEY_HOME_PREDICTIVE_BACK_TO_HOME,
)

internal data class HomeLaunchAnimationSettings(
    val enabled: Boolean = false,
    val backgroundEffect: Boolean = true,
    val tiltEnabled: Boolean = true,
    val curve: HomeLaunchCurveParameters = HomeLaunchCurveParameters(),
    val predictiveBackToHome: Boolean = false,
) {
    fun normalized() = copy(curve = curve.normalized())

    fun resetCurveParameters() = copy(curve = HomeLaunchCurveParameters())

    fun toNativeConfigPayload(displayWidth: Int = 0, displayHeight: Int = 0): String {
        val c = curve.normalized()
        val tiltFlag = if (tiltEnabled) 1 else 0
        val sysFlag = if (c.useSystemSpring) 1 else 0
        val base = "v2 $tiltFlag $sysFlag ${c.dampingPercent * 10} ${c.responseMs} ${c.tiltAngleTenths} ${c.tiltEnvelopePercent} ${c.cornerCompensationPercent} ${c.maxDurationMs} ${c.velocityBoostPercent}"
        return if (displayWidth > 0 && displayHeight > 0) "$base $displayWidth $displayHeight" else base
    }
}

internal fun readHomeLaunchAnimationSettings(preferences: SharedPreferences) = HomeLaunchAnimationSettings(
    enabled = preferences.getBoolean(KEY_HOME_IOS_LAUNCH_ANIMATION, false),
    backgroundEffect = preferences.getBoolean(KEY_HOME_IOS_LAUNCH_BG_EFFECT, true),
    tiltEnabled = preferences.getBoolean(KEY_HOME_IOS_LAUNCH_TILT, true),
    curve = HomeLaunchCurveParameters(
        useSystemSpring = preferences.getBoolean(KEY_HOME_LAUNCH_CURVE_USE_SYSTEM, false),
        dampingPercent = preferences.getInt(KEY_HOME_LAUNCH_CURVE_DAMPING, 82),
        responseMs = preferences.getInt(KEY_HOME_LAUNCH_CURVE_RESPONSE, 260),
        velocityBoostPercent = preferences.getInt(KEY_HOME_LAUNCH_CURVE_VELOCITY, 135),
        tiltAngleTenths = preferences.getInt(KEY_HOME_LAUNCH_CURVE_TILT_ANGLE, 65),
        tiltEnvelopePercent = preferences.getInt(KEY_HOME_LAUNCH_CURVE_TILT_ENVELOPE, 78),
        cornerCompensationPercent = preferences.getInt(KEY_HOME_LAUNCH_CURVE_CORNER_COMP, 120),
        maxDurationMs = preferences.getInt(KEY_HOME_LAUNCH_CURVE_MAX_DURATION, 460),
    ).normalized(),
    predictiveBackToHome = preferences.getBoolean(KEY_HOME_PREDICTIVE_BACK_TO_HOME, false),
)

internal class HomeLaunchAnimationSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings: HomeLaunchAnimationSettings get() = readHomeLaunchAnimationSettings(local)
    var presets: List<HomeLaunchCurvePreset> = HomeLaunchCurvePresetCodec.decodeLibrary(
        local.getString(KEY_HOME_LAUNCH_CURVE_PRESETS, "[]") ?: "[]",
    )
        private set
    var appliedPresetId: String? = local.getString(KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET, null)
        private set

    fun reload() {
        presets = HomeLaunchCurvePresetCodec.decodeLibrary(
            local.getString(KEY_HOME_LAUNCH_CURVE_PRESETS, "[]") ?: "[]",
        )
        appliedPresetId = local.getString(KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET, null)
    }

    fun observe(onChanged: (HomeLaunchAnimationSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in HOME_LAUNCH_PREF_KEYS) {
                reload()
                onChanged(settings)
            }
        }
        local.registerOnSharedPreferenceChangeListener(listener)
        reload()
        onChanged(settings)
        return { local.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncRemote(service: XposedService, stageNative: Boolean = true) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        val librarySource = if (local.contains(KEY_HOME_LAUNCH_CURVE_PRESETS)) local else remote
        presets = HomeLaunchCurvePresetCodec.decodeLibrary(
            librarySource.getString(KEY_HOME_LAUNCH_CURVE_PRESETS, "[]") ?: "[]",
        )
        appliedPresetId = local.getString(KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET, null)
        write(remote, settings)
        writePresets(local)
        writePresets(remote)
        writeAppliedPreset(remote, appliedPresetId)
        if (stageNative) {
            stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(local))
        }
    }

    fun update(service: XposedService?, value: HomeLaunchAnimationSettings) {
        val normalized = value.normalized()
        write(local, normalized)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, normalized) }
        stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(local))
    }

    fun update(service: XposedService?, transform: (HomeLaunchAnimationSettings) -> HomeLaunchAnimationSettings) {
        update(service, transform(settings))
    }

    fun applyPreset(service: XposedService?, preset: HomeLaunchCurvePreset): HomeLaunchAnimationSettings {
        val updated = settings.copy(curve = preset.params.normalized())
        update(service, updated)
        setAppliedPreset(service, preset.id)
        return updated
    }

    fun savePreset(service: XposedService?, preset: HomeLaunchCurvePreset) {
        reload()
        presets = (presets.filterNot { it.id == preset.id } + preset.copy(builtIn = false)).takeLast(100)
        writePresets(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::writePresets)
    }

    fun renamePreset(service: XposedService?, id: String, name: String) {
        reload()
        presets.firstOrNull { it.id == id }?.let {
            savePreset(service, it.copy(name = name.trim().take(40)))
        }
    }

    fun deletePreset(service: XposedService?, id: String) {
        reload()
        presets = presets.filterNot { it.id == id }
        writePresets(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::writePresets)
        if (appliedPresetId == id) setAppliedPreset(service, null)
    }

    fun setAppliedPreset(service: XposedService?, id: String?) {
        appliedPresetId = id
        writeAppliedPreset(local, id)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { writeAppliedPreset(it, id) }
    }

    private fun write(preferences: SharedPreferences, value: HomeLaunchAnimationSettings) {
        val c = value.curve.normalized()
        preferences.edit()
            .putBoolean(KEY_HOME_IOS_LAUNCH_ANIMATION, value.enabled)
            .putBoolean(KEY_HOME_IOS_LAUNCH_BG_EFFECT, value.backgroundEffect)
            .putBoolean(KEY_HOME_IOS_LAUNCH_TILT, value.tiltEnabled)
            .putBoolean(KEY_HOME_LAUNCH_CURVE_USE_SYSTEM, c.useSystemSpring)
            .putInt(KEY_HOME_LAUNCH_CURVE_DAMPING, c.dampingPercent)
            .putInt(KEY_HOME_LAUNCH_CURVE_RESPONSE, c.responseMs)
            .putInt(KEY_HOME_LAUNCH_CURVE_VELOCITY, c.velocityBoostPercent)
            .putInt(KEY_HOME_LAUNCH_CURVE_TILT_ANGLE, c.tiltAngleTenths)
            .putInt(KEY_HOME_LAUNCH_CURVE_TILT_ENVELOPE, c.tiltEnvelopePercent)
            .putInt(KEY_HOME_LAUNCH_CURVE_CORNER_COMP, c.cornerCompensationPercent)
            .putInt(KEY_HOME_LAUNCH_CURVE_MAX_DURATION, c.maxDurationMs)
            .putBoolean(KEY_HOME_PREDICTIVE_BACK_TO_HOME, value.predictiveBackToHome)
            .apply()
    }

    private fun writePresets(preferences: SharedPreferences) {
        preferences.edit()
            .putString(KEY_HOME_LAUNCH_CURVE_PRESETS, HomeLaunchCurvePresetCodec.encodeLibrary(presets))
            .apply()
    }

    private fun writeAppliedPreset(preferences: SharedPreferences, id: String?) {
        preferences.edit().apply {
            if (id == null) remove(KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET)
            else putString(KEY_HOME_LAUNCH_CURVE_APPLIED_PRESET, id)
        }.apply()
    }
}

internal fun completeHomeLaunchAnimationPreset(values: JSONObject) {
    fun putBool(key: String, default: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", default))
    }
    fun putInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    fun putStr(key: String, default: String) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "string").put("value", default))
    }
    putBool(KEY_HOME_IOS_LAUNCH_ANIMATION, false)
    putBool(KEY_HOME_IOS_LAUNCH_BG_EFFECT, true)
    putBool(KEY_HOME_IOS_LAUNCH_TILT, true)
    putBool(KEY_HOME_LAUNCH_CURVE_USE_SYSTEM, false)
    putInt(KEY_HOME_LAUNCH_CURVE_DAMPING, 82)
    putInt(KEY_HOME_LAUNCH_CURVE_RESPONSE, 260)
    putInt(KEY_HOME_LAUNCH_CURVE_VELOCITY, 135)
    putInt(KEY_HOME_LAUNCH_CURVE_TILT_ANGLE, 65)
    putInt(KEY_HOME_LAUNCH_CURVE_TILT_ENVELOPE, 78)
    putInt(KEY_HOME_LAUNCH_CURVE_CORNER_COMP, 120)
    putInt(KEY_HOME_LAUNCH_CURVE_MAX_DURATION, 460)
    putStr(KEY_HOME_LAUNCH_CURVE_PRESETS, "[]")
    putBool(KEY_HOME_PREDICTIVE_BACK_TO_HOME, false)
}

@Composable
internal fun HomeLaunchAnimationPreference(
    openParameters: () -> Unit = {},
    openPresets: () -> Unit = {},
    onChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeLaunchAnimationSettingsStore(context) }
    var settings by remember(store) { mutableStateOf(store.settings) }
    var customPresets by remember(store) { mutableStateOf(store.presets) }
    DisposableEffect(store) {
        val unsubscribe = store.observe {
            settings = it
            customPresets = store.presets
        }
        onDispose(unsubscribe)
    }
    fun update(value: HomeLaunchAnimationSettings) {
        store.update(service, value)
        settings = value
        onChanged()
    }
    val allPresets = remember(customPresets) { builtInHomeLaunchCurvePresets() + customPresets }
    val matchedPresetIndex = allPresets.indexOfFirst { settings.curve.matches(it.params) }
    val dropdownItems = remember(allPresets, matchedPresetIndex) {
        allPresets.map { it.localizedName() } + if (matchedPresetIndex < 0) listOf(tr("homeLaunchCurveCustom", "自定义曲线")) else emptyList()
    }
    val selectedIndex = if (matchedPresetIndex >= 0) matchedPresetIndex else dropdownItems.lastIndex
    InterfaceSwitchPreference(
        title = tr("homeLaunchMotionTitle", "自定义桌面启动动画"),
        summary = tr(
            "homeLaunchMotionSummary",
            "接管系统桌面应用打开与关闭的弹簧过渡曲线，支持模拟 iOS 动效、高级曲线调校与预设库",
        ),
        checked = settings.enabled,
        onCheckedChange = { update(settings.copy(enabled = it)) },
    )
    AnimatedVisibility(
        visible = settings.enabled,
        enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
        exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
    ) {
        Column {
            OverlayDropdownPreference(
                title = tr("homeLaunchCurvePresetTitle", "动画曲线预设"),
                items = dropdownItems,
                selectedIndex = selectedIndex.coerceAtLeast(0),
                onSelectedIndexChange = { index ->
                    allPresets.getOrNull(index)?.let { preset ->
                        settings = store.applyPreset(service, preset)
                        onChanged()
                    }
                },
            )
            InterfaceSwitchPreference(
                title = tr("homeLaunchTiltEffectTitle", "过渡中段动态微倾"),
                summary = tr(
                    "homeLaunchTiltEffectSummary",
                    "在图标与窗口相互展开的中段叠加自适应方向的轻微倾斜透视",
                ),
                checked = settings.tiltEnabled,
                onCheckedChange = { update(settings.copy(tiltEnabled = it)) },
            )
            SharedViewArrowPreference(
                title = tr("homeLaunchCurveAdvancedTitle", "动画曲线高级设置"),
                summary = tr("homeLaunchCurveAdvancedSummary", "精细调校弹簧阻尼、响应时长、起步速率、倾角与圆角补偿，并实时预览曲线"),
                onClick = openParameters,
            )
            SharedViewArrowPreference(
                title = tr("homeLaunchCurvePresetLibraryTitle", "动画曲线预设库"),
                summary = tr("homeLaunchCurvePresetLibrarySummary", "管理内置与自定义动画曲线预设，支持 JSON 与二维码导入导出"),
                onClick = openPresets,
            )
        }
    }
    InterfaceSwitchPreference(
        title = tr("homePredictiveBackToHomeTitle", "恢复安卓预测性返回桌面动画"),
        summary = tr(
            "homePredictiveBackToHomeSummary",
            "在系统框架接管侧滑返回桌面手势，补全缺失的动画执行器并恢复原生缩略预览与跟手过渡（需启用系统框架作用域并重启设备）",
        ),
        checked = settings.predictiveBackToHome,
        onCheckedChange = { update(settings.copy(predictiveBackToHome = it)) },
    )
}
