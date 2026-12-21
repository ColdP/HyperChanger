// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.zip.ZipFile

private object HomeCompatibilityProbe {
    init { System.loadLibrary("hyperchanger_folder") }
    external fun scanSystem(): Int
    external fun scanImage(path: String, size: Long): Long
}

private data class LauncherPackage(val version: String, val apks: List<String>)

private fun launcherPackage(context: Context): LauncherPackage? {
    val info = try {
        context.packageManager.getPackageInfo(HOME_LAUNCHER_PACKAGE, PackageManager.PackageInfoFlags.of(0))
    } catch (_: PackageManager.NameNotFoundException) {
        return null
    }
    val app = info.applicationInfo ?: return null
    return LauncherPackage(info.versionName ?: info.longVersionCode.toString(),
        listOf(app.sourceDir) + app.splitSourceDirs.orEmpty())
}

// Keep the order in sync with home_compatibility_probe.cpp.
private enum class LauncherCheck {
    Columns, Spacing, FolderBlur, Edge, DockOffset, DockLayout, DockGlass, Unlock, DockMotion,
    IconSize, Glass, Clear, Radius, RecentsBlur, MenuScene, MenuGlass, MenuColor, DockDimensions,
    MultiSplit, WidgetSupport, WidgetPicker,
}
private fun CompatibilityReport.status(check: LauncherCheck) =
    ((matches ushr (check.ordinal * 2)) and 3L).toInt()

private enum class CompatibilityIssue { MissingLauncher, NoImage, MultipleImages, Unreadable }
private data class CompatibilityReport(
    val version: String?,
    val matches: Long = 0,
    val launch: Int = 6,
    val tilt: Int = 6,
    val theme: Int = 6,
    val framework: Int = 6,
    val issue: CompatibilityIssue? = null,
)

private suspend fun inspectLauncher(context: Context): CompatibilityReport = withContext(Dispatchers.IO) {
    val target = try {
        launcherPackage(context)
    } catch (_: RuntimeException) {
        return@withContext CompatibilityReport(null, issue = CompatibilityIssue.Unreadable)
    } ?: return@withContext CompatibilityReport(null, issue = CompatibilityIssue.MissingLauncher)
    val entryName = "lib/arm64-v8a/libapp.so"
    val limit = 96L * 1024 * 1024
    try {
        val images = target.apks.filter { apk -> ZipFile(apk).use { it.getEntry(entryName) != null } }
        if (images.size != 1) return@withContext CompatibilityReport(target.version, issue =
            if (images.isEmpty()) CompatibilityIssue.NoImage else CompatibilityIssue.MultipleImages)
        ZipFile(images.single()).use { zip ->
            val entry = zip.getEntry(entryName) ?: error("Missing AOT entry")
            require(entry.size in 1..limit)
            val file = File.createTempFile("launcher-aot-", ".elf", context.cacheDir)
            try {
                zip.getInputStream(entry).use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        var written = 0L
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            written += count
                            check(written <= entry.size)
                            output.write(buffer, 0, count)
                        }
                        check(written == entry.size)
                    }
                }
                val result = HomeCompatibilityProbe.scanImage(file.absolutePath, entry.size)
                check(result >= 0 && (result ushr (LauncherCheck.entries.size * 2)) == 0L)
                val system = runCatching { HomeCompatibilityProbe.scanSystem() }.getOrDefault(-1)
                val launch = if (system < 0) 6 else if (system and 1 == 1) 3 else 0
                val tilt = if (system < 0) 6 else if (system and 3 == 3) 3 else 0
                // The app can inspect stock icon archives and framework classes.
                // Applying icons and running the back gesture require their own processes.
                val theme = listOf(HOME_DEFAULT_THEME_ICONS_PATH, HOME_PROVISION_THEME_ICONS_PATH).any { path ->
                    runCatching { ZipFile(path).use { it.size() > 0 } }.getOrDefault(false)
                }
                val framework = listOf("android.window.BackNavigationInfo", "android.window.BackAnimationAdapter",
                    "android.window.IOnBackInvokedCallback", "android.window.BackMotionEvent").all { name ->
                    runCatching { Class.forName(name, false, context.classLoader) }.isSuccess
                }
                CompatibilityReport(target.version, result, launch, tilt,
                    theme = if (theme) 4 else 6, framework = if (framework) 5 else 6)
            } finally {
                file.delete()
            }
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        CompatibilityReport(target.version, issue = CompatibilityIssue.Unreadable)
    } catch (_: LinkageError) {
        CompatibilityReport(target.version, issue = CompatibilityIssue.Unreadable)
    }
}

@Composable
internal fun HomeCompatibilityPage(back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<CompatibilityReport?>(null) }
    var scanning by remember { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val launcher by produceState<Pair<String?, android.graphics.Bitmap?>?>(null, configuration, scanning) {
        if (scanning) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { launcherPackage(context)?.version }.getOrNull() to
                HomeCustomIconEngine.loadAppSystemBitmap(context, HOME_LAUNCHER_PACKAGE)
        }
    }
    AppPage(tr("homeCompatibilityTitle", "兼容性测试"), back) { padding, scroll ->
        AppList(padding, scroll) {
            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        launcher?.second?.let { bitmap ->
                            Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(52.dp))
                        }
                        Text(tr("homeCompatibilityLauncher", "系统桌面"), style = MiuixTheme.textStyles.title3)
                        (report?.version ?: launcher?.first)?.let {
                            Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        Text(
                            tr("homeCompatibilityIntro", "扫描当前安装的桌面，检查模块能否定位所需代码。测试不会启用功能或重启桌面。") +
                                "\n" + tr("homeCompatibilityFootnote", "匹配结果来自安装包。实际效果请在桌面开启对应功能后确认。"),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        GlassDialogButton(
                            onClick = {
                                if (scanning) return@GlassDialogButton
                                scanning = true
                                scope.launch {
                                    try { report = inspectLauncher(context) } finally { scanning = false }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !scanning,
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text(if (scanning) tr("homeCompatibilityScanning", "正在扫描…")
                            else if (report == null) tr("homeCompatibilityRun", "开始测试")
                            else tr("homeCompatibilityRetry", "重新测试"))
                        }
                    }
                }
            }
            report?.takeUnless { scanning }?.let { result ->
                if (result.issue != null) item {
                    Group(tr("homeCompatibilityResults", "检测结果")) {
                        CompatibilityMessage(when (result.issue) {
                            CompatibilityIssue.MissingLauncher -> tr("homeCompatibilityNoLauncher", "未找到系统桌面。")
                            CompatibilityIssue.NoImage -> tr("homeCompatibilityNoImage", "安装包中没有可检测的 ARM64 桌面代码。")
                            CompatibilityIssue.MultipleImages -> tr("homeCompatibilityMultipleImages", "找到多个桌面代码文件，无法确定应使用哪一个。")
                            CompatibilityIssue.Unreadable -> tr("homeCompatibilityUnreadable", "无法读取桌面代码，请重新测试。")
                        })
                    }
                } else {
                    item {
                        Group(tr("文件夹", "文件夹")) {
                            CompatibilityRow(tr("自定义文件夹列数", "自定义文件夹列数"), result.status(LauncherCheck.Columns))
                            CompatibilityRow(tr("homeCompatibilitySpacing", "文件夹行距"), result.status(LauncherCheck.Spacing))
                            CompatibilityRow(tr("文件夹全屏模糊", "文件夹全屏模糊"), result.status(LauncherCheck.FolderBlur))
                            CompatibilityRow(tr("文件夹上下边缘渐进模糊", "文件夹上下边缘渐进模糊"), result.status(LauncherCheck.Edge))
                        }
                    }
                    item {
                        Group(tr("Dock 栏", "Dock 栏")) {
                            CompatibilityRow(tr("Dock 栏图标垂直偏移", "Dock 栏图标垂直偏移"), result.status(LauncherCheck.DockOffset))
                            CompatibilityRow(tr("为桌面添加 Dock", "为桌面添加 Dock"), result.status(LauncherCheck.DockLayout))
                            CompatibilityRow(tr("homeCompatibilityDockLayout", "Dock 材质、圆角与边距"), result.status(LauncherCheck.DockDimensions))
                            CompatibilityRow(tr("homeCompatibilityDockGlass", "Dock 柔光玻璃参数"), result.status(LauncherCheck.DockGlass))
                            CompatibilityRow(tr("homeCompatibilityDockMotion", "Dock 跟随图标动画"), result.status(LauncherCheck.DockMotion))
                            CompatibilityRow(tr("dockUnlockEntryAnimation", "解锁入场动画"), result.status(LauncherCheck.Unlock))
                        }
                    }
                    item {
                        Group(tr("desktopIconsAndMaterialTitle", "图标与材质")) {
                            CompatibilityRow(tr("自定义图标尺寸", "自定义图标尺寸"), result.status(LauncherCheck.IconSize))
                            CompatibilityRow(tr("桌面材质调整", "桌面材质调整"), result.status(LauncherCheck.Glass))
                            CompatibilityRow(tr("home_custom_icons_title", "桌面图标自定义"), result.theme)
                        }
                    }
                    item {
                        Group(tr("desktopLaunchAnimationTitle", "应用启动动画")) {
                            CompatibilityRow(tr("homeLaunchMotionTitle", "自定义桌面启动动画"), result.launch)
                            CompatibilityRow(tr("homeLaunchTiltEffectTitle", "过渡中段动态微倾"), result.tilt)
                            CompatibilityRow(tr("homePredictiveBackToHomeTitle", "恢复安卓预测性返回桌面动画"), result.framework)
                        }
                    }
                    item {
                        Group(tr("多任务", "多任务")) {
                            CompatibilityRow(tr("隐藏多任务界面的清除按钮", "隐藏多任务界面的清除按钮"), result.status(LauncherCheck.Clear))
                            CompatibilityRow(tr("多任务卡片圆角", "多任务卡片圆角"), result.status(LauncherCheck.Radius))
                            CompatibilityRow(tr("多任务背景模糊", "多任务背景模糊"), result.status(LauncherCheck.RecentsBlur))
                            CompatibilityRow(tr("homeCompatibilityMultiSplit", "多应用分屏"),
                                if (homeSixSplitTargetDevice) result.status(LauncherCheck.MultiSplit) else 7)
                        }
                    }
                    item {
                        Group(tr("小部件", "小部件")) {
                            CompatibilityRow(tr("解锁 HyperOS 小部件白名单限制", "解锁 HyperOS 小部件白名单限制"), result.status(LauncherCheck.WidgetSupport))
                            CompatibilityRow(tr("允许安卓小部件参与堆叠", "允许安卓小部件参与堆叠"), result.status(LauncherCheck.WidgetPicker))
                            CompatibilityRow(tr("解锁安卓小部件柔光玻璃背景", "解锁安卓小部件柔光玻璃背景"), result.status(LauncherCheck.WidgetPicker))
                        }
                    }
                    item {
                        Group(tr("长按快捷菜单", "长按快捷菜单")) {
                            CompatibilityRow(tr("homeCompatibilityMenuScene", "快捷菜单全屏模糊与压暗"), result.status(LauncherCheck.MenuScene))
                            CompatibilityRow(tr("菜单背景材质", "菜单背景材质"), result.status(LauncherCheck.MenuGlass))
                            CompatibilityRow(tr("图标与文字颜色模式", "图标与文字颜色模式"), result.status(LauncherCheck.MenuColor))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompatibilityRow(name: String, status: Int) {
    val detail = when (status) {
        3 -> tr("homeCompatibilityRuntime", "已找到入口，需在运行时确认")
        4 -> tr("homeCompatibilityTheme", "已读取系统主题图标，需在应用后确认")
        5 -> tr("homeCompatibilityFramework", "已找到返回手势接口，需在系统框架中确认")
        7 -> tr("homeCompatibilityDevice", "当前机型不适用")
        6 -> tr("homeCompatibilitySystemUnreadable", "无法读取系统组件，需在运行时确认")
        1 -> tr("homeCompatibilityUnique", "已找到唯一匹配")
        2 -> tr("homeCompatibilityAmbiguous", "匹配到多处，保留系统行为")
        else -> tr("homeCompatibilityNoMatch", "未匹配，保留系统行为")
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(name, style = MiuixTheme.textStyles.body1)
        Text(detail, style = MiuixTheme.textStyles.body2,
            color = if (status == 1) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable
private fun CompatibilityMessage(message: String) {
    Text(message, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
}
