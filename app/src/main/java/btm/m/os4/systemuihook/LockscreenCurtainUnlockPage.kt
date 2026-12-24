// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt

@Composable
internal fun LockscreenCurtainUnlockPage(back: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val changed = LocalNotificationSettingsChanged.current
    val store = remember(context) { LockscreenCurtainUnlockSettingsStore(context) }
    var state by remember { mutableStateOf(store.settings) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showResetConfirmation by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(service) {
        service?.let {
            store.syncRemote(it)
            state = store.settings
        }
    }

    fun update(transform: (LockscreenCurtainUnlockSettings) -> LockscreenCurtainUnlockSettings) {
        store.update(service, transform)
        state = store.settings
        changed()
    }

    AppPage(
        tr("lockscreenCurtainUnlockTitle", "锁屏上滑退场动效"),
        back,
        restartScopes = setOf(ScopeApplication.SYSTEM_UI),
        header = {
            AnimatedVisibility(
                visible = state.enabled,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                SoftGlassHeaderTabs(
                    tabs = listOf(
                        tr("lockscreenCurtainUnlockTabPhysics", "物理手势"),
                        tr("lockscreenCurtainUnlockTabSurface", "过渡材质"),
                        tr("lockscreenCurtainUnlockTabHandoff", "画面衔接"),
                    ),
                    selected = tab,
                    onSelected = { tab = it },
                )
            }
        },
    ) { padding, scroll ->
        AppList(padding, scroll, 28) {
            item {
                Group(tr("lockscreenCurtainUnlockTitle", "锁屏上滑退场动效")) {
                    SwitchPreference(
                        title = tr("lockscreenCurtainUnlockTitle", "锁屏上滑退场动效"),
                        summary = tr(
                            "lockscreenCurtainUnlockSummary",
                            "重构锁屏上滑退场物理手势，以圆角过渡层承接锁屏元素并平滑衔接到桌面或应用",
                        ),
                        checked = state.enabled,
                        onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } },
                    )
                }
            }
            if (state.enabled && tab == 0) {
                item {
                    Group(tr("lockscreenCurtainGroupDrag", "跟手轨迹")) {
                        ParameterIntSlide(
                            title = tr("lockscreenCurtainLiftRatio", "上滑跟手行程"),
                            value = (state.liftRatio * 100f).roundToInt(),
                            range = 20..100,
                            suffix = "%",
                            defaultValue = 62,
                        ) { value -> update { it.copy(liftRatio = value / 100f) } }

                        ParameterIntSlide(
                            title = tr("lockscreenCurtainDragCurve", "非线性阻尼强度"),
                            value = state.dragCurvePercent,
                            range = LOCKSCREEN_CURTAIN_DRAG_CURVE_MIN..LOCKSCREEN_CURTAIN_DRAG_CURVE_MAX,
                            suffix = "%",
                            defaultValue = LOCKSCREEN_CURTAIN_DRAG_CURVE_DEFAULT,
                        ) { value -> update { it.copy(dragCurvePercent = value) } }
                    }
                }
                item {
                    Group(tr("lockscreenCurtainGroupSpring", "脱手弹簧曲线")) {
                        ParameterIntSlide(
                            title = tr("lockscreenCurtainDuration", "脱手退场耗时"),
                            value = state.durationMs,
                            range = LOCKSCREEN_CURTAIN_DURATION_MIN_MS..LOCKSCREEN_CURTAIN_DURATION_MAX_MS,
                            suffix = " ms",
                            defaultValue = LOCKSCREEN_CURTAIN_DURATION_DEFAULT_MS,
                        ) { value -> update { it.copy(durationMs = value) } }

                        ParameterFloatSlide(
                            title = tr("lockscreenCurtainEasing", "末段减速阻尼"),
                            value = state.easingStrength,
                            range = LOCKSCREEN_CURTAIN_EASING_MIN..LOCKSCREEN_CURTAIN_EASING_MAX,
                            defaultValue = LOCKSCREEN_CURTAIN_EASING_DEFAULT,
                        ) { value -> update { it.copy(easingStrength = value) } }

                        ParameterFloatSlide(
                            title = tr("lockscreenCurtainVelocityBoost", "初速度惯性增益"),
                            value = state.velocityBoost,
                            range = LOCKSCREEN_CURTAIN_VELOCITY_BOOST_MIN..LOCKSCREEN_CURTAIN_VELOCITY_BOOST_MAX,
                            defaultValue = LOCKSCREEN_CURTAIN_VELOCITY_BOOST_DEFAULT,
                        ) { value -> update { it.copy(velocityBoost = value) } }

                        ParameterFloatSlide(
                            title = tr("lockscreenCurtainReturnSpeed", "取消回弹刚度"),
                            value = state.returnSpeed,
                            range = LOCKSCREEN_CURTAIN_RETURN_SPEED_MIN..LOCKSCREEN_CURTAIN_RETURN_SPEED_MAX,
                            defaultValue = LOCKSCREEN_CURTAIN_RETURN_SPEED_DEFAULT,
                        ) { value -> update { it.copy(returnSpeed = value) } }
                    }
                }
            }
            if (state.enabled && tab == 1) {
                item {
                    Group(tr("lockscreenCurtainGroupLayerStyle", "材质与光学")) {
                        OverlayDropdownPreference(
                            title = tr("lockscreenCurtainMaterial", "过渡层形态"),
                            items = listOf(
                                tr("lockscreenCurtainMaterialBlur", "背景模糊"),
                                tr("lockscreenCurtainMaterialGlass", "柔光玻璃"),
                                tr("lockscreenCurtainMaterialVeil", "纯净蒙层"),
                            ),
                            selectedIndex = state.materialMode,
                            onSelectedIndexChange = { value ->
                                update { current ->
                                    val bumpedTint = if (value == LOCKSCREEN_CURTAIN_MATERIAL_VEIL && current.tintAlphaPercent == 0) {
                                        35
                                    } else {
                                        current.tintAlphaPercent
                                    }
                                    current.copy(materialMode = value, tintAlphaPercent = bumpedTint)
                                }
                            },
                        )

                        ParameterFloatSlide(
                            title = tr("lockscreenCurtainFadeSpeed", "过渡层显影速率"),
                            value = state.fadeSpeed,
                            range = LOCKSCREEN_CURTAIN_FADE_SPEED_MIN..LOCKSCREEN_CURTAIN_FADE_SPEED_MAX,
                            defaultValue = LOCKSCREEN_CURTAIN_FADE_SPEED_DEFAULT,
                        ) { value -> update { it.copy(fadeSpeed = value) } }

                        AnimatedVisibility(
                            visible = state.materialMode == LOCKSCREEN_CURTAIN_MATERIAL_BLUR,
                            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                            exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
                        ) {
                            Column {
                                ParameterIntSlide(
                                    title = tr("lockscreenCurtainBlurRadius", "背景模糊强度"),
                                    value = state.blurRadius,
                                    range = LOCKSCREEN_CURTAIN_BLUR_RADIUS_MIN..LOCKSCREEN_CURTAIN_BLUR_RADIUS_MAX,
                                    defaultValue = LOCKSCREEN_CURTAIN_BLUR_RADIUS_DEFAULT,
                                ) { value -> update { it.copy(blurRadius = value) } }
                            }
                        }

                        AnimatedVisibility(
                            visible = state.materialMode == LOCKSCREEN_CURTAIN_MATERIAL_GLASS,
                            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                            exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
                        ) {
                            Column {
                                ParameterIntSlide(
                                    title = tr("lockscreenCurtainGlassBlurRadius", "玻璃折射模糊"),
                                    value = state.glassBlurRadius,
                                    range = LOCKSCREEN_CURTAIN_GLASS_BLUR_MIN..LOCKSCREEN_CURTAIN_GLASS_BLUR_MAX,
                                    defaultValue = LOCKSCREEN_CURTAIN_GLASS_BLUR_DEFAULT,
                                ) { value -> update { it.copy(glassBlurRadius = value) } }
                            }
                        }
                    }
                }
                item {
                    Group(tr("lockscreenCurtainGroupTintShape", "色调与几何")) {
                        OverlayDropdownPreference(
                            title = tr("lockscreenCurtainTintTone", "过渡层色调"),
                            items = listOf(
                                tr("lockscreenCurtainTintAuto", "跟随深浅色"),
                                tr("lockscreenCurtainTintDark", "深邃暗色"),
                                tr("lockscreenCurtainTintLight", "通透浅色"),
                            ),
                            selectedIndex = state.tintTone,
                            onSelectedIndexChange = { value -> update { it.copy(tintTone = value) } },
                        )

                        ParameterIntSlide(
                            title = tr("lockscreenCurtainTintAlpha", "过渡层着色浓度"),
                            value = state.tintAlphaPercent,
                            range = LOCKSCREEN_CURTAIN_TINT_ALPHA_MIN..LOCKSCREEN_CURTAIN_TINT_ALPHA_MAX,
                            suffix = "%",
                            defaultValue = LOCKSCREEN_CURTAIN_TINT_ALPHA_DEFAULT,
                        ) { value -> update { it.copy(tintAlphaPercent = value) } }

                        ParameterIntSlide(
                            title = tr("lockscreenCurtainCornerScale", "圆角曲率缩放"),
                            value = state.cornerScalePercent,
                            range = LOCKSCREEN_CURTAIN_CORNER_SCALE_MIN..LOCKSCREEN_CURTAIN_CORNER_SCALE_MAX,
                            suffix = "%",
                            defaultValue = LOCKSCREEN_CURTAIN_CORNER_SCALE_DEFAULT,
                        ) { value -> update { it.copy(cornerScalePercent = value) } }
                    }
                }
            }
            if (state.enabled && tab == 2) {
                item {
                    Group(tr("lockscreenCurtainGroupBackdrop", "底层暗幕与显影")) {
                        ParameterIntSlide(
                            title = tr("lockscreenCurtainWallpaperDim", "底层暗幕浓度"),
                            value = (state.wallpaperDim * 100f).roundToInt(),
                            range = 0..100,
                            suffix = "%",
                            defaultValue = 30,
                        ) { value -> update { it.copy(wallpaperDim = value / 100f) } }

                        ParameterIntSlide(
                            title = tr("lockscreenCurtainDimFadeStart", "暗幕退散起点"),
                            value = state.dimFadeStartPercent,
                            range = LOCKSCREEN_CURTAIN_DIM_FADE_START_MIN..LOCKSCREEN_CURTAIN_DIM_FADE_START_MAX,
                            suffix = "%",
                            defaultValue = LOCKSCREEN_CURTAIN_DIM_FADE_START_DEFAULT,
                        ) { value -> update { it.copy(dimFadeStartPercent = value) } }

                        OverlayDropdownPreference(
                            title = tr("lockscreenCurtainSurfaceCurve", "底层画面显影曲线"),
                            items = listOf(
                                tr("lockscreenCurtainSurfaceLinear", "线性跟随"),
                                tr("lockscreenCurtainSurfaceSmooth", "柔和缓入"),
                                tr("lockscreenCurtainSurfaceDelayed", "后段浮现"),
                            ),
                            selectedIndex = state.surfaceRevealCurve,
                            onSelectedIndexChange = { value -> update { it.copy(surfaceRevealCurve = value) } },
                        )

                        ParameterIntSlide(
                            title = tr("lockscreenCurtainDepthFade", "景深前景淡出区间"),
                            value = state.depthFadePercent,
                            range = LOCKSCREEN_CURTAIN_DEPTH_FADE_MIN..LOCKSCREEN_CURTAIN_DEPTH_FADE_MAX,
                            suffix = "%",
                            defaultValue = LOCKSCREEN_CURTAIN_DEPTH_FADE_DEFAULT,
                        ) { value -> update { it.copy(depthFadePercent = value) } }
                    }
                }
                item {
                    Group(tr("lockscreenCurtainGroupBehavior", "元素协同与反馈")) {
                        SwitchPreference(
                            title = tr("lockscreenCurtainSyncNotifs", "锁屏通知同步上移"),
                            summary = tr(
                                "lockscreenCurtainSyncNotifsSummary",
                                "关闭后通知保持原位，仅锁屏时钟与底栏随过渡层上滑",
                            ),
                            checked = state.syncNotificationsLift,
                            onCheckedChange = { checked -> update { it.copy(syncNotificationsLift = checked) } },
                        )

                        SwitchPreference(
                            title = tr("lockscreenCurtainHoldClock", "过渡期锁定大时钟姿态"),
                            summary = tr(
                                "lockscreenCurtainHoldClockSummary",
                                "抑制系统默认的时钟缩放位移，让时钟随过渡层平稳抬升",
                            ),
                            checked = state.holdClockPose,
                            onCheckedChange = { checked -> update { it.copy(holdClockPose = checked) } },
                        )

                        SwitchPreference(
                            title = tr("lockscreenCurtainEarlySound", "脱手即播解锁音效"),
                            summary = tr(
                                "lockscreenCurtainEarlySoundSummary",
                                "在松手触发退场时立即反馈音效，减少视觉与听觉延迟",
                            ),
                            checked = state.earlyUnlockSound,
                            onCheckedChange = { checked -> update { it.copy(earlyUnlockSound = checked) } },
                        )
                    }
                }
            }
            if (state.enabled) {
                item {
                    Group(tr("lockscreenCurtainResetTitle", "恢复默认参数")) {
                        SharedViewArrowPreference(
                            title = tr("lockscreenCurtainResetTitle", "恢复默认参数"),
                            onClick = { showResetConfirmation = true },
                        )
                    }
                }
            }
        }
    }

    WindowDialog(
        show = showResetConfirmation,
        title = tr("lockscreenCurtainResetTitle", "恢复默认参数"),
        summary = tr(
            "lockscreenCurtainResetSummary",
            "将锁屏上滑退场动效的所有物理曲线、过渡材质与画面衔接参数恢复为默认推荐值，不会关闭功能开关。",
        ),
        titleTextAlign = TextAlign.Left,
        summaryTextAlign = TextAlign.Left,
        onDismissRequest = { showResetConfirmation = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton({ showResetConfirmation = false }, Modifier.weight(1f)) {
                Text(tr("取消", "取消"))
            }
            GlassDialogButton(
                onClick = {
                    showResetConfirmation = false
                    update { it.resetParameters() }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(tr("确定", "确定"))
            }
        }
    }
}
