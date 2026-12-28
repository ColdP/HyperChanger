package io.github.amadeusssssss.hypertransit.transit

import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.TelephonyManager
import io.github.amadeusssssss.hypertransit.Xp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * In-process debug location injector inside 高德地图 (`com.autonavi.minimap`).
 *
 * Completely dormant unless activated via `AMAP_PROBE --es transit mock_loc ...`
 * (or `mock_allow`). Hooks `LocationManager` listeners, `getLastKnownLocation`,
 * mock-location flags, and Wi-Fi / cell scans while an injected location is active
 * so indoor real-device testing is not pulled back by Xiaomi GTO or Wi-Fi fixes.
 */
internal object AmapMockLocation {

    private const val TAG = "HTMockLoc: "

    private data class Entry(
        val listener: LocationListener,
        val provider: String,
        val looper: Looper?,
        val executor: Executor?,
    )

    private val listeners = ConcurrentHashMap<LocationListener, Entry>()

    @Volatile var debugEnabled = false
        private set
    @Volatile var allowMock = false
    @Volatile private var activeLoc: Location? = null

    fun setDebugEnabled(enabled: Boolean) {
        debugEnabled = enabled
        if (!enabled) clear()
    }

    fun listenerCount(): Int = listeners.size

    fun install() {
        for (method in arrayOf("isMock", "isFromMockProvider")) {
            runCatching {
                Xp.hookAll("ht.mock.$method", Location::class.java, method) { chain ->
                    if (allowMock || activeLoc != null) false else chain.proceed()
                }
            }.onFailure { t -> Xp.d(TAG + "$method hook skipped: $t") }
        }

        runCatching {
            Xp.hookAll("ht.mock.req_loc", LocationManager::class.java, "requestLocationUpdates") { chain ->
                var listener: LocationListener? = null
                var provider = LocationManager.GPS_PROVIDER
                var foundProvider = false
                var looper: Looper? = null
                var executor: Executor? = null
                for (arg in chain.args) {
                    when (arg) {
                        is LocationListener -> listener = arg
                        is String -> if (!foundProvider) {
                            provider = arg
                            foundProvider = true
                        }
                        is Looper -> looper = arg
                        is Executor -> executor = arg
                    }
                }
                if (listener != null) {
                    listeners[listener] = Entry(listener, provider, looper, executor)
                }
                chain.proceed()
            }
        }.onFailure { t -> Xp.w(TAG + "requestLocationUpdates hook failed: $t") }

        runCatching {
            Xp.hookAll("ht.mock.rem_loc", LocationManager::class.java, "removeUpdates") { chain ->
                for (arg in chain.args) {
                    if (arg is LocationListener) {
                        listeners.remove(arg)
                    }
                }
                chain.proceed()
            }
        }.onFailure { t -> Xp.w(TAG + "removeUpdates hook failed: $t") }

        runCatching {
            Xp.hookAll("ht.mock.last_loc", LocationManager::class.java, "getLastKnownLocation") { chain ->
                val cur = activeLoc
                if (cur != null) {
                    val reqProvider = chain.args.firstOrNull { it is String } as? String
                    Location(cur).apply {
                        provider = reqProvider ?: LocationManager.GPS_PROVIDER
                    }
                } else {
                    chain.proceed()
                }
            }
        }.onFailure { t -> Xp.w(TAG + "getLastKnownLocation hook failed: $t") }

        runCatching {
            Xp.hookAll("ht.mock.wifi_scan", WifiManager::class.java, "getScanResults") { chain ->
                if (activeLoc != null) emptyList<Any>() else chain.proceed()
            }
        }.onFailure { t -> Xp.d(TAG + "WifiManager.getScanResults hook skipped: $t") }

        runCatching {
            Xp.hookAll("ht.mock.cell_info", TelephonyManager::class.java, "getAllCellInfo") { chain ->
                if (activeLoc != null) emptyList<Any>() else chain.proceed()
            }
        }.onFailure { t -> Xp.d(TAG + "TelephonyManager.getAllCellInfo hook skipped: $t") }
    }

    fun inject(lat: Double, lon: Double, speed: Float, bearing: Float): String {
        if (!debugEnabled) return "mock_loc|err|disabled"
        val loc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lon
            accuracy = 3.0f
            altitude = 15.0
            this.speed = speed
            this.bearing = bearing
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            extras = Bundle().apply { putInt("satellites", 12) }
        }
        allowMock = true
        activeLoc = loc

        for (entry in listeners.values) {
            val copy = Location(loc).apply {
                provider = if (entry.provider == LocationManager.NETWORK_PROVIDER) {
                    LocationManager.NETWORK_PROVIDER
                } else {
                    LocationManager.GPS_PROVIDER
                }
            }
            val dispatch = Runnable {
                runCatching { entry.listener.onLocationChanged(copy) }
                    .onFailure { t -> Xp.d(TAG + "dispatch failed: $t") }
            }
            val exec = entry.executor
            if (exec != null) {
                runCatching { exec.execute(dispatch) }
            } else {
                Handler(entry.looper ?: Looper.getMainLooper()).post(dispatch)
            }
        }
        return "mock_loc|ok|listeners=${listeners.size}|lat=$lat|lon=$lon"
    }

    fun clear(): String {
        activeLoc = null
        allowMock = false
        return "mock_loc|cleared"
    }
}
