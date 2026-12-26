// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun airDropChannelLabel(mode: AirDropChannelMode): String = when (mode) {
    AirDropChannelMode.AUTO -> tr("airdrop_channel_auto", "自动选择")
    AirDropChannelMode.XIAOMI_XOS -> tr("airdrop_channel_xiaomi_xos", "小米互传 XOS")
    AirDropChannelMode.GOOGLE_QUICK_SHARE -> tr("airdrop_channel_quick_share", "Google Quick Share")
}

private fun readinessLabel(tier: AirDropReadinessTier): String = when (tier) {
    AirDropReadinessTier.RADIO_ACTIVE -> tr("airdrop_tier_radio_active", "无线电已就绪（xos0 在线）")
    AirDropReadinessTier.COMPANION_READY -> tr("airdrop_tier_companion_ready", "配套模块就绪（待启动会话）")
    AirDropReadinessTier.QUICK_SHARE_READY -> tr("airdrop_tier_quick_share_ready", "Quick Share 扩展就绪")
    AirDropReadinessTier.UI_ONLY -> tr("airdrop_tier_ui_only", "仅入口解锁（缺少无线后端）")
    AirDropReadinessTier.INACTIVE -> tr("airdrop_tier_inactive", "未启用")
}

@Composable
internal fun AirDropSettingsPage(
    airDropSettings: AirDropSettings,
    updateAirDrop: (((AirDropSettings) -> AirDropSettings) -> Unit),
    back: () -> Unit,
) = AppPage(
    tr("airdrop_page_title", "隔空投送"),
    back,
    restartScopes = setOf(ScopeApplication.AIRDROP, ScopeApplication.GOOGLE_PLAY_SERVICES),
) { padding, scroll ->
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<AirDropEnvironmentStatus?>(null) }

    LaunchedEffect(refreshTick, airDropSettings.forceEnable, airDropSettings.channelMode) {
        status = withContext(Dispatchers.IO) {
            probeAirDropEnvironment(context.applicationContext, airDropSettings)
        }
    }

    AppList(padding, scroll, 28) {
        item {
            SmallTitle(
                tr("airdrop_status_section", "运行环境状态"),
                insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
            )
            Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val current = status
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = current?.let { readinessLabel(it.readiness) }
                                    ?: tr("airdrop_status_probing", "正在检测…"),
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (current != null) {
                                Text(
                                    text = "${current.device} / API ${current.sdkInt} / ${current.kernelRelease}",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                        TextButton(
                            text = tr("airdrop_status_refresh", "刷新"),
                            onClick = { refreshTick++ },
                        )
                    }
                    if (current != null) {
                        StatusLine(
                            tr("airdrop_status_platform", "配套模块平台"),
                            if (current.platformSupported) tr("airdrop_val_supported", "兼容")
                            else tr("airdrop_val_unsupported", "未匹配"),
                        )
                        StatusLine(
                            tr("airdrop_status_companion", "配套 KernelSU 模块"),
                            when {
                                current.companionInstalled && !current.radioStatus.isNullOrBlank() ->
                                    "${tr("airdrop_val_ready", "已就绪")} (${current.radioStatus})"
                                current.companionInstalled -> tr("airdrop_val_ready", "已就绪")
                                else -> tr("airdrop_val_missing", "未检测到")
                            },
                        )
                        StatusLine(
                            tr("airdrop_status_wonder", "Wonder 节点"),
                            when (current.wonderEnabled) {
                                "1" -> "1"
                                "0" -> "0"
                                else -> tr("airdrop_val_missing", "未检测到")
                            },
                        )
                        StatusLine(
                            tr("airdrop_status_xos_binder", "XOS Binder 服务"),
                            if (current.xosServiceRegistered) tr("airdrop_val_ready", "已就绪")
                            else tr("airdrop_val_missing", "未检测到"),
                        )
                        StatusLine(
                            tr("airdrop_status_xos0", "xos0 无线接口"),
                            if (current.xos0Up) tr("airdrop_val_up", "已启用")
                            else tr("airdrop_val_down", "未启动"),
                        )
                        StatusLine(
                            tr("airdrop_status_mosey", "Quick Share 扩展 (Mosey)"),
                            if (current.moseyProviderAvailable) tr("airdrop_val_ready", "已就绪")
                            else tr("airdrop_val_missing", "未检测到"),
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SmallTitle(
                tr("airdrop_settings_section", "通道与兼容设置"),
                insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
            )
            Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                SwitchPreference(
                    title = tr("强制启用隔空投送", "强制启用隔空投送"),
                    summary = tr("启用小米互传的 Apple 设备入口并修正设备发现。收发文件仍需系统提供 AWDL 无线连接。", "启用小米互传的 Apple 设备入口并修正设备发现。收发文件仍需系统提供 AWDL 无线连接。"),
                    checked = airDropSettings.forceEnable,
                    onCheckedChange = { enabled -> updateAirDrop { it.copy(forceEnable = enabled) } },
                )
                OverlayDropdownPreference(
                    title = tr("airdrop_channel_title", "隔空投送通道"),
                    items = AirDropChannelMode.entries.map(::airDropChannelLabel),
                    selectedIndex = airDropSettings.channelMode.ordinal,
                    onSelectedIndexChange = { index ->
                        val next = AirDropChannelMode.entries[index]
                        updateAirDrop { it.copy(channelMode = next) }
                    },
                )
                SwitchPreference(
                    title = tr("airdrop_exclusive_compat_title", "配套 KSU 独占无线兼容"),
                    summary = tr("airdrop_exclusive_compat_summary", "在独占无线电会话期间对小米互传保持 Wi-Fi 已开启状态、跳过 5 GHz 切换等待，并修复相册分享跳转。"),
                    checked = airDropSettings.exclusiveRadioCompat,
                    onCheckedChange = { enabled ->
                        updateAirDrop { it.copy(exclusiveRadioCompat = enabled) }
                    },
                )
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SmallTitle(
                tr("airdrop_companion_section", "配套 KernelSU 模块"),
                insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
            )
            Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = tr("airdrop_companion_name", "HyperChanger AirDrop Companion (hyperchanger_airdrop)"),
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = tr("airdrop_companion_desc", "不修改任何系统分区，仅在会话期间通过运行时模块与临时 bind mount 提供 xos0 无线电。安装前请自备三星 S26 Ultra 固件并放置于 /sdcard/Download/s26u-amss20.bin；完整内核模块与 owly-xosd 通过仓库 GitHub Actions Linux 工作流构建。"),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
        )
    }
}
