package io.github.amadeusssssss.hypertransit.transit

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.Process
import io.github.amadeusssssss.hypertransit.BuildConfig
import io.github.amadeusssssss.hypertransit.TransitContract
import io.github.amadeusssssss.hypertransit.Xp
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Host entry inside 高德地图 (`com.autonavi.minimap`).
 *
 * Captures 高德's Application context and class loader, loads initial preferences from
 * RemotePreferences, registers the module's probe / exit / settings-sync receiver, and
 * installs [AmapTransitShare].
 */
internal object AmapHost {

    private const val TAG = "HTHost: "
    private val registered = AtomicBoolean(false)

    @Volatile private var appCtx: Context? = null
    @Volatile private var appLoader: ClassLoader? = null

    fun context(): Context? = appCtx
    fun loader(): ClassLoader? = appLoader

    fun handle(cl: ClassLoader) {
        appLoader = cl
        try {
            val instr = Xp.findClass("android.app.Instrumentation", cl)
            Xp.hookAll("ht.host.app_create", instr, "callApplicationOnCreate") { chain ->
                val out = chain.proceed()
                try {
                    val app = chain.args[0] as Application
                    if (Application.getProcessName() == TransitContract.PKG_AMAP) {
                        onAppReady(app)
                    }
                } catch (t: Throwable) {
                    Xp.w(TAG + "application hook callback failed: $t")
                }
                out
            }
        } catch (t: Throwable) {
            Xp.w(TAG + "application hook failed: $t")
        }
        AmapMockLocation.install()
        AmapTransitShare.handle(cl)
    }

    private fun onAppReady(app: Application) {
        appCtx = app
        applyInitialPrefs()
        if (!registered.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(TransitContract.ACTION_AMAP_PROBE)
            addAction(TransitContract.ACTION_RIDE_EXIT)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    TransitContract.ACTION_RIDE_EXIT -> {
                        val why = i.getStringExtra("why") ?: "exit"
                        AmapTransitShare.probe("exited", why)
                    }
                    TransitContract.ACTION_AMAP_PROBE -> {
                        handleProbe(i, this)
                    }
                }
            }
        }
        app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        Xp.log(TAG + "receiver registered in ${TransitContract.PKG_AMAP}")
    }

    private fun applyInitialPrefs() {
        val prefs = Xp.prefs() ?: return
        runCatching {
            val enabled = prefs.getBoolean(TransitContract.KEY_ENABLED, true)
            val waitCountdown = prefs.getBoolean(TransitContract.KEY_WAIT_COUNTDOWN, false)
            val takeoverHmc = prefs.getBoolean(TransitContract.KEY_TAKEOVER_HMC, true)
            val mockDebug = prefs.getBoolean(TransitContract.KEY_MOCK_LOC_DEBUG, false)
            val rearCard = prefs.getBoolean(TransitContract.KEY_REAR_CARD, false)
            AmapTransitIsland.takeoverHmc = takeoverHmc
            AmapTransitIsland.rearCardEnabled = rearCard
            AmapTransitFocus.waitCountdownInPill = waitCountdown
            AmapMockLocation.setDebugEnabled(mockDebug)
            if (!enabled) AmapTransitShare.setEnabled(false)
        }.onFailure { t -> Xp.w(TAG + "failed to read prefs: $t") }
    }

    private fun handleProbe(i: Intent, receiver: BroadcastReceiver) {
        if (i.hasExtra(TransitContract.KEY_ENABLED)) {
            AmapTransitShare.setEnabled(i.getBooleanExtra(TransitContract.KEY_ENABLED, true))
        }
        if (i.hasExtra(TransitContract.KEY_WAIT_COUNTDOWN)) {
            AmapTransitShare.setWaitCountdown(i.getBooleanExtra(TransitContract.KEY_WAIT_COUNTDOWN, false))
        }
        if (i.hasExtra(TransitContract.KEY_TAKEOVER_HMC)) {
            AmapTransitIsland.takeoverHmc = i.getBooleanExtra(TransitContract.KEY_TAKEOVER_HMC, true)
        }
        if (i.hasExtra(TransitContract.KEY_MOCK_LOC_DEBUG)) {
            AmapMockLocation.setDebugEnabled(i.getBooleanExtra(TransitContract.KEY_MOCK_LOC_DEBUG, false))
        }
        if (i.hasExtra(TransitContract.KEY_REAR_CARD)) {
            AmapTransitIsland.rearCardEnabled = i.getBooleanExtra(TransitContract.KEY_REAR_CARD, false)
        }
        val op = i.getStringExtra("transit")
        val out = when (op) {
            "ping" -> "ok|${BuildConfig.VERSION_NAME}|pid=${Process.myPid()}"
            "log" -> {
                val grep = i.getStringExtra("grep") ?: ""
                val max = i.getIntExtra("max", 40)
                Xp.tail(grep, max)
            }
            "mock_allow" -> {
                if (i.hasExtra("on")) {
                    val on = i.getBooleanExtra("on", false)
                    if (on && !AmapMockLocation.debugEnabled) {
                        "mock_allow|err|disabled"
                    } else {
                        if (on) {
                            AmapMockLocation.allowMock = true
                        } else {
                            AmapMockLocation.clear()
                        }
                        Xp.log(TAG + "mock_allow=$on")
                        "mock_allow=${AmapMockLocation.allowMock}"
                    }
                } else {
                    "mock_allow=${AmapMockLocation.allowMock}"
                }
            }
            "mock_loc" -> {
                if (i.getBooleanExtra("clear", false)) {
                    val res = AmapMockLocation.clear()
                    Xp.log(TAG + res)
                    res
                } else {
                    val lat = i.getStringExtra("lat")?.toDoubleOrNull()
                    val lon = i.getStringExtra("lon")?.toDoubleOrNull()
                    val speed = i.getStringExtra("speed")?.toFloatOrNull() ?: 8.0f
                    val bearing = i.getStringExtra("bearing")?.toFloatOrNull() ?: 0.0f
                    if (lat != null && lon != null) {
                        AmapMockLocation.inject(lat, lon, speed, bearing)
                    } else {
                        "mock_loc|err|bad_args"
                    }
                }
            }
            "status" -> statusSummary()
            null -> statusSummary()
            else -> AmapTransitShare.probe(op, i.getStringExtra("json") ?: "")
        }
        if (receiver.isOrderedBroadcast) receiver.setResultData(out)
    }

    private fun statusSummary(): String = buildString {
        append("version=").append(BuildConfig.VERSION_NAME)
        append(" pid=").append(Process.myPid())
        append(" takeoverHmc=").append(AmapTransitIsland.takeoverHmc)
        append(" waitCountdown=").append(AmapTransitFocus.waitCountdownInPill)
        append(" mockDebug=").append(AmapMockLocation.debugEnabled)
        append(" mockListeners=").append(AmapMockLocation.listenerCount())
        append('\n').append(AmapTransitShare.describe())
    }

    fun mainHandler(): Handler = Handler(Looper.getMainLooper())
}
