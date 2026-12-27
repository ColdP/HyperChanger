package btm.m.os4.systemuihook

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 平板桌面 / 小部件一次性自查探针（widget5）。
 *
 * 在模块 App 自身进程运行，不依赖 com.miui.home 是否被 LSPosed 注入，用来一次性确认：
 *  1. 默认桌面与所有 HOME Launcher 的真实包名/版本；
 *  2. 米家 App 是否安装、启用；
 *  3. 目标 AppWidget provider（MiJiaMiddleEnvironmentWidgetProvider）是否注册、组件启用状态、
 *     尺寸/特性/配置页，判断“选择器里消失”是被禁用、被移除还是 pad 桌面过滤；
 *  4. 全部 provider 的包名分布，确认桌面/米家/助手；
 *  5. 本应用在 Download 可见的 HyperChanger 诊断文件（scoped storage 下仅自己创建的可见）。
 *
 * 结果写 Download/HyperChanger-desktop-probe.txt，并备份到 app-specific external files 目录。
 */
object DesktopProbe {
    private const val FILE_NAME = "HyperChanger-desktop-probe.txt"
    private const val BUILD_TAG = "DesktopProbe/widget5"

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hc-desktop-probe").apply { isDaemon = true }
    }

    @Volatile private var lastRunAt = 0L

    @JvmStatic
    fun run(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastRunAt < 15_000L) return
        lastRunAt = now
        val app = context.applicationContext
        io.execute {
            val report = try {
                collect(app)
            } catch (t: Throwable) {
                "probe fatal: ${t.javaClass.simpleName}: ${t.message}\n${t.stackTraceToString()}"
            }
            val saved = writeReport(app, report)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(app, "桌面诊断已保存：$saved", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun collect(ctx: Context): String {
        val sb = StringBuilder()
        val pm = ctx.packageManager
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        var hookEnabled = false

        sb.appendLine("HyperChanger desktop/widget probe")
        sb.appendLine("buildTag=$BUILD_TAG")
        sb.appendLine("time=${fmt.format(Date())}")
        sb.appendLine("app=${ctx.packageName} ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) buildDate=${BuildConfig.BUILD_DATE}")
        sb.appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
        sb.appendLine("fingerprint=${Build.FINGERPRINT}")
        sb.appendLine("myUser=${Process.myUserHandle()}")
        sb.appendLine("------------------------------------------------")

        // [0] widget glass switches
        sb.appendLine("[0] widget glass switches (local prefs: $REMOTE_PREFERENCE_GROUP)")
        runCatching {
            val prefsFile = File(ctx.applicationInfo.dataDir, "shared_prefs/$REMOTE_PREFERENCE_GROUP.xml")
            sb.appendLine("  prefsFile=${prefsFile.absolutePath} exists=${prefsFile.exists()}")
            val sp = ctx.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
            val all = sp.all
            val interesting = all.entries
                .filter {
                    it.key.startsWith("widgets_v1_") ||
                        it.key.startsWith(ASSISTANT_WIDGET_GLASS_PREFIX) ||
                        it.key.startsWith("module_safety_v1_")
                }
                .sortedBy { it.key }
            if (interesting.isEmpty()) {
                sb.appendLine("  (no widget_* keys -> all defaults; androidGlass=false, assistant.enabled=false)")
            } else {
                interesting.forEach { (k, v) -> sb.appendLine("  $k = $v") }
            }
            val androidGlass = sp.getBoolean(KEY_WIDGET_GLASS, false)
            val assistantEnabled = sp.getBoolean(
                ASSISTANT_WIDGET_GLASS_PREFIX + "enabled", false
            )
            hookEnabled = androidGlass || assistantEnabled
            sb.appendLine(
                "  => WidgetBlackGlassHooks.enabled = " +
                    "androidGlass=$androidGlass OR assistant.enabled=$assistantEnabled = $hookEnabled"
            )
            val safety = readModuleSafety(sp)
            sb.appendLine(
                "  safety: moduleEnabled=${safety.enabled} partialSafe=${safety.partialSafe} " +
                    "systemUiSafe=${safety.systemUiSafe} safeSections=${safety.sections.map { it.name }}"
            )
            sb.appendLine(
                "  => allowsPackage(com.miui.home)=${safety.allowsPackage("com.miui.home")} " +
                    "allows(DESKTOP)=${safety.allows(SafetySection.DESKTOP)}"
            )
        }.onFailure { sb.appendLine("  read prefs failed: ${it.message}") }

        // [1] HOME launchers
        sb.appendLine("[1] HOME launchers")
        runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val ris = pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(0))
            if (ris.isEmpty()) sb.appendLine("  (none)")
            ris.forEach { ri: ResolveInfo ->
                val ai = ri.activityInfo
                val pkg = ai.packageName
                val vi = runCatching {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                }.getOrNull()
                val label = runCatching { ri.loadLabel(pm)?.toString() }.getOrNull()
                val sys = ai.applicationInfo?.let { (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 } ?: false
                val appEnabled = runCatching { pm.getApplicationEnabledSetting(pkg) }.getOrDefault(-1)
                sb.appendLine(
                    "  - $pkg  label=$label ver=${vi?.versionName}(${vi?.longVersionCode}) " +
                        "system=$sys appEnabled=$appEnabled"
                )
            }
        }.onFailure { sb.appendLine("  query home failed: ${it.message}") }

        runCatching {
            val homeIntent2 = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val defaultHome = pm.resolveActivity(
                homeIntent2,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
            sb.appendLine(
                "  defaultHome=${defaultHome?.activityInfo?.packageName}/${defaultHome?.activityInfo?.name}"
            )
        }.onFailure { sb.appendLine("  defaultHome failed: ${it.message}") }

        // [2] MiJia app
        sb.appendLine()
        sb.appendLine("[2] MiJia app com.xiaomi.smarthome")
        val mijiaPkg = "com.xiaomi.smarthome"
        val mijiaInfo = runCatching {
            pm.getPackageInfo(mijiaPkg, PackageManager.PackageInfoFlags.of(0))
        }.getOrNull()
        if (mijiaInfo == null) {
            sb.appendLine("  NOT INSTALLED (or hidden under another user/profile)")
        } else {
            val appEnabled = pm.getApplicationEnabledSetting(mijiaPkg)
            sb.appendLine(
                "  installed ver=${mijiaInfo.versionName}(${mijiaInfo.longVersionCode}) " +
                    "appEnabled=$appEnabled (0=DEFAULT 1=ENABLED 2=DISABLED 3=DISABLED_USER 4=DISABLED_UNTIL_USED)"
            )
        }

        // [3] AppWidget providers
        sb.appendLine()
        sb.appendLine("[3] AppWidget providers (smarthome / MiJia / environment highlighted)")
        val awm = AppWidgetManager.getInstance(ctx)
        val providers = runCatching { awm.installedProviders }.getOrDefault(emptyList())
        sb.appendLine("  totalProviders=${providers.size}")

        val targetCls = "com.xiaomi.smarthome.miui.widget.MiJiaMiddleEnvironmentWidgetProvider"
        var targetFound = false
        val byPkg = LinkedHashMap<String, Int>()
        providers.forEach { p ->
            val pkg = p.provider.packageName
            byPkg[pkg] = (byPkg[pkg] ?: 0) + 1
        }
        providers.forEach { p ->
            val cn = p.provider
            val hit = cn.packageName.contains("smarthome", true) ||
                cn.className.contains("mijia", true) ||
                cn.className.contains("environment", true) ||
                cn.packageName.contains("weather", true) ||
                cn.className.contains("weather", true) ||
                cn.packageName.contains("clock", true) ||
                cn.packageName.contains("calendar", true)
            if (hit) {
                if (cn.className == targetCls) targetFound = true
                appendProvider(sb, pm, p, "  *")
            }
        }

        sb.appendLine()
        sb.appendLine("  target MiJiaMiddleEnvironmentWidgetProvider present=$targetFound")
        runCatching {
            val cn = ComponentName(mijiaPkg, targetCls)
            val state = pm.getComponentEnabledSetting(cn)
            sb.appendLine(
                "  target componentEnabledSetting=$state " +
                    "(0=DEFAULT 1=ENABLED 2=DISABLED 3=DISABLED_USER 4=DISABLED_UNTIL_USED)"
            )
        }.onFailure { sb.appendLine("  target component setting query failed: ${it.message}") }

        // [4] provider package distribution
        sb.appendLine()
        sb.appendLine("[4] provider count by package (top 40)")
        byPkg.entries.sortedByDescending { it.value }.take(40).forEach { (pkg, n) ->
            val mark = when (pkg) {
                "com.miui.home" -> "  <== DESKTOP"
                "com.xiaomi.smarthome" -> "  <== MIJIA"
                "com.miui.personalassistant" -> "  <== ASSISTANT"
                "com.miui.weather2" -> "  <== WEATHER"
                "com.miui.clock" -> "  <== CLOCK"
                "com.android.calendar" -> "  <== CALENDAR"
                else -> ""
            }
            sb.appendLine("  $n\t$pkg$mark")
        }
        sb.appendLine("  com.miui.home providers=${byPkg["com.miui.home"] ?: 0}")

        // [5] HyperChanger files visible to this app in Download
        sb.appendLine()
        sb.appendLine("[5] HyperChanger files visible to this app in Download (MediaStore)")
        runCatching {
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.DATE_MODIFIED
            )
            ctx.contentResolver.query(
                uri, proj,
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("HyperChanger-%"),
                null
            )?.use { c ->
                val ni = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val si = c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val ti = c.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                var n = 0
                while (c.moveToNext() && n < 100) {
                    val name = c.getString(ni)
                    val size = c.getLong(si)
                    val t = c.getLong(ti) * 1000L
                    sb.appendLine("  ${fmt.format(Date(t))}  $size  $name")
                    n++
                }
                if (n == 0) {
                    sb.appendLine("  (none visible; other apps' files are hidden by scoped storage)")
                }
            }
        }.onFailure { sb.appendLine("  query downloads failed: ${it.message}") }

        // [7] 跨进程回收的 hook 诊断（RemoteDiagProvider 落盘）
        sb.appendLine()
        sb.appendLine("[7] remote hook diagnostics collected via module provider")
        runCatching {
            val dir = File(ctx.filesDir, "remote-diag")
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
                ?.sortedBy { it.name } ?: emptyList()
            if (files.isEmpty()) {
                sb.appendLine("  (none yet: 勾选桌面作用域并重启/重启桌面后，滑动天气与米家卡片，再重新打开本模块)")
            } else {
                files.forEach { f ->
                    val text = runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
                    sb.appendLine("  ===== ${f.name} (${f.length()} bytes) =====")
                    val isHome = f.name.contains("home", true)
                    val body = if (isHome) {
                        if (text.length > 60000) {
                            "...[head truncated]...\n" + text.takeLast(60000)
                        } else text
                    } else {
                        text.lineSequence()
                            .filter {
                                it.contains("WidgetGlass") ||
                                    it.contains("installed process") ||
                                    it.contains("provider=")
                            }
                            .toList()
                            .takeLast(400)
                            .joinToString("\n")
                    }
                    sb.append(body)
                    if (body.isNotEmpty() && !body.endsWith("\n")) sb.appendLine()
                }
            }
        }.onFailure { sb.appendLine("  read remote-diag failed: ${it.message}") }

        // [6] conclusion
        sb.appendLine()
        sb.appendLine("[6] conclusion / next")
        if (!hookEnabled) {
            sb.appendLine("  [最高优先级] 平板上的小组件玻璃总开关是关闭的：请打开 HyperChanger-Mix -> 小部件 ->")
            sb.appendLine("    “解锁安卓小部件柔光玻璃背景”，然后按页面提示重启“桌面”作用域（或手动重启平板）。")
            sb.appendLine("    开关关闭时，即使 LSPosed 作用域正确，桌面卡片也不会有任何玻璃效果。")
        } else {
            sb.appendLine("  平板上小组件玻璃开关已开启。若桌面米家仍实心，基本是桌面进程未注入/作用域未勾选，")
            sb.appendLine("    或该卡片为特殊自研模板：请在 LSPosed 作用域勾选“系统桌面”并手动重启平板，")
            sb.appendLine("    再把本报告与 LSPosed 作用域页（搜“桌面”）截图发回。")
        }
        when {
            mijiaInfo == null ->
                sb.appendLine("  - 米家 App 未安装，或处于其他用户/应用分身。先确认平板当前用户与米家安装情况；桌面旧卡片是 provider 停用后保留的最后一帧。")
            !targetFound -> {
                sb.appendLine("  - 目标“环境信息”组件未出现在 AppWidget 列表：可能被米家更新移除、组件被停用，或当前用户/分身不匹配。")
                sb.appendLine("    若 componentEnabledSetting=2/3，请在 设置-应用-米家 中启用该组件，或用 root 执行 pm enable；也可更新/重装米家后，在 桌面编辑-添加小组件 搜索“米家/环境信息”。")
            }
            else ->
                sb.appendLine("  - 目标组件已注册且可用。若桌面选择器仍看不到，多为平板桌面(pad launcher)的尺寸/特性过滤或选择器缓存：重启桌面、在选择器搜索“米家”，或从米家 App 内“添加到桌面/桌面卡片”。")
        }
        sb.appendLine("  - 玻璃 hook 只在桌面进程 com.miui.home 生效：请在 LSPosed 作用域勾选“系统桌面”，然后【手动重启平板】（仅强停桌面可能不会重新注入），再观察桌面米家卡片。")
        sb.appendLine("  - 若重启后仍实心，把本文件发回；并附 LSPosed 作用域页搜索“桌面”的截图，以及 LSPosed 日志中包含 home 的片段。")
        sb.appendLine("------------------------------------------------")
        return sb.toString()
    }

    private fun appendProvider(
        sb: StringBuilder,
        pm: PackageManager,
        p: AppWidgetProviderInfo,
        indent: String
    ) {
        runCatching {
            val label = runCatching { p.loadLabel(pm)?.toString() }.getOrNull()
            val cfg = p.configure?.flattenToShortString()
            val profile = p.profile?.toString()
            sb.appendLine("${indent}provider=${p.provider.flattenToShortString()} label=$label profile=$profile")
            sb.appendLine(
                "${indent}  min=${p.minWidth}x${p.minHeight} targetCell=${p.targetCellWidth}x${p.targetCellHeight} " +
                    "minResize=${p.minResizeWidth}x${p.minResizeHeight} maxResize=${p.maxResizeWidth}x${p.maxResizeHeight}"
            )
            sb.appendLine(
                "${indent}  resizeMode=${p.resizeMode} category=${p.widgetCategory} features=${p.widgetFeatures} " +
                    "configure=$cfg initialLayout=0x${Integer.toHexString(p.initialLayout)} " +
                    "preview=0x${Integer.toHexString(p.previewImage)}"
            )
        }.onFailure { sb.appendLine("${indent}  <dump failed: ${it.message}>") }
    }

    private fun writeReport(ctx: Context, text: String): String {
        runCatching {
            val dir = ctx.getExternalFilesDir(null)
            if (dir != null) File(dir, FILE_NAME).writeText(text, Charsets.UTF_8)
        }
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri: Uri? = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                val f = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    FILE_NAME
                )
                f.writeText(text, Charsets.UTF_8)
                "Download/${f.name} (file fallback)"
            } else {
                ctx.contentResolver.openOutputStream(uri, "w")?.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                }
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                ctx.contentResolver.update(uri, done, null, null)
                "Download/$FILE_NAME"
            }
        }.getOrElse {
            "write failed: ${it.message}; backup at Android/data/${ctx.packageName}/files/$FILE_NAME"
        }
    }
}
