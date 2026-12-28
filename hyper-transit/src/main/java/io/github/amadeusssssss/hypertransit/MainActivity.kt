package io.github.amadeusssssss.hypertransit

import android.app.Activity
import android.app.LocaleManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.amadeusssssss.hypertransit.ui.TransitHeroAnimation
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

class MainActivity : ComponentActivity() {

    private var service: XposedService? = null
    private var remotePrefs: SharedPreferences? = null

    private var apiVersion by mutableIntStateOf(0)
    private var sysuiPing by mutableStateOf("")
    private var amapPing by mutableStateOf("")
    private var amapVersionName by mutableStateOf("")
    private var restartMessage by mutableStateOf("")

    private var enabled by mutableStateOf(true)
    private var waitCountdown by mutableStateOf(false)
    private var rearCard by mutableStateOf(false)
    private var takeoverHmc by mutableStateOf(true)
    private var mockLocDebug by mutableStateOf(false)

    private var showcaseIndex by mutableIntStateOf(-1)
    private var showcaseTotal by mutableIntStateOf(0)
    private var showcaseLabel by mutableStateOf("")
    private var showcaseError by mutableStateOf("")
    private var dumpResult by mutableStateOf("")

    private var collectingDebugLog by mutableStateOf(false)
    private var debugReportText by mutableStateOf("")
    private var showDebugDialog by mutableStateOf(false)
    private var debugDialogStatus by mutableStateOf("")
    private var syncedLocalPrefsWithoutService = false

    private val createDebugLogLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null || debugReportText.isEmpty()) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(debugReportText.toByteArray(Charsets.UTF_8))
            } ?: error("unable to open output stream")
        }.onSuccess {
            debugDialogStatus = getString(R.string.debug_dialog_saved)
        }.onFailure { t ->
            debugDialogStatus = getString(R.string.debug_dialog_save_fail, t.message ?: t.javaClass.simpleName)
        }
    }

    private var checkingUpdate by mutableStateOf(false)
    private var manualUpdateFeedback by mutableStateOf(false)
    private var updateSummary by mutableStateOf("")
    private var availableRelease by mutableStateOf<UpdateChecker.ReleaseInfo?>(null)
    private var showUpdateDialog by mutableStateOf(false)
    private var autoCheckUpdate by mutableStateOf(true)
    private var appLanguageTag by mutableStateOf("")

    private val appPrefs by lazy {
        getSharedPreferences(APP_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val listener = object : XposedServiceHelper.OnServiceListener {
        override fun onServiceBind(svc: XposedService) {
            service = svc
            runOnUiThread {
                apiVersion = svc.apiVersion
                val prefs = runCatching { svc.getRemotePreferences(TransitContract.PREFS_NAME) }.getOrNull()
                remotePrefs = prefs
                if (prefs != null) {
                    val en = prefs.getBoolean(TransitContract.KEY_ENABLED, enabled)
                    val wc = prefs.getBoolean(TransitContract.KEY_WAIT_COUNTDOWN, waitCountdown)
                    val rc = prefs.getBoolean(TransitContract.KEY_REAR_CARD, rearCard)
                    val th = prefs.getBoolean(TransitContract.KEY_TAKEOVER_HMC, takeoverHmc)
                    val md = prefs.getBoolean(TransitContract.KEY_MOCK_LOC_DEBUG, mockLocDebug)
                    enabled = en
                    waitCountdown = wc
                    rearCard = rc
                    takeoverHmc = th
                    mockLocDebug = md
                    appPrefs.edit()
                        .putBoolean(TransitContract.KEY_ENABLED, en)
                        .putBoolean(TransitContract.KEY_WAIT_COUNTDOWN, wc)
                        .putBoolean(TransitContract.KEY_REAR_CARD, rc)
                        .putBoolean(TransitContract.KEY_TAKEOVER_HMC, th)
                        .putBoolean(TransitContract.KEY_MOCK_LOC_DEBUG, md)
                        .apply()
                }
            }
        }

        override fun onServiceDied(svc: XposedService) {
            runOnUiThread {
                service = null
                remotePrefs = null
                apiVersion = 0
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.os4.musiccover.HostEmbed.embedded =
            intent?.getBooleanExtra(com.os4.musiccover.HostEmbed.EXTRA_EMBEDDED, false) == true
        enabled = appPrefs.getBoolean(TransitContract.KEY_ENABLED, true)
        waitCountdown = appPrefs.getBoolean(TransitContract.KEY_WAIT_COUNTDOWN, false)
        rearCard = appPrefs.getBoolean(TransitContract.KEY_REAR_CARD, false)
        takeoverHmc = appPrefs.getBoolean(TransitContract.KEY_TAKEOVER_HMC, true)
        mockLocDebug = appPrefs.getBoolean(TransitContract.KEY_MOCK_LOC_DEBUG, false)
        autoCheckUpdate = appPrefs.getBoolean(KEY_AUTO_CHECK_UPDATE, true)
        appLanguageTag = readAppLanguageTag()
        XposedServiceHelper.registerListener(listener)
        refreshPings()

        val amapInstalled = isInstalled(TransitContract.PKG_AMAP)
        val hmcInstalled = isInstalled(TransitContract.PKG_HMC)
        amapVersionName = packageVersionName(TransitContract.PKG_AMAP)

        setContent {
            val controller = remember { ThemeController(ColorSchemeMode.System) }
            val scope = rememberCoroutineScope()
            var restarting by remember { mutableStateOf(false) }

            val runUpdateCheck: (Boolean) -> Unit = { silent ->
                val pending = availableRelease
                if (pending != null) {
                    if (!silent) showUpdateDialog = true
                } else if (checkingUpdate) {
                    if (!silent) {
                        manualUpdateFeedback = true
                        updateSummary = getString(R.string.check_update_checking)
                    }
                } else {
                    checkingUpdate = true
                    manualUpdateFeedback = !silent
                    if (!silent) updateSummary = getString(R.string.check_update_checking)
                    scope.launch {
                        try {
                            val res = UpdateChecker.check(BuildConfig.VERSION_NAME)
                            val showFeedback = !silent || manualUpdateFeedback
                            when (res) {
                                is UpdateChecker.Result.UpdateAvailable -> {
                                    appPrefs.edit().putLong(KEY_LAST_AUTO_CHECK_MS, System.currentTimeMillis()).apply()
                                    availableRelease = res.release
                                    updateSummary = getString(R.string.check_update_found, res.release.version)
                                    showUpdateDialog = true
                                }
                                is UpdateChecker.Result.UpToDate -> {
                                    appPrefs.edit().putLong(KEY_LAST_AUTO_CHECK_MS, System.currentTimeMillis()).apply()
                                    if (showFeedback) {
                                        updateSummary = getString(R.string.check_update_latest, res.currentVersion)
                                    }
                                }
                                is UpdateChecker.Result.Error -> {
                                    if (showFeedback) {
                                        updateSummary = getString(R.string.check_update_error, res.message)
                                    }
                                }
                            }
                        } finally {
                            checkingUpdate = false
                            manualUpdateFeedback = false
                        }
                    }
                }
            }

            LaunchedEffect(Unit) {
                if (UpdateChecker.shouldAutoCheck(autoCheckUpdate, appPrefs.getLong(KEY_LAST_AUTO_CHECK_MS, 0L))) {
                    runUpdateCheck(true)
                }
            }

            val triggerRestart: () -> Unit = {
                if (!restarting) {
                    restarting = true
                    restartMessage = getString(R.string.restarting_scope)
                    scope.launch {
                        val ok = restartScope()
                        restartMessage = getString(
                            if (ok) R.string.restart_scope_ok else R.string.restart_scope_fail
                        )
                        restarting = false
                        delay(1500)
                        refreshPings()
                    }
                }
            }

            MiuixTheme(controller = controller) {
                if (showUpdateDialog) {
                    availableRelease?.let { release ->
                        UpdateAvailableDialog(
                            release = release,
                            onDismiss = { showUpdateDialog = false },
                            onDownload = {
                                showUpdateDialog = false
                                openUrl(release.apkUrl ?: release.htmlUrl)
                            },
                        )
                    }
                }
                if (showDebugDialog) {
                    DebugLogDialog(
                        reportText = debugReportText,
                        statusMessage = debugDialogStatus,
                        onDismiss = { showDebugDialog = false },
                        onCopy = {
                            val cm = getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("HyperTransitIsland Debug Log", debugReportText))
                            debugDialogStatus = getString(R.string.debug_dialog_copied)
                        },
                        onSave = {
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
                            createDebugLogLauncher.launch("HyperTransitIsland_debug_$stamp.txt")
                        },
                    )
                }
                TransitSettingsScreen(
                    apiVersion = apiVersion,
                    amapInstalled = amapInstalled,
                    amapVersionName = amapVersionName,
                    hmcInstalled = hmcInstalled,
                    sysuiPing = sysuiPing,
                    amapPing = amapPing,
                    restartMessage = restartMessage,
                    restarting = restarting,
                    enabled = enabled,
                    waitCountdown = waitCountdown,
                    rearCard = rearCard,
                    takeoverHmc = takeoverHmc,
                    mockLocDebug = mockLocDebug,
                    showcaseIndex = showcaseIndex,
                    showcaseTotal = showcaseTotal,
                    showcaseLabel = showcaseLabel,
                    showcaseError = showcaseError,
                    dumpResult = dumpResult,
                    collectingDebugLog = collectingDebugLog,
                    autoCheckUpdate = autoCheckUpdate,
                    appLanguageTag = appLanguageTag,
                    updateSummary = updateSummary,
                    onRefresh = { refreshPings() },
                    onRestartScope = triggerRestart,
                    onToggleEnabled = { v ->
                        enabled = v
                        saveAndSync(TransitContract.KEY_ENABLED, v)
                    },
                    onToggleWaitCountdown = { v ->
                        waitCountdown = v
                        saveAndSync(TransitContract.KEY_WAIT_COUNTDOWN, v)
                    },
                    onToggleRearCard = { v ->
                        rearCard = v
                        saveAndSync(TransitContract.KEY_REAR_CARD, v)
                    },
                    onToggleTakeoverHmc = { v ->
                        takeoverHmc = v
                        saveAndSync(TransitContract.KEY_TAKEOVER_HMC, v)
                    },
                    onToggleMockLocDebug = { v ->
                        mockLocDebug = v
                        saveAndSync(TransitContract.KEY_MOCK_LOC_DEBUG, v)
                    },
                    onStepShowcase = { delta -> stepShowcase(delta) },
                    onStopShowcase = { stopShowcase() },
                    onDumpCapture = { dumpCapture() },
                    onExportDebugLog = {
                        if (!collectingDebugLog) {
                            collectingDebugLog = true
                            debugDialogStatus = ""
                            scope.launch {
                                debugReportText = collectDebugReport()
                                collectingDebugLog = false
                                showDebugDialog = true
                            }
                        }
                    },
                    onOpenReleases = { openUrl(UpdateChecker.RELEASES_PAGE) },
                    onSelectLanguage = { tag -> applyAppLanguage(tag) },
                    onToggleAutoCheckUpdate = { v ->
                        autoCheckUpdate = v
                        appPrefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATE, v).apply()
                        if (v && availableRelease == null &&
                            UpdateChecker.shouldAutoCheck(true, appPrefs.getLong(KEY_LAST_AUTO_CHECK_MS, 0L))
                        ) {
                            runUpdateCheck(true)
                        }
                    },
                    onCheckUpdate = { runUpdateCheck(false) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPings()
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    private fun isInstalled(pkg: String): Boolean = runCatching {
        packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        true
    }.getOrDefault(false)

    private fun refreshPings() {
        amapVersionName = packageVersionName(TransitContract.PKG_AMAP)
        sendOrdered(
            Intent(TransitContract.ACTION_SYSUI_PROBE)
                .setPackage(TransitContract.PKG_SYSUI)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("op", "ping")
        ) { res -> sysuiPing = res }
        sendOrdered(
            Intent(TransitContract.ACTION_AMAP_PROBE)
                .setPackage(TransitContract.PKG_AMAP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("transit", "ping")
        ) { res ->
            amapPing = res
            if (res.startsWith("ok|") && remotePrefs == null && !syncedLocalPrefsWithoutService) {
                syncedLocalPrefsWithoutService = true
                broadcastAllLocalPrefs()
            }
        }
    }

    private fun broadcastAllLocalPrefs() {
        sendBroadcast(
            Intent(TransitContract.ACTION_AMAP_PROBE)
                .setPackage(TransitContract.PKG_AMAP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(TransitContract.KEY_ENABLED, enabled)
                .putExtra(TransitContract.KEY_WAIT_COUNTDOWN, waitCountdown)
                .putExtra(TransitContract.KEY_REAR_CARD, rearCard)
                .putExtra(TransitContract.KEY_TAKEOVER_HMC, takeoverHmc)
                .putExtra(TransitContract.KEY_MOCK_LOC_DEBUG, mockLocDebug)
        )
    }

    private suspend fun restartScope(): Boolean = withContext(Dispatchers.IO) {
        val pkgs = listOf(TransitContract.PKG_AMAP, TransitContract.PKG_SYSUI)
        var allOk = true
        for (pkg in pkgs) {
            val ok = runCatching {
                val p = Runtime.getRuntime().exec(
                    arrayOf("su", "-c", "pkill -f '^$pkg($|:)' ; true")
                )
                p.waitFor() == 0
            }.getOrDefault(false)
            if (!ok) allOk = false
        }
        allOk
    }

    private fun saveAndSync(key: String, value: Boolean) {
        appPrefs.edit().putBoolean(key, value).apply()
        remotePrefs?.edit()?.putBoolean(key, value)?.apply()
        sendBroadcast(
            Intent(TransitContract.ACTION_AMAP_PROBE)
                .setPackage(TransitContract.PKG_AMAP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(key, value)
        )
    }

    private fun packageVersionName(pkg: String): String = runCatching {
        val info = packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        info.versionName.orEmpty()
    }.getOrDefault("")

    private fun packageVersion(pkg: String): String = runCatching {
        val info = packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        "${info.versionName.orEmpty()} (${info.longVersionCode})"
    }.getOrDefault("not installed")

    private suspend fun sendOrderedAsync(intent: Intent, timeoutMs: Long = 2_000L): String =
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                sendOrderedBroadcast(
                    intent,
                    null,
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (cont.isActive) cont.resume(resultData.orEmpty())
                        }
                    },
                    null,
                    Activity.RESULT_OK,
                    null,
                    null,
                )
            }
        }.orEmpty()

    private suspend fun collectDebugReport(): String {
        val sysuiPingNow = sendOrderedAsync(
            Intent(TransitContract.ACTION_SYSUI_PROBE)
                .setPackage(TransitContract.PKG_SYSUI)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("op", "ping")
        )
        val sysuiStatusNow = sendOrderedAsync(
            Intent(TransitContract.ACTION_SYSUI_PROBE)
                .setPackage(TransitContract.PKG_SYSUI)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("op", "status")
        )
        val sysuiLogNow = sendOrderedAsync(
            Intent(TransitContract.ACTION_SYSUI_PROBE)
                .setPackage(TransitContract.PKG_SYSUI)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("op", "log")
                .putExtra("max", 100)
        )
        val amapPingNow = sendOrderedAsync(
            Intent(TransitContract.ACTION_AMAP_PROBE)
                .setPackage(TransitContract.PKG_AMAP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("transit", "ping")
        )
        val amapStatusNow = sendOrderedAsync(
            Intent(TransitContract.ACTION_AMAP_PROBE)
                .setPackage(TransitContract.PKG_AMAP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("transit", "status")
        )
        val amapLogNow = sendOrderedAsync(
            Intent(TransitContract.ACTION_AMAP_PROBE)
                .setPackage(TransitContract.PKG_AMAP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("transit", "log")
                .putExtra("max", 100)
        )
        sysuiPing = sysuiPingNow
        amapPing = amapPingNow

        val osName = DebugReport.readSystemProperty("ro.mi.os.version.name")
            .ifEmpty { DebugReport.readSystemProperty("ro.build.version.incremental") }
        val fwName = runCatching { service?.javaClass?.getMethod("getFrameworkName")?.invoke(service) as? String }.getOrNull().orEmpty()
        val fwVer = runCatching { service?.javaClass?.getMethod("getFrameworkVersion")?.invoke(service) as? String }.getOrNull().orEmpty()
        val generatedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date())
        val prefsSummary = "enabled=$enabled waitCountdown=$waitCountdown rearCard=$rearCard takeoverHmc=$takeoverHmc mockLocDebug=$mockLocDebug autoCheckUpdate=$autoCheckUpdate lang=${appLanguageTag.ifEmpty { "system" }}"

        return DebugReport.buildReport(
            DebugReport.Snapshot(
                generatedAt = generatedAt,
                moduleVersion = BuildConfig.VERSION_NAME,
                moduleVersionCode = BuildConfig.VERSION_CODE,
                packageName = packageName,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                osVersion = osName,
                buildDisplay = Build.DISPLAY,
                amapVersion = packageVersion(TransitContract.PKG_AMAP),
                sysuiVersion = packageVersion(TransitContract.PKG_SYSUI),
                hmcVersion = packageVersion(TransitContract.PKG_HMC),
                apiVersion = apiVersion,
                frameworkName = fwName,
                frameworkVersion = fwVer,
                remotePrefsReady = remotePrefs != null,
                prefsSummary = prefsSummary,
                sysuiPing = sysuiPingNow,
                sysuiStatus = sysuiStatusNow,
                sysuiLog = sysuiLogNow,
                amapPing = amapPingNow,
                amapStatus = amapStatusNow,
                amapLog = amapLogNow,
            )
        )
    }

    private fun stepShowcase(delta: Int) {
        val next = if (showcaseIndex < 0) 0 else (showcaseIndex + delta).coerceAtLeast(0)
        sendAmapProbe("showcase", next.toString()) { result ->
            if (result.startsWith("showcase|")) {
                val parts = result.split("|", limit = 3)
                val total = parts.getOrNull(1)?.toIntOrNull() ?: 12
                val label = parts.getOrNull(2).orEmpty()
                showcaseTotal = total
                showcaseIndex = next.coerceAtMost(total - 1)
                showcaseLabel = label
                showcaseError = ""
            } else {
                showcaseError = getString(R.string.showcase_unreached)
            }
        }
    }

    private fun stopShowcase() {
        showcaseIndex = -1
        showcaseLabel = ""
        showcaseError = ""
        sendAmapProbe("end", "") {}
    }

    private fun dumpCapture() {
        sendAmapProbe("dump", "") { result ->
            dumpResult = result.ifEmpty { getString(R.string.showcase_unreached) }
        }
    }

    private fun sendAmapProbe(op: String, json: String, onResult: (String) -> Unit) {
        val intent = Intent(TransitContract.ACTION_AMAP_PROBE)
            .setPackage(TransitContract.PKG_AMAP)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("transit", op)
            .putExtra("json", json)
        sendOrdered(intent, onResult)
    }

    private fun readAppLanguageTag(): String {
        val locales = getSystemService(LocaleManager::class.java)?.applicationLocales
        if (locales == null || locales.isEmpty) return ""
        val lang = locales.get(0)?.language.orEmpty().lowercase()
        return when {
            lang.startsWith("zh") -> "zh-CN"
            lang.startsWith("en") -> "en"
            else -> ""
        }
    }

    private fun applyAppLanguage(tag: String) {
        val lm = getSystemService(LocaleManager::class.java) ?: return
        appLanguageTag = tag
        lm.applicationLocales = if (tag.isEmpty()) {
            LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.forLanguageTags(tag)
        }
    }

    companion object {
        private const val APP_PREFS_NAME = "ht_app_prefs"
        private const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"
        private const val KEY_LAST_AUTO_CHECK_MS = "last_auto_check_ms"
    }

    private fun sendOrdered(intent: Intent, onResult: (String) -> Unit) {
        sendOrderedBroadcast(
            intent,
            null,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    onResult(resultData.orEmpty())
                }
            },
            null,
            Activity.RESULT_OK,
            null,
            null,
        )
    }
}

@Composable
private fun TransitSettingsScreen(
    apiVersion: Int,
    amapInstalled: Boolean,
    amapVersionName: String,
    hmcInstalled: Boolean,
    sysuiPing: String,
    amapPing: String,
    restartMessage: String,
    restarting: Boolean,
    enabled: Boolean,
    waitCountdown: Boolean,
    rearCard: Boolean,
    takeoverHmc: Boolean,
    mockLocDebug: Boolean,
    showcaseIndex: Int,
    showcaseTotal: Int,
    showcaseLabel: String,
    showcaseError: String,
    dumpResult: String,
    collectingDebugLog: Boolean,
    autoCheckUpdate: Boolean,
    appLanguageTag: String,
    updateSummary: String,
    onRefresh: () -> Unit,
    onRestartScope: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleWaitCountdown: (Boolean) -> Unit,
    onToggleRearCard: (Boolean) -> Unit,
    onToggleTakeoverHmc: (Boolean) -> Unit,
    onToggleMockLocDebug: (Boolean) -> Unit,
    onStepShowcase: (Int) -> Unit,
    onStopShowcase: () -> Unit,
    onDumpCapture: () -> Unit,
    onExportDebugLog: () -> Unit,
    onOpenReleases: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onToggleAutoCheckUpdate: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
) {
    val embedded = com.os4.musiccover.HostEmbed.embedded
    val hostContext = androidx.compose.ui.platform.LocalContext.current
    val scrollBehavior = MiuixScrollBehavior()
    var confirmRestart by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            currentTag = appLanguageTag,
            onDismiss = { showLanguageDialog = false },
            onSelect = { tag ->
                showLanguageDialog = false
                onSelectLanguage(tag)
            },
        )
    }

    if (confirmRestart) {
        RestartConfirmDialog(
            onDismiss = { confirmRestart = false },
            onConfirm = {
                confirmRestart = false
                onRestartScope()
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = if (embedded) "导航岛" else stringResource(R.string.ht_app_name),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (embedded) {
                        IconButton(onClick = { (hostContext as? android.app.Activity)?.finish() }) {
                            Text("‹", fontSize = 30.sp)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        RefreshGlyph(color = MiuixTheme.colorScheme.onSurface)
                    }
                    IconButton(
                        onClick = { if (!restarting) confirmRestart = true },
                        enabled = !restarting,
                    ) {
                        RestartGlyph(color = MiuixTheme.colorScheme.onSurface)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. HMC-style Bento Status Hero
            item(key = "status_bento") {
                val amapOk = amapPing.startsWith("ok|")
                val sysuiOk = sysuiPing.startsWith("ok|")
                val activation = DebugReport.resolveActivation(apiVersion, amapOk, sysuiOk)
                val amapSupport = DebugReport.checkAmapVersion(amapVersionName)
                val allReady = activation != DebugReport.ActivationState.INACTIVE
                val dark = isSystemInDarkTheme()

                val heroBg = if (allReady) {
                    if (dark) Color(0xFF1A3825) else Color(0xFFDFFAE4)
                } else {
                    if (dark) Color(0xFF3D1C1C) else Color(0xFFFDE8E8)
                }
                val watermarkTint = if (allReady) Color(0xFF36D167) else Color(0xFFDC3545)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Left primary semantic status card
                        Box(
                            modifier = Modifier
                                .weight(1.32f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(CardDefaults.CornerRadius))
                                .background(heroBg)
                                .clickable(onClick = onRefresh),
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val r = 46.dp.toPx()
                                val cx = size.width - 14.dp.toPx()
                                val cy = size.height - 10.dp.toPx()
                                drawCircle(
                                    color = watermarkTint.copy(alpha = 0.22f),
                                    radius = r,
                                    center = Offset(cx, cy),
                                    style = Stroke(width = 7.dp.toPx()),
                                )
                                if (allReady) {
                                    val path = Path().apply {
                                        moveTo(cx - r * 0.42f, cy + r * 0.02f)
                                        lineTo(cx - r * 0.10f, cy + r * 0.34f)
                                        lineTo(cx + r * 0.44f, cy - r * 0.28f)
                                    }
                                    drawPath(
                                        path = path,
                                        color = watermarkTint.copy(alpha = 0.26f),
                                        style = Stroke(
                                            width = 7.dp.toPx(),
                                            cap = StrokeCap.Round,
                                            join = StrokeJoin.Round,
                                        ),
                                    )
                                } else {
                                    drawLine(
                                        color = watermarkTint.copy(alpha = 0.26f),
                                        start = Offset(cx, cy - r * 0.36f),
                                        end = Offset(cx, cy + r * 0.10f),
                                        strokeWidth = 7.dp.toPx(),
                                        cap = StrokeCap.Round,
                                    )
                                    drawCircle(
                                        color = watermarkTint.copy(alpha = 0.26f),
                                        radius = 4.5.dp.toPx(),
                                        center = Offset(cx, cy + r * 0.34f),
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(
                                            if (allReady) R.string.status_active_title else R.string.status_inactive_title
                                        ),
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = when (activation) {
                                            DebugReport.ActivationState.ACTIVE_FULL ->
                                                stringResource(R.string.status_detail_active, BuildConfig.VERSION_NAME)
                                            DebugReport.ActivationState.ACTIVE_SCOPES_ONLY ->
                                                stringResource(R.string.status_detail_scopes_only, BuildConfig.VERSION_NAME)
                                            DebugReport.ActivationState.INACTIVE ->
                                                stringResource(R.string.status_detail_inactive)
                                        },
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                Spacer(Modifier.height(18.dp))
                                Text(
                                    text = stringResource(R.string.status_tap_refresh),
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }

                        // Right stacked scope mini cards
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ScopeStatusMiniCard(
                                title = stringResource(R.string.scope_amap),
                                ok = amapOk,
                                statusText = when {
                                    !amapInstalled -> stringResource(R.string.scope_missing)
                                    amapOk -> stringResource(R.string.scope_ready)
                                    else -> stringResource(R.string.scope_waiting)
                                },
                                modifier = Modifier.weight(1f),
                            )
                            ScopeStatusMiniCard(
                                title = stringResource(R.string.scope_sysui),
                                ok = sysuiOk,
                                statusText = if (sysuiOk) {
                                    stringResource(R.string.scope_ready)
                                } else {
                                    stringResource(R.string.scope_waiting)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    if (amapInstalled && amapSupport == DebugReport.AmapSupport.UNSUPPORTED) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(CardDefaults.CornerRadius))
                                .background(if (dark) Color(0xFF3A2C14) else Color(0xFFFFF4DC)),
                        ) {
                            Text(
                                text = stringResource(R.string.amap_version_warning, amapVersionName),
                                style = MiuixTheme.textStyles.footnote1,
                                color = if (dark) Color(0xFFF59E0B) else Color(0xFF9A5B00),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }

                    if (restartMessage.isNotEmpty()) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = restartMessage,
                                style = MiuixTheme.textStyles.footnote1,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }

            // 2. Custom v7 Super Island Hero Animation
            if (!embedded) item(key = "hero_anim") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    TransitHeroAnimation()
                }
            }

            // 3. Core Features with smooth FoldUnder collapse
            item(key = "core") {
                SmallTitle(text = stringResource(R.string.section_core))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        SwitchPreference(
                            title = stringResource(R.string.pref_enabled),
                            summary = stringResource(R.string.pref_enabled_summary),
                            checked = enabled,
                            onCheckedChange = onToggleEnabled,
                        )
                        AnimatedVisibility(
                            visible = enabled,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Column {
                                SwitchPreference(
                                    title = stringResource(R.string.pref_wait_countdown),
                                    summary = stringResource(R.string.pref_wait_countdown_summary),
                                    checked = waitCountdown,
                                    onCheckedChange = onToggleWaitCountdown,
                                )
                                SwitchPreference(
                                    title = stringResource(R.string.pref_rear_card),
                                    summary = stringResource(R.string.pref_rear_card_summary),
                                    checked = rearCard,
                                    onCheckedChange = onToggleRearCard,
                                )
                            }
                        }
                    }
                }
            }

            // 4. HMC Coexistence (prominent when installed, compact note otherwise)
            if (!embedded) item(key = "coexist") {
                SmallTitle(text = stringResource(R.string.section_coexist))
                Card(modifier = Modifier.fillMaxWidth()) {
                    if (hmcInstalled) {
                        SwitchPreference(
                            title = stringResource(R.string.pref_takeover_hmc),
                            summary = stringResource(R.string.pref_takeover_hmc_summary),
                            checked = takeoverHmc,
                            onCheckedChange = onToggleTakeoverHmc,
                        )
                    } else {
                        BasicComponent(
                            title = stringResource(R.string.section_coexist),
                            summary = stringResource(R.string.hmc_not_installed_summary),
                        )
                    }
                }
            }

            // 5. 13-Step Showcase & Maintenance
            if (!embedded) item(key = "demo") {
                SmallTitle(text = stringResource(R.string.section_demo))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        BasicComponent(
                            title = stringResource(R.string.showcase_title),
                            summary = when {
                                showcaseError.isNotEmpty() -> showcaseError
                                showcaseIndex >= 0 && showcaseTotal > 0 -> stringResource(
                                    R.string.showcase_progress,
                                    showcaseIndex + 1,
                                    showcaseTotal,
                                    showcaseLabel,
                                )
                                else -> stringResource(R.string.showcase_summary)
                            },
                            endActions = {
                                if (showcaseIndex < 0) {
                                    Button(
                                        onClick = { onStepShowcase(1) },
                                        colors = ButtonDefaults.buttonColorsPrimary(),
                                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Text(stringResource(R.string.btn_start_demo))
                                    }
                                }
                            },
                        )
                        AnimatedVisibility(
                            visible = showcaseIndex >= 0,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onStepShowcase(-1) },
                                    enabled = showcaseIndex > 0,
                                    modifier = Modifier.weight(1f),
                                    insideMargin = PaddingValues(vertical = 8.dp),
                                ) {
                                    Text(stringResource(R.string.btn_prev_step))
                                }
                                Button(
                                    onClick = { onStepShowcase(1) },
                                    enabled = showcaseIndex + 1 < showcaseTotal,
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                    modifier = Modifier.weight(1f),
                                    insideMargin = PaddingValues(vertical = 8.dp),
                                ) {
                                    Text(stringResource(R.string.btn_next_step))
                                }
                                Button(
                                    onClick = onStopShowcase,
                                    modifier = Modifier.weight(1f),
                                    insideMargin = PaddingValues(vertical = 8.dp),
                                ) {
                                    Text(stringResource(R.string.btn_stop_demo))
                                }
                            }
                        }
                        BasicComponent(
                            title = stringResource(R.string.export_debug_log_title),
                            summary = if (collectingDebugLog) {
                                stringResource(R.string.export_debug_log_collecting)
                            } else {
                                stringResource(R.string.export_debug_log_summary)
                            },
                            onClick = onExportDebugLog,
                        )
                        BasicComponent(
                            title = stringResource(R.string.dump_capture_title),
                            summary = dumpResult.ifEmpty { stringResource(R.string.dump_capture_summary) },
                            onClick = onDumpCapture,
                        )
                        SwitchPreference(
                            title = stringResource(R.string.pref_mock_loc_debug),
                            summary = stringResource(R.string.pref_mock_loc_debug_summary),
                            checked = mockLocDebug,
                            onCheckedChange = onToggleMockLocDebug,
                        )
                    }
                }
            }

            // 6. About & Open-Source Credits
            if (!embedded) item(key = "about") {
                SmallTitle(text = stringResource(R.string.section_about))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        BasicComponent(
                            title = stringResource(R.string.about_version_title, BuildConfig.VERSION_NAME),
                            summary = stringResource(R.string.about_license_summary),
                            onClick = onOpenReleases,
                        )
                        val amapSupport = DebugReport.checkAmapVersion(amapVersionName)
                        val supportedAmapSummary = when {
                            !amapInstalled || amapVersionName.isEmpty() ->
                                stringResource(R.string.about_supported_amap_missing)
                            amapSupport == DebugReport.AmapSupport.UNSUPPORTED ->
                                stringResource(R.string.about_supported_amap_unsupported, amapVersionName)
                            else ->
                                stringResource(R.string.about_supported_amap_installed, amapVersionName)
                        }
                        BasicComponent(
                            title = stringResource(R.string.about_supported_amap_title),
                            summary = supportedAmapSummary,
                        )
                        val currentLangLabel = when (appLanguageTag) {
                            "zh-CN" -> stringResource(R.string.language_zh)
                            "en" -> stringResource(R.string.language_en)
                            else -> stringResource(R.string.language_follow_system)
                        }
                        BasicComponent(
                            title = stringResource(R.string.pref_language),
                            summary = currentLangLabel,
                            onClick = { showLanguageDialog = true },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.pref_auto_check_update),
                            summary = stringResource(R.string.pref_auto_check_update_summary),
                            checked = autoCheckUpdate,
                            onCheckedChange = onToggleAutoCheckUpdate,
                        )
                        BasicComponent(
                            title = stringResource(R.string.check_update_title),
                            summary = updateSummary.ifEmpty { stringResource(R.string.check_update_summary) },
                            onClick = onCheckUpdate,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScopeStatusMiniCard(
    title: String,
    ok: Boolean,
    statusText: String,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (ok) Color(0xFF28C76F) else Color(0xFFF59E0B)
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                fontWeight = FontWeight.SemiBold,
                style = MiuixTheme.textStyles.body2,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = statusText,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun UpdateAvailableDialog(
    release: UpdateChecker.ReleaseInfo,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
) {
    var posterBitmap by remember(release.posterUrl) { mutableStateOf<Bitmap?>(null) }
    var showFullPoster by remember { mutableStateOf(false) }
    LaunchedEffect(release.posterUrl) {
        posterBitmap = release.posterUrl?.let { UpdateChecker.fetchPoster(it) }
    }

    if (showFullPoster && posterBitmap != null) {
        Dialog(
            onDismissRequest = { showFullPoster = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.92f))
                    .clickable { showFullPoster = false }
                    .padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                posterBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Card(modifier = Modifier.fillMaxWidth(0.92f)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.update_dialog_title, release.version),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.update_dialog_notes_header),
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                val formattedNotes = remember(release.body) {
                    UpdateChecker.formatReleaseNotes(release.body)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (posterBitmap != null) 520.dp else 280.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    posterBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showFullPoster = true },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .padding(12.dp),
                    ) {
                        Text(
                            text = formattedNotes.ifEmpty { stringResource(R.string.update_dialog_empty_notes) },
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_update_later))
                    }
                    Button(
                        onClick = onDownload,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_update_download))
                    }
                }
            }
        }
    }
}

@Composable
private fun DebugLogDialog(
    reportText: String,
    statusMessage: String,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onSave: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.debug_dialog_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                        .padding(10.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = reportText,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                if (statusMessage.isNotEmpty()) {
                    Text(
                        text = statusMessage,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onCopy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_copy_log))
                    }
                    Button(
                        onClick = onSave,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_save_log))
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguagePickerDialog(
    currentTag: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val options = listOf(
        "" to stringResource(R.string.language_follow_system),
        "zh-CN" to stringResource(R.string.language_zh),
        "en" to stringResource(R.string.language_en),
    )
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.language_dialog_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                options.forEach { (tag, label) ->
                    val selected = tag == currentTag
                    Button(
                        onClick = { onSelect(tag) },
                        colors = if (selected) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(label)
                    }
                }
            }
        }
    }
}

@Composable
private fun RestartConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.restart_confirm_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.restart_confirm_body),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_cancel))
                    }
                    Button(
                        onClick = onConfirm,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.btn_confirm))
                    }
                }
            }
        }
    }
}

@Composable
private fun RefreshGlyph(color: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = 2.dp.toPx()
        val inset = 2.5.dp.toPx()
        drawArc(
            color = color,
            startAngle = -55f,
            sweepAngle = 285f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        val ax = size.width - inset - 1.5.dp.toPx()
        val ay = inset + 3.2.dp.toPx()
        drawLine(color, Offset(ax - 4.dp.toPx(), ay), Offset(ax, ay), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(ax, ay - 4.dp.toPx()), Offset(ax, ay), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun RestartGlyph(color: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = 2.dp.toPx()
        val inset = 2.5.dp.toPx()
        drawArc(
            color = color,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(
            color = color,
            start = Offset(size.width / 2f, inset - 0.5.dp.toPx()),
            end = Offset(size.width / 2f, size.height / 2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
