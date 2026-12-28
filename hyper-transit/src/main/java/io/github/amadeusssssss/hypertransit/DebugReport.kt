package io.github.amadeusssssss.hypertransit

/**
 * Pure formatting helpers for activation state resolution and one-tap diagnostic log reports.
 */
object DebugReport {

    enum class ActivationState {
        ACTIVE_FULL,
        ACTIVE_SCOPES_ONLY,
        INACTIVE,
    }

    enum class AmapSupport {
        SUPPORTED,
        UNSUPPORTED,
        UNKNOWN,
    }

    fun checkAmapVersion(versionName: String): AmapSupport {
        val trimmed = versionName.trim()
        if (trimmed.isEmpty()) return AmapSupport.UNKNOWN
        if (trimmed == "17.00.0.2005") return AmapSupport.SUPPORTED
        val match = Regex("^(\\d+)\\.(\\d+)").find(trimmed) ?: return AmapSupport.UNKNOWN
        val major = match.groupValues[1].toIntOrNull() ?: return AmapSupport.UNKNOWN
        val minor = match.groupValues[2].toIntOrNull() ?: return AmapSupport.UNKNOWN
        return if (major > 17 || (major == 17 && minor >= 3)) {
            AmapSupport.SUPPORTED
        } else {
            AmapSupport.UNSUPPORTED
        }
    }

    data class Snapshot(
        val generatedAt: String,
        val moduleVersion: String,
        val moduleVersionCode: Int,
        val packageName: String,
        val manufacturer: String,
        val model: String,
        val device: String,
        val androidRelease: String,
        val sdkInt: Int,
        val osVersion: String,
        val buildDisplay: String,
        val amapVersion: String,
        val sysuiVersion: String,
        val hmcVersion: String,
        val apiVersion: Int,
        val frameworkName: String,
        val frameworkVersion: String,
        val remotePrefsReady: Boolean,
        val prefsSummary: String,
        val sysuiPing: String,
        val sysuiStatus: String,
        val sysuiLog: String,
        val amapPing: String,
        val amapStatus: String,
        val amapLog: String,
    )

    fun resolveActivation(apiVersion: Int, amapOk: Boolean, sysuiOk: Boolean): ActivationState = when {
        amapOk && sysuiOk && apiVersion > 0 -> ActivationState.ACTIVE_FULL
        amapOk && sysuiOk -> ActivationState.ACTIVE_SCOPES_ONLY
        else -> ActivationState.INACTIVE
    }

    fun buildReport(s: Snapshot): String = buildString {
        appendLine("=== Hyper Transit Island Debug Report ===")
        appendLine("generatedAt: ${s.generatedAt}")
        appendLine("module: ${s.packageName} v${s.moduleVersion} (${s.moduleVersionCode})")
        appendLine("activation: ${resolveActivation(s.apiVersion, s.amapPing.startsWith("ok|"), s.sysuiPing.startsWith("ok|"))}")
        appendLine()
        appendLine("[Environment]")
        appendLine("device: ${s.manufacturer} ${s.model} (${s.device})")
        appendLine("android: ${s.androidRelease} (SDK ${s.sdkInt})")
        appendLine("osVersion: ${s.osVersion.ifBlank { "(unknown)" }}")
        appendLine("buildDisplay: ${s.buildDisplay.ifBlank { "(unknown)" }}")
        appendLine()
        appendLine("[Installed Packages]")
        appendLine("amap (${TransitContract.PKG_AMAP}): ${s.amapVersion}")
        appendLine("systemui (${TransitContract.PKG_SYSUI}): ${s.sysuiVersion}")
        appendLine("hmc (${TransitContract.PKG_HMC}): ${s.hmcVersion}")
        appendLine()
        appendLine("[Xposed Service & Prefs]")
        appendLine("apiVersion: ${s.apiVersion}")
        appendLine("framework: ${s.frameworkName.ifBlank { "(unbound)" }} ${s.frameworkVersion}".trimEnd())
        appendLine("remotePrefsReady: ${s.remotePrefsReady}")
        appendLine("prefs: ${s.prefsSummary}")
        appendLine()
        appendLine("[SystemUI Probe]")
        appendLine("ping: ${s.sysuiPing.ifBlank { EMPTY }}")
        appendLine(s.sysuiStatus.ifBlank { EMPTY })
        appendLine()
        appendLine("[SystemUI Memory Log]")
        appendLine(s.sysuiLog.ifBlank { EMPTY })
        appendLine()
        appendLine("[Amap Probe]")
        appendLine("ping: ${s.amapPing.ifBlank { EMPTY }}")
        appendLine(s.amapStatus.ifBlank { EMPTY })
        appendLine()
        appendLine("[Amap Memory Log]")
        appendLine(s.amapLog.ifBlank { EMPTY })
    }.trimEnd() + "\n"

    fun readSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java, String::class.java)
        (method.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")

    private const val EMPTY = "(no response / empty)"
}
