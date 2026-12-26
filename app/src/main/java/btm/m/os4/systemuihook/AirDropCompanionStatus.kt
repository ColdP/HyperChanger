// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.Intent
import android.os.Build
import android.system.Os
import java.io.File
import java.net.NetworkInterface

internal enum class AirDropReadinessTier {
    RADIO_ACTIVE,
    COMPANION_READY,
    QUICK_SHARE_READY,
    UI_ONLY,
    INACTIVE,
}

internal data class AirDropEnvironmentStatus(
    val device: String,
    val sdkInt: Int,
    val kernelRelease: String,
    val platformSupported: Boolean,
    val companionInstalled: Boolean,
    val exclusiveActive: Boolean,
    val wonderEnabled: String?,
    val xosServiceRegistered: Boolean,
    val xos0Up: Boolean,
    val moseyProviderAvailable: Boolean,
    val radioStatus: String?,
    val readiness: AirDropReadinessTier,
)

private val AIRDROP_SUPPORTED_DEVICES = setOf("pandora", "pudding", "popsicle", "nezha", "myron")
private const val AIRDROP_EXPECTED_SDK = 37
private const val XOS_BINDER_SERVICE = "com.domestic.xoscomm.IDomesticXOsComm/default"
private const val MOSEY_PACKAGE = "com.google.android.mosey"
private const val MOSEY_SHARING_PROVIDER_ACTION = "com.google.android.nearby.SHARING_PROVIDER"
private const val WONDER_ENABLE_PATH = "/proc/sys/net/wonder/wonder_enable"
private const val XOS_RADIO_STATUS_PATH = "/data/local/tmp/xos/native/status"

internal fun isAirDropKernelCompatible(release: String): Boolean {
    val normalized = release.removeSuffix("-dirty")
    return normalized == "6.12.69-4k" ||
        normalized.startsWith("6.12.69-4k-") ||
        (normalized.startsWith("6.12.69-") && (normalized.endsWith("-4k") || normalized.contains("-4k-")))
}

internal fun readSystemPropertySafe(name: String, default: String = ""): String = runCatching {
    val props = Class.forName("android.os.SystemProperties", false, null)
    val get = props.getDeclaredMethod("get", String::class.java, String::class.java)
    get.invoke(null, name, default) as? String ?: default
}.getOrDefault(default)

private fun checkXosBinderRegistered(): Boolean = runCatching {
    val sm = Class.forName("android.os.ServiceManager", false, null)
    val check = sm.getDeclaredMethod("checkService", String::class.java)
    check.invoke(null, XOS_BINDER_SERVICE) != null
}.getOrDefault(false)

private fun readFirstLineSafe(path: String): String? = runCatching {
    val file = File(path)
    if (!file.canRead()) return@runCatching null
    file.useLines { it.firstOrNull()?.trim()?.takeIf { line -> line.isNotEmpty() } }
}.getOrNull()

private fun checkMoseyProvider(context: Context): Boolean = runCatching {
    val query = Intent(MOSEY_SHARING_PROVIDER_ACTION).setPackage(MOSEY_PACKAGE)
    context.packageManager.queryIntentServices(query, 0).any { resolved ->
        val info = resolved.serviceInfo
        info != null && info.packageName == MOSEY_PACKAGE && info.enabled && info.exported
    }
}.getOrDefault(false)

/** Read-only probe executed on Dispatchers.IO; never mutates system state or restarts services. */
internal fun probeAirDropEnvironment(
    context: Context,
    settings: AirDropSettings,
): AirDropEnvironmentStatus {
    val device = Build.DEVICE.orEmpty()
    val sdkInt = Build.VERSION.SDK_INT
    val kernelRelease = runCatching { Os.uname().release.orEmpty() }.getOrDefault("")
    val platformSupported = device in AIRDROP_SUPPORTED_DEVICES &&
        sdkInt == AIRDROP_EXPECTED_SDK &&
        isAirDropKernelCompatible(kernelRelease)

    val companionInstalled = readSystemPropertySafe("sys.xos.companion", "") == "1"
    val exclusiveActive = readSystemPropertySafe("sys.xos.exclusive", "") == "1"
    val wonderEnabled = readFirstLineSafe(WONDER_ENABLE_PATH)
    val xosServiceRegistered = checkXosBinderRegistered()
    val xos0Up = runCatching { NetworkInterface.getByName("xos0")?.isUp == true }.getOrDefault(false)
    val moseyProviderAvailable = checkMoseyProvider(context)
    val radioStatus = readFirstLineSafe(XOS_RADIO_STATUS_PATH)

    val readiness = when {
        xos0Up || (exclusiveActive && radioStatus.equals("ACTIVE", ignoreCase = true)) ->
            AirDropReadinessTier.RADIO_ACTIVE
        (companionInstalled || xosServiceRegistered) && wonderEnabled == "1" ->
            AirDropReadinessTier.COMPANION_READY
        moseyProviderAvailable ->
            AirDropReadinessTier.QUICK_SHARE_READY
        settings.forceEnable ->
            AirDropReadinessTier.UI_ONLY
        else ->
            AirDropReadinessTier.INACTIVE
    }

    return AirDropEnvironmentStatus(
        device = device,
        sdkInt = sdkInt,
        kernelRelease = kernelRelease,
        platformSupported = platformSupported,
        companionInstalled = companionInstalled,
        exclusiveActive = exclusiveActive,
        wonderEnabled = wonderEnabled,
        xosServiceRegistered = xosServiceRegistered,
        xos0Up = xos0Up,
        moseyProviderAvailable = moseyProviderAvailable,
        radioStatus = radioStatus,
        readiness = readiness,
    )
}
