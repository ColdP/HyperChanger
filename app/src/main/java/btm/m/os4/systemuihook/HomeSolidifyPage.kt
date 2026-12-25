// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}

private fun formatBackupTime(timestampMs: Long?): String? {
    if (timestampMs == null || timestampMs <= 0L) return null
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMs))
}

@Composable
internal fun HomeSolidifyPage(back: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }
    var showUnsolidifyDialog by remember { mutableStateOf(false) }
    var showDeleteBackupDialog by remember { mutableStateOf(false) }
    var cleanConfigOnRestore by remember { mutableStateOf(true) }

    val pageState by produceState<Pair<HomeApkSolidifier.SolidifyStatus, android.graphics.Bitmap?>?>(null, refreshToken) {
        value = withContext(Dispatchers.IO) {
            HomeApkSolidifier.inspect(appContext) to
                HomeCustomIconEngine.loadAppSystemBitmap(appContext, HOME_LAUNCHER_PACKAGE)
        }
    }

    val status = pageState?.first
    val launcherIcon = pageState?.second

    fun runOperation(action: ((String) -> Unit) -> HomeApkSolidifier.Result) {
        if (busy) return
        busy = true
        statusError = false
        scope.launch(Dispatchers.IO) {
            val result = action { step ->
                scope.launch(Dispatchers.Main) {
                    statusMessage = step
                    statusError = false
                }
            }
            withContext(Dispatchers.Main) {
                busy = false
                statusMessage = result.message
                statusError = !result.success
                refreshToken++
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val exportApkLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.android.package-archive"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runOperation { onProgress ->
            HomeApkSolidifier.exportSolidifiedApk(appContext, uri, onProgress)
        }
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runOperation { onProgress ->
            HomeApkSolidifier.exportSolidifiedApk(appContext, uri, onProgress)
        }
    }

    AppPage(
        tr("home_solidify_page_title", "桌面固化"),
        back,
        restartScopes = setOf(ScopeApplication.DESKTOP),
    ) { padding, scroll ->
        AppList(padding, scroll) {
            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    Column(
                        Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (launcherIcon != null) {
                                Image(
                                    bitmap = launcherIcon.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(52.dp),
                                )
                            }
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        tr("homeCompatibilityLauncher", "系统桌面"),
                                        style = MiuixTheme.textStyles.title3,
                                    )
                                    if (status != null && status.installed) {
                                        val isSolidified = status.solidified
                                        Text(
                                            text = if (isSolidified) {
                                                tr("home_solidify_status_on", "已固化")
                                            } else {
                                                tr("home_solidify_status_off", "未固化")
                                            },
                                            style = MiuixTheme.textStyles.footnote1,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isSolidified) {
                                                MiuixTheme.colorScheme.primary
                                            } else {
                                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            },
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    if (isSolidified) {
                                                        MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                                                    } else {
                                                        MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f)
                                                    },
                                                )
                                                .padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                if (status != null && status.installed) {
                                    val archText = when (status.archType) {
                                        HomeApkSolidifier.LauncherArchType.RUST_NATIVE ->
                                            tr("home_solidify_arch_rust", "Rust 原生")
                                        HomeApkSolidifier.LauncherArchType.DEX ->
                                            tr("home_solidify_arch_dex", "DEX")
                                        HomeApkSolidifier.LauncherArchType.UNKNOWN ->
                                            tr("home_solidify_arch_unknown", "未知")
                                    }
                                    val versionText = status.versionName ?: status.versionCode.toString()
                                    val splitSuffix = if (status.splitCount > 0) {
                                        " · " + tr("home_solidify_split_count", "{count} 个分包")
                                            .replace("{count}", status.splitCount.toString())
                                    } else {
                                        ""
                                    }
                                    Text(
                                        "$versionText · $archText$splitSuffix",
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                } else if (status != null) {
                                    Text(
                                        tr("homeCompatibilityNoLauncher", "未找到系统桌面。"),
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                        }

                        if (status != null && status.installed) {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (status.solidified) {
                                    Text(
                                        tr("home_solidify_components_info", "已打包组件：{libs} 个原生库 · {configs} 项配置")
                                            .replace("{libs}", status.bakedLibCount.toString())
                                            .replace("{configs}", status.bakedConfigCount.toString()),
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                }
                                val backupText = if (status.hasOriginalBackup) {
                                    val ver = status.backupVersionName ?: tr("home_solidify_arch_unknown", "未知")
                                    val size = formatByteSize(status.backupSizeBytes)
                                    val time = formatBackupTime(status.backupTimestampMs)?.let { " · $it" }.orEmpty()
                                    tr("home_solidify_backup_saved", "原版备份：已保存 v{version}（{size}）")
                                        .replace("{version}", ver)
                                        .replace("{size}", size) + time
                                } else {
                                    tr("home_solidify_backup_none", "原版备份：未备份（固化前将自动备份）")
                                }
                                Text(
                                    backupText,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }

                        if (!statusMessage.isNullOrBlank()) {
                            Text(
                                statusMessage!!,
                                style = MiuixTheme.textStyles.body2,
                                color = if (statusError) {
                                    MiuixTheme.colorScheme.error
                                } else {
                                    MiuixTheme.colorScheme.primary
                                },
                            )
                        }

                        GlassDialogButton(
                            onClick = {
                                statusMessage = tr("home_solidify_running", "正在固化修补桌面 APK...")
                                runOperation { onProgress ->
                                    HomeApkSolidifier.solidifyAndInstall(appContext, onProgress)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && status?.installed == true,
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text(
                                when {
                                    busy -> tr("home_solidify_busy", "处理中…")
                                    status?.solidified == true -> tr("home_solidify_reinstall_btn", "重新固化并安装（更新配置）")
                                    else -> tr("home_solidify_title", "固化并安装桌面")
                                },
                            )
                        }
                    }
                }
            }

            if (status != null && status.installed) {
                item {
                    Group(tr("home_solidify_manage_group", "固化管理")) {
                        SharedViewArrowPreference(
                            title = tr("home_solidify_sync_title", "仅同步当前配置"),
                            summary = tr("home_solidify_sync_desc", "不重打包 APK，直接推送最新配置并重启桌面"),
                            onClick = {
                                if (busy) return@SharedViewArrowPreference
                                runOperation { onProgress ->
                                    HomeApkSolidifier.syncConfigOnly(appContext, onProgress)
                                }
                            },
                        )
                        SharedViewArrowPreference(
                            title = tr("home_solidify_export_title", "导出固化安装包"),
                            summary = if (status.splitCount > 0) {
                                tr("home_solidify_export_zip_desc", "将固化后的分包导出为 ZIP 备份")
                            } else {
                                tr("home_solidify_export_apk_desc", "将固化后的桌面 APK 导出保存")
                            },
                            onClick = {
                                if (busy) return@SharedViewArrowPreference
                                val ver = (status.versionName ?: status.versionCode.toString())
                                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                if (status.splitCount > 0) {
                                    exportZipLauncher.launch("HyperChanger-Home-$ver-splits.zip")
                                } else {
                                    exportApkLauncher.launch("HyperChanger-Home-$ver.apk")
                                }
                            },
                        )
                        if (status.solidified || status.hasOriginalBackup) {
                            SharedViewArrowPreference(
                                title = tr("home_solidify_unsolidify_title", "解除固化 / 恢复原版桌面"),
                                summary = if (status.hasOriginalBackup) {
                                    tr("home_solidify_unsolidify_backup_desc", "可恢复原版备份或卸载更新回退系统内置版")
                                } else {
                                    tr("home_solidify_unsolidify_system_desc", "卸载桌面更新并回退至系统预装版本")
                                },
                                onClick = {
                                    if (busy) return@SharedViewArrowPreference
                                    cleanConfigOnRestore = true
                                    showUnsolidifyDialog = true
                                },
                            )
                        }
                        if (status.hasOriginalBackup) {
                            SharedViewArrowPreference(
                                title = tr("home_solidify_delete_backup_title", "删除本地原版备份"),
                                summary = tr("home_solidify_delete_backup_desc", "释放约 {size} 存储空间")
                                    .replace("{size}", formatByteSize(status.backupSizeBytes)),
                                onClick = {
                                    if (busy) return@SharedViewArrowPreference
                                    showDeleteBackupDialog = true
                                },
                            )
                        }
                    }
                }
            }

            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    Column(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            tr("home_solidify_note_1", "固化、重新固化及恢复原版备份需要开启核心破解（CorePatch）并授予 Root 权限。"),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            tr("home_solidify_note_2", "固化后卸载 HyperChanger 仍会保留已打包的全部桌面功能。"),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            tr("home_solidify_note_3", "若无法恢复备份，选择回退系统内置版无需核心破解即可解除固化。"),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }

    if (status != null) {
        WindowDialog(
            show = showUnsolidifyDialog,
            title = tr("home_solidify_unsolidify_dialog_title", "解除桌面固化"),
            summary = if (status.hasOriginalBackup) {
                tr("home_solidify_unsolidify_dialog_backup_msg", "优先恢复固化前自动保存的原版备份可保留原版本号；回退系统内置版无需核心破解，但会回到 ROM 预装版本。")
            } else {
                tr("home_solidify_unsolidify_dialog_system_msg", "未检测到本地原版备份，将卸载系统桌面更新并回退至 ROM 预装版本。")
            },
            titleTextAlign = TextAlign.Left,
            summaryTextAlign = TextAlign.Left,
            onDismissRequest = { showUnsolidifyDialog = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Checkbox) { cleanConfigOnRestore = !cleanConfigOnRestore }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        state = if (cleanConfigOnRestore) ToggleableState.On else ToggleableState.Off,
                        onClick = { cleanConfigOnRestore = !cleanConfigOnRestore },
                    )
                    Text(
                        tr("home_solidify_clean_config_toggle", "同时清理桌面固化配置文件"),
                        style = MiuixTheme.textStyles.body1,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
                Spacer(Modifier.height(2.dp))
                if (status.hasOriginalBackup) {
                    val backupVer = status.backupVersionName ?: tr("home_solidify_arch_unknown", "未知")
                    GlassDialogButton(
                        onClick = {
                            showUnsolidifyDialog = false
                            runOperation { onProgress ->
                                HomeApkSolidifier.restoreOriginalBackup(appContext, cleanConfigOnRestore, onProgress)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            tr("home_solidify_restore_backup_btn", "恢复原版备份 (v{version})")
                                .replace("{version}", backupVer),
                        )
                    }
                    if (status.isUpdatedSystemApp) {
                        GlassDialogButton(
                            onClick = {
                                showUnsolidifyDialog = false
                                runOperation { onProgress ->
                                    HomeApkSolidifier.uninstallSystemUpdates(appContext, cleanConfigOnRestore, onProgress)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tr("home_solidify_rollback_system_btn", "回退系统内置版"))
                        }
                    }
                } else {
                    GlassDialogButton(
                        onClick = {
                            showUnsolidifyDialog = false
                            runOperation { onProgress ->
                                HomeApkSolidifier.uninstallSystemUpdates(appContext, cleanConfigOnRestore, onProgress)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(tr("home_solidify_uninstall_updates_btn", "卸载更新并回退内置版"))
                    }
                }
                GlassDialogButton(
                    onClick = { showUnsolidifyDialog = false },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr("取消", "取消"))
                }
            }
        }
    }

    WindowDialog(
        show = showDeleteBackupDialog,
        title = tr("home_solidify_delete_backup_title", "删除本地原版备份"),
        summary = tr("home_solidify_delete_backup_confirm", "删除后仍可通过“回退系统内置版”解除固化，但无法直接恢复当前保存的原版 APK 版本。"),
        titleTextAlign = TextAlign.Left,
        summaryTextAlign = TextAlign.Left,
        onDismissRequest = { showDeleteBackupDialog = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton(
                onClick = { showDeleteBackupDialog = false },
                modifier = Modifier.weight(1f),
            ) {
                Text(tr("取消", "取消"))
            }
            GlassDialogButton(
                onClick = {
                    showDeleteBackupDialog = false
                    val ok = HomeApkSolidifier.deleteOriginalBackup(appContext)
                    refreshToken++
                    val msg = if (ok) {
                        tr("home_solidify_delete_backup_success", "已删除本地原版备份。")
                    } else {
                        tr("home_solidify_delete_backup_failed", "删除备份失败。")
                    }
                    statusMessage = msg
                    statusError = !ok
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(tr("确定", "确定"))
            }
        }
    }
}
