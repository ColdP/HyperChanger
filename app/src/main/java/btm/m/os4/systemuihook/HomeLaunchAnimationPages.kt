// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog as WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private fun evaluateLaunchSpring(
    tSec: Float,
    damping: Float,
    responseSec: Float,
    velocityBoost: Float,
): Float {
    if (tSec <= 0f) return 0f
    val d = damping.coerceIn(0.40f, 1.40f)
    val r = responseSec.coerceIn(0.14f, 0.80f)
    val omega0 = (2.0 * PI / r.toDouble())
    val v0 = (velocityBoost.coerceIn(0.50f, 2.20f) - 1f) * 0.25 * omega0
    val t = tSec.toDouble()
    val displacement = when {
        d < 0.999f -> {
            val omegaD = omega0 * sqrt(max(1.0 - d * d, 1e-5))
            val decay = exp(-d * omega0 * t)
            val c2 = (v0 - d * omega0) / omegaD
            decay * (-cos(omegaD * t) + c2 * sin(omegaD * t))
        }
        d <= 1.001f -> {
            val decay = exp(-omega0 * t)
            decay * (-1.0 + (v0 - omega0) * t)
        }
        else -> {
            val root = sqrt(max(d * d - 1.0, 1e-5))
            val r1 = -omega0 * (d - root)
            val r2 = -omega0 * (d + root)
            val c2 = (v0 + r1) / (r2 - r1)
            val c1 = -1.0 - c2
            c1 * exp(r1 * t) + c2 * exp(r2 * t)
        }
    }
    return (1.0 + displacement).toFloat().coerceIn(0f, 1.35f)
}

@Composable
private fun HomeLaunchCurvePreviewCard(
    settings: HomeLaunchAnimationSettings,
) {
    val curve = settings.curve.normalized()
    var replaySeed by remember { mutableIntStateOf(0) }
    var elapsedSec by remember { mutableFloatStateOf(0f) }
    val damping = if (curve.useSystemSpring) 0.94f else curve.dampingPercent / 100f
    val responseSec = if (curve.useSystemSpring) 0.34f else curve.responseMs / 1000f
    val velocityBoost = if (curve.useSystemSpring) 1.0f else curve.velocityBoostPercent / 100f
    val maxDurationSec = curve.maxDurationMs / 1000f

    LaunchedEffect(curve, settings.tiltEnabled, replaySeed) {
        elapsedSec = 0f
        var startNanos = -1L
        while (true) {
            val frame = withFrameNanos { it }
            if (startNanos < 0L) startNanos = frame
            val t = ((frame - startNanos) / 1_000_000_000.0).toFloat()
            if (t >= maxDurationSec) {
                elapsedSec = maxDurationSec
                break
            }
            elapsedSec = t
        }
    }

    val progress = if (elapsedSec >= maxDurationSec) 1f else evaluateLaunchSpring(elapsedSec, damping, responseSec, velocityBoost)
    val clampedP = progress.coerceIn(0f, 1f)
    val tiltDeg = if (settings.tiltEnabled && curve.tiltAngleTenths > 0) {
        val env = sin(PI * clampedP.toDouble().pow(curve.tiltEnvelopePercent / 100.0)).toFloat().coerceIn(0f, 1f)
        (curve.tiltAngleTenths / 10f) * env
    } else 0f

    val primary = MiuixTheme.colorScheme.primary
    val onSurface = MiuixTheme.colorScheme.onSurface
    val divider = MiuixTheme.colorScheme.dividerLine
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { replaySeed++ }
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    tr("homeLaunchCurvePreviewTitle", "实时曲线预览"),
                    style = MiuixTheme.textStyles.headline1,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    tr("homeLaunchCurvePreviewHint", "点击预览卡片重播弹簧过渡与中段微倾效果"),
                    style = MiuixTheme.textStyles.body2,
                    color = summaryColor,
                )
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .graphicsLayer {
                        val s = 0.55f + 0.45f * progress
                        scaleX = s
                        scaleY = s
                        cameraDistance = 6f * density
                        rotationX = -tiltDeg
                        rotationY = tiltDeg * 0.75f
                    }
                    .clip(RoundedCornerShape((16f - 5f * clampedP).coerceAtLeast(8f).dp))
                    .background(primary.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(primary),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(124.dp),
        ) {
            val padH = 8.dp.toPx()
            val padTop = 14.dp.toPx()
            val padBottom = 10.dp.toPx()
            val plotW = (size.width - padH * 2f).coerceAtLeast(1f)
            val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)
            val yMax = 1.50f
            fun yFor(v: Float): Float = padTop + plotH * (1f - (v / yMax))
            val targetY = yFor(1.0f)
            val zeroY = yFor(0.0f)

            drawLine(
                color = divider,
                start = Offset(padH, zeroY),
                end = Offset(padH + plotW, zeroY),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = onSurface.copy(alpha = 0.25f),
                start = Offset(padH, targetY),
                end = Offset(padH + plotW, targetY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
            )

            val path = Path()
            val samples = 72
            for (i in 0..samples) {
                val frac = i.toFloat() / samples.toFloat()
                val t = frac * maxDurationSec
                val v = evaluateLaunchSpring(t, damping, responseSec, velocityBoost)
                val x = padH + plotW * frac
                val y = yFor(v)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = primary,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            val dotFrac = (elapsedSec / maxDurationSec).coerceIn(0f, 1f)
            drawCircle(
                color = primary,
                radius = 5.dp.toPx(),
                center = Offset(padH + plotW * dotFrac, yFor(progress)),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (curve.useSystemSpring) {
                tr("homeLaunchCurvePreviewSystemTag", "当前弹簧来源：跟随系统参数 · 最长 %d ms").format(curve.maxDurationMs)
            } else {
                tr("homeLaunchCurvePreviewValues", "阻尼 %.2f · 响应 %d ms · 起步 %d%% · 倾角 %.1f°").format(
                    Locale.US,
                    damping,
                    curve.responseMs,
                    curve.velocityBoostPercent,
                    if (settings.tiltEnabled) curve.tiltAngleTenths / 10f else 0f,
                )
            },
            style = MiuixTheme.textStyles.body2,
            color = summaryColor,
        )
    }
}

@Composable
internal fun HomeLaunchAnimationParametersPage(openPresets: () -> Unit, back: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showResetConfirmation by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeLaunchAnimationSettingsStore(context) }
    var value by remember { mutableStateOf(store.settings) }
    DisposableEffect(store) {
        val unsubscribe = store.observe { value = it }
        onDispose(unsubscribe)
    }
    LaunchedEffect(service) {
        store.reload()
        service?.let(store::syncRemote)
        value = store.settings
    }
    val updateSettings: ((HomeLaunchAnimationSettings) -> HomeLaunchAnimationSettings) -> Unit = { transform ->
        store.update(service, transform)
        value = store.settings
    }
    val curve = value.curve.normalized()
    var tiltTenthsSlider by remember(curve.tiltAngleTenths) { mutableFloatStateOf(curve.tiltAngleTenths.toFloat()) }

    AppPage(
        tr("homeLaunchCurveAdvancedTitle", "动画曲线高级设置"),
        back,
        restartScopes = setOf(ScopeApplication.DESKTOP),
        header = {
            SoftGlassHeaderTabs(
                listOf(
                    tr("homeLaunchCurveTabSpring", "弹簧曲线"),
                    tr("homeLaunchCurveTabTilt", "倾角与形态"),
                ),
                tab,
                { tab = it },
            )
        },
    ) { padding, scroll ->
        AppList(padding, scroll, 28) {
            item {
                Group(tr("homeLaunchCurvePresetLibraryTitle", "动画曲线预设库")) {
                    SharedViewArrowPreference(
                        title = tr("homeLaunchCurvePresetLibraryTitle", "动画曲线预设库"),
                        onClick = openPresets,
                    )
                    SharedViewArrowPreference(
                        title = tr("homeLaunchCurveResetTitle", "恢复默认动画曲线"),
                        onClick = { showResetConfirmation = true },
                    )
                }
            }
            item {
                Group(tr("homeLaunchCurvePreviewGroup", "曲线响应预览")) {
                    HomeLaunchCurvePreviewCard(value)
                }
            }
            if (tab == 0) {
                item {
                    Group(tr("homeLaunchCurveSpringGroup", "弹簧物理参数")) {
                        InterfaceSwitchPreference(
                            title = tr("homeLaunchCurveUseSystemTitle", "跟随系统弹簧曲线"),
                            summary = tr(
                                "homeLaunchCurveUseSystemSummary",
                                "开启后沿用系统桌面下发的阻尼与响应时长，仅保留微倾与圆角补偿；关闭后使用下方自定义弹簧参数",
                            ),
                            checked = curve.useSystemSpring,
                            onCheckedChange = { checked ->
                                updateSettings { it.copy(curve = it.curve.copy(useSystemSpring = checked)) }
                            },
                        )
                        Text(
                            tr(
                                "homeLaunchCurveSpringHint",
                                "阻尼低于 100% 时呈现弹簧微过冲（iOS 常用 82%~90%），高于 100% 则更沉稳无回弹；响应时长越小过渡越干脆。点击滑块数值可精确输入或恢复默认。",
                            ),
                            modifier = Modifier.padding(16.dp),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        ParameterIntSlide(
                            title = tr("homeLaunchCurveDampingTitle", "弹簧阻尼比"),
                            value = curve.dampingPercent,
                            range = 40..140,
                            suffix = "%",
                            defaultValue = 82,
                            enabled = !curve.useSystemSpring,
                        ) { n ->
                            updateSettings { it.copy(curve = it.curve.copy(dampingPercent = n)) }
                        }
                        ParameterIntSlide(
                            title = tr("homeLaunchCurveResponseTitle", "弹簧响应时长"),
                            value = curve.responseMs,
                            range = 140..800,
                            suffix = " ms",
                            defaultValue = 280,
                            enabled = !curve.useSystemSpring,
                        ) { n ->
                            updateSettings { it.copy(curve = it.curve.copy(responseMs = n)) }
                        }
                        ParameterIntSlide(
                            title = tr("homeLaunchCurveVelocityTitle", "起步速率增益"),
                            value = curve.velocityBoostPercent,
                            range = 50..220,
                            suffix = "%",
                            defaultValue = 120,
                            enabled = !curve.useSystemSpring,
                        ) { n ->
                            updateSettings { it.copy(curve = it.curve.copy(velocityBoostPercent = n)) }
                        }
                        ParameterIntSlide(
                            title = tr("homeLaunchCurveMaxDurationTitle", "最长结算时长"),
                            value = curve.maxDurationMs,
                            range = 240..1400,
                            suffix = " ms",
                            defaultValue = 500,
                        ) { n ->
                            updateSettings { it.copy(curve = it.curve.copy(maxDurationMs = n)) }
                        }
                    }
                }
            } else {
                item {
                    Group(tr("homeLaunchCurveTiltGroup", "倾角与圆角过渡")) {
                        InterfaceSwitchPreference(
                            title = tr("homeLaunchTiltEffectTitle", "过渡中段动态微倾"),
                            summary = tr(
                                "homeLaunchTiltEffectSummary",
                                "在图标与窗口相互展开的中段叠加自适应方向的轻微倾斜透视",
                            ),
                            checked = value.tiltEnabled,
                            onCheckedChange = { checked ->
                                updateSettings { it.copy(tiltEnabled = checked) }
                            },
                        )
                        Text(
                            tr(
                                "homeLaunchCurveTiltHint",
                                "最大倾角决定飞行中段倾斜幅度，峰值时机越小越早达到最大倾斜。圆角补偿为 100% 时按缩放比例等比还原系统圆角。",
                            ),
                            modifier = Modifier.padding(16.dp),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        EditableSliderPreference(
                            title = tr("homeLaunchCurveTiltAngleTitle", "最大倾斜角度"),
                            value = tiltTenthsSlider,
                            valueText = String.format(Locale.US, "%.1f°", tiltTenthsSlider.roundToInt() / 10f),
                            valueRange = 0f..300f,
                            steps = 299,
                            defaultValue = 65f,
                            enabled = value.tiltEnabled,
                            onValueChange = { tiltTenthsSlider = it },
                            onValueChangeFinished = {
                                val next = tiltTenthsSlider.roundToInt().coerceIn(0, 300)
                                updateSettings { it.copy(curve = it.curve.copy(tiltAngleTenths = next)) }
                            },
                        )
                        ParameterIntSlide(
                            title = tr("homeLaunchCurveTiltEnvelopeTitle", "倾角峰值时机"),
                            value = curve.tiltEnvelopePercent,
                            range = 30..200,
                            suffix = "%",
                            defaultValue = 78,
                            enabled = value.tiltEnabled,
                        ) { n ->
                            updateSettings { it.copy(curve = it.curve.copy(tiltEnvelopePercent = n)) }
                        }
                        ParameterIntSlide(
                            title = tr("homeLaunchCurveCornerCompTitle", "过渡圆角补偿"),
                            value = curve.cornerCompensationPercent,
                            range = 20..250,
                            suffix = "%",
                            defaultValue = 120,
                        ) { n ->
                            updateSettings { it.copy(curve = it.curve.copy(cornerCompensationPercent = n)) }
                        }
                    }
                }
            }
        }
    }

    WindowDialog(
        show = showResetConfirmation,
        title = tr("homeLaunchCurveResetTitle", "恢复默认动画曲线"),
        summary = tr("homeLaunchCurveResetConfirm", "确定将桌面启动动画的弹簧曲线与倾角参数恢复为默认 iOS 灵动弹簧配置吗？"),
        titleTextAlign = TextAlign.Left,
        summaryTextAlign = TextAlign.Left,
        onDismissRequest = { showResetConfirmation = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton(
                onClick = { showResetConfirmation = false },
                modifier = Modifier.weight(1f),
            ) { Text(tr("取消", "取消")) }
            GlassDialogButton(
                onClick = {
                    showResetConfirmation = false
                    updateSettings { it.resetCurveParameters() }
                    store.setAppliedPreset(service, PRESET_ID_IOS26_BETA6)
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(tr("确认", "确认")) }
        }
    }
}

@Composable
internal fun HomeLaunchAnimationPresetsPage(back: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeLaunchAnimationSettingsStore(context) }
    var presets by remember { mutableStateOf(store.presets) }
    var showSave by remember { mutableStateOf(false) }
    var saveAs by remember { mutableStateOf(false) }
    var showNewPresetConfirmation by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<HomeLaunchCurvePreset?>(null) }
    var deleteConfirmation by remember { mutableStateOf<HomeLaunchCurvePreset?>(null) }
    var export by remember { mutableStateOf<HomeLaunchCurvePreset?>(null) }
    var currentSettings by remember { mutableStateOf(store.settings) }
    var appliedPresetId by remember { mutableStateOf<String?>(null) }
    var pendingJson by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf<QrShareRequest?>(null) }
    var pendingQr by remember { mutableStateOf<QrShareRequest?>(null) }
    val coroutine = rememberCoroutineScope()
    fun toast(key: String) { Toast.makeText(context, tr(key, key), Toast.LENGTH_SHORT).show() }

    LaunchedEffect(service) {
        store.reload()
        service?.let(store::syncRemote)
        presets = store.presets
        currentSettings = store.settings
        appliedPresetId = store.appliedPresetId ?: (builtInHomeLaunchCurvePresets() + presets).firstOrNull {
            currentSettings.curve.matches(it.params)
        }?.id
    }
    DisposableEffect(store) {
        val preferences = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != KEY_HOME_LAUNCH_CURVE_PRESETS) {
                store.reload()
                currentSettings = store.settings
                appliedPresetId = store.appliedPresetId ?: appliedPresetId
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun applyPreset(preset: HomeLaunchCurvePreset) {
        store.reload()
        currentSettings = store.applyPreset(service, preset)
        appliedPresetId = preset.id
        toast("预设已应用")
    }

    fun hasUnsavedPresetChanges(): Boolean {
        val baseline = (builtInHomeLaunchCurvePresets() + presets).firstOrNull { it.id == appliedPresetId }?.params
            ?: return false
        return !currentSettings.curve.matches(baseline)
    }

    fun resetAndOpenNewPreset() {
        store.update(service) { it.resetCurveParameters() }
        currentSettings = store.settings
        appliedPresetId = null
        store.setAppliedPreset(service, null)
        saveAs = false
        showSave = true
    }

    fun beginNewPreset() {
        if (hasUnsavedPresetChanges()) {
            showNewPresetConfirmation = true
            return
        }
        resetAndOpenNewPreset()
    }

    fun importPayload(payload: String) {
        runCatching { HomeLaunchCurvePresetCodec.decode(payload) }.onSuccess { preset ->
            store.reload()
            store.savePreset(service, preset)
            presets = store.presets
            applyPreset(preset)
            toast("预设已导入")
        }.onFailure { toast("导入失败") }
    }

    val jsonImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) coroutine.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        val buffer = CharArray(HomeLaunchCurvePresetCodec.MAX_PAYLOAD_LENGTH + 1)
                        var length = 0
                        while (length < buffer.size) {
                            val count = it.read(buffer, length, buffer.size - length)
                            if (count < 0) break
                            length += count
                        }
                        require(length <= HomeLaunchCurvePresetCodec.MAX_PAYLOAD_LENGTH)
                        String(buffer, 0, length)
                    } ?: error("Missing input")
                }
            }.onSuccess(::importPayload).onFailure { toast("导入失败") }
        }
    }

    val qrImport = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) coroutine.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    require(bounds.outWidth > 0 && bounds.outHeight > 0)
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = 1
                        while (bounds.outWidth / inSampleSize > 2048 || bounds.outHeight / inSampleSize > 2048) inSampleSize *= 2
                    }
                    val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: error("Missing image")
                    try { readPresetQrCode(bitmap) } finally { bitmap.recycle() }
                }
            }.onSuccess(::importPayload).onFailure { toast("导入失败") }
        }
    }

    val jsonExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val payload = pendingJson
        pendingJson = null
        if (uri != null && payload != null) coroutine.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(payload) } ?: error("Missing output")
                }
            }.onSuccess { toast("预设已导出") }.onFailure { toast("导出失败") }
        }
    }

    val qrExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val request = pendingQr
        pendingQr = null
        if (uri != null && request != null) coroutine.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bitmap = createPresetQrCode(request.payload)
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } ?: error("Missing output")
                    } finally { bitmap.recycle() }
                }
            }.onSuccess { toast("预设已导出") }.onFailure { toast("导出失败") }
        }
    }

    fun display(preset: HomeLaunchCurvePreset): ShadePreset = ShadePreset(
        preset.localizedName(),
        HomeLaunchCurvePresetCodec.encode(preset),
        preset.builtIn,
    )

    AppPage(
        tr("homeLaunchCurvePresetLibraryTitle", "动画曲线预设库"),
        back,
        restartScopes = setOf(ScopeApplication.DESKTOP),
    ) { padding, scroll ->
        AppList(padding, scroll, 28) {
            item {
                Group(tr("homeLaunchCurvePresetLibraryTitle", "动画曲线预设库")) {
                    Text(
                        tr(
                            "homeLaunchCurvePresetHint",
                            "预设同时包含弹簧物理、倾角与圆角补偿参数，应用时不会更改总开关。点击或长按预设可保存、另存为、使用、导出或删除。",
                        ),
                        modifier = Modifier.padding(16.dp),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    SharedViewArrowPreference(title = tr("新建预设", "新建预设"), onClick = ::beginNewPreset)
                    SharedViewArrowPreference(title = tr("导入预设", "导入预设"), onClick = { showImport = true })
                }
            }
            item {
                Group(tr("内置预设", "内置预设")) {
                    builtInHomeLaunchCurvePresets().forEach { preset ->
                        val applied = appliedPresetId == preset.id
                        PresetRow(
                            display(preset),
                            applied = applied,
                            modified = applied && !currentSettings.curve.matches(preset.params),
                            onUse = { applyPreset(preset) },
                            onClick = { selected = preset },
                            onLongPress = { selected = preset },
                        )
                    }
                }
            }
            item {
                Group(tr("用户预设", "用户预设")) {
                    if (presets.isEmpty()) {
                        Text(
                            tr("暂无保存的用户预设", "暂无保存的用户预设"),
                            modifier = Modifier.padding(16.dp),
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                    presets.forEach { preset ->
                        val applied = appliedPresetId == preset.id
                        PresetRow(
                            display(preset),
                            applied = applied,
                            modified = applied && !currentSettings.curve.matches(preset.params),
                            onUse = { applyPreset(preset) },
                            onClick = { selected = preset },
                            onLongPress = { selected = preset },
                        )
                    }
                }
            }
        }
    }

    SavePresetDialog(showSave, { showSave = false }, titleKey = if (saveAs) "另存为" else "新建预设") { name ->
        store.reload()
        val preset = HomeLaunchCurvePreset(name.trim(), currentSettings.curve.normalized())
        store.savePreset(service, preset)
        presets = store.presets
        appliedPresetId = preset.id
        store.setAppliedPreset(service, preset.id)
        showSave = false
        saveAs = false
        toast("预设已保存")
    }

    ImportPresetDialog(
        showImport,
        { showImport = false },
        { showImport = false; jsonImport.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
        { showImport = false; qrImport.launch("image/*") },
    )

    NewPresetConfirmationDialog(
        show = showNewPresetConfirmation,
        onDismiss = { showNewPresetConfirmation = false },
        onConfirm = {
            showNewPresetConfirmation = false
            resetAndOpenNewPreset()
        },
    )

    selected?.let { preset ->
        SoftGlassPresetActionDialog(
            preset = display(preset),
            canSave = !preset.builtIn && !currentSettings.curve.matches(preset.params),
            onDismiss = { selected = null },
            onSave = {
                if (!preset.builtIn) {
                    val updated = preset.copy(params = currentSettings.curve.normalized(), builtIn = false)
                    store.savePreset(service, updated)
                    presets = store.presets
                    appliedPresetId = updated.id
                    store.setAppliedPreset(service, updated.id)
                    selected = null
                    toast("预设已保存")
                }
            },
            onSaveAs = { selected = null; saveAs = true; showSave = true },
            onUse = { applyPreset(preset); selected = null },
            onExport = { selected = null; export = preset },
            onDelete = { selected = null; deleteConfirmation = preset },
            editableName = !preset.builtIn,
            onRename = { name ->
                if (!preset.builtIn && name.isNotBlank()) {
                    store.renamePreset(service, preset.id, name)
                    presets = store.presets
                    selected = presets.firstOrNull { it.id == preset.id }
                }
            },
        )
    }

    deleteConfirmation?.let { preset ->
        PresetDeleteConfirmationDialog(
            name = display(preset).name,
            onDismiss = { deleteConfirmation = null },
            onConfirm = {
                store.deletePreset(service, preset.id)
                presets = store.presets
                if (appliedPresetId == preset.id) appliedPresetId = null
                deleteConfirmation = null
            },
        )
    }

    export?.let { preset ->
        ExportPresetDialog(
            true,
            display(preset),
            { export = null },
            {
                pendingJson = HomeLaunchCurvePresetCodec.encode(preset)
                export = null
                jsonExport.launch("HyperChanger-launch-curve-preset.json")
            },
            {
                qr = QrShareRequest(display(preset).name, HomeLaunchCurvePresetCodec.encode(preset))
                export = null
            },
        )
    }

    qr?.let { request ->
        QrShareDialog(
            request,
            { qr = null },
            {
                pendingQr = request
                qrExport.launch("HyperChanger-launch-curve-preset.png")
            },
        )
    }
}
