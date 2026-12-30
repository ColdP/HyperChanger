// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED = "lockscreen_clock_tilt_3d_enabled"

/**
 * Module-level switch for the 3D Tilted Clock feature.
 * Only controls whether the hook is active and whether the editor toggle/sliders are injected.
 * Per-wallpaper enable/disable state and 3D tilt parameters live inside ClockInfo.extraFlag.
 */
internal data class LockscreenClockTiltSettings(
    val enabled: Boolean = false,
)

internal fun readLockscreenClockTiltSettings(p: SharedPreferences): LockscreenClockTiltSettings =
    LockscreenClockTiltSettings(
        enabled = p.getBoolean(KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED, false),
    )

internal fun isClockTilt3dModuleEnabled(preferences: SharedPreferences?): Boolean =
    preferences?.getBoolean(KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED, false) == true

internal fun completeLockscreenClockTiltPreset(values: JSONObject) {
    if (!values.has(KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
}

internal class LockscreenClockTiltSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: LockscreenClockTiltSettings = readLockscreenClockTiltSettings(local)
        private set

    fun reload() {
        settings = readLockscreenClockTiltSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = if (local.contains(KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED)) {
            readLockscreenClockTiltSettings(local)
        } else {
            readLockscreenClockTiltSettings(remote)
        }
        write(local, settings)
        write(remote, settings)
    }

    fun update(
        service: XposedService?,
        transform: (LockscreenClockTiltSettings) -> LockscreenClockTiltSettings,
    ) {
        val updated = transform(settings)
        settings = updated
        write(local, updated)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, updated) }
    }

    private fun write(p: SharedPreferences, value: LockscreenClockTiltSettings) {
        p.edit()
            .putBoolean(KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED, value.enabled)
            .apply()
    }
}

/**
 * Per-wallpaper 3D tilt parameters packed into bits 11..27 of ClockInfo.extraFlag.
 * - yawIndex:   0..60 -> -45.0° .. +45.0° (step 1.5°), default 46 (+24.0°)
 * - slopeIndex: 0..60 -> -30.0° .. +30.0° (step 1.0°), default 40 (+10.0°)
 * - depthIndex: 0..20 ->   0%   ..  100%  (step 5%),   default  7 (35%)
 */
internal data class ClockTilt3dParams(
    val yawIndex: Int = DEFAULT_YAW_INDEX,
    val slopeIndex: Int = DEFAULT_SLOPE_INDEX,
    val depthIndex: Int = DEFAULT_DEPTH_INDEX,
) {
    fun normalized(): ClockTilt3dParams = ClockTilt3dParams(
        yawIndex = yawIndex.coerceIn(0, MAX_YAW_INDEX),
        slopeIndex = slopeIndex.coerceIn(0, MAX_SLOPE_INDEX),
        depthIndex = depthIndex.coerceIn(0, MAX_DEPTH_INDEX),
    )

    val yawDeg: Float
        get() = (yawIndex.coerceIn(0, MAX_YAW_INDEX) - CENTER_YAW_INDEX) * YAW_STEP_DEG

    val slopeDeg: Float
        get() = (slopeIndex.coerceIn(0, MAX_SLOPE_INDEX) - CENTER_SLOPE_INDEX) * SLOPE_STEP_DEG

    val depthNorm: Float
        get() = depthIndex.coerceIn(0, MAX_DEPTH_INDEX) / MAX_DEPTH_INDEX.toFloat()

    val depthPercent: Int
        get() = (depthIndex.coerceIn(0, MAX_DEPTH_INDEX) * 5)

    val signature: Int
        get() = ((yawIndex.coerceIn(0, MAX_YAW_INDEX) and 0x3F)) or
            ((slopeIndex.coerceIn(0, MAX_SLOPE_INDEX) and 0x3F) shl 6) or
            ((depthIndex.coerceIn(0, MAX_DEPTH_INDEX) and 0x1F) shl 12)

    companion object {
        const val MAX_YAW_INDEX = 60
        const val CENTER_YAW_INDEX = 30
        const val DEFAULT_YAW_INDEX = 46 // +24.0°
        const val YAW_STEP_DEG = 1.5f

        const val MAX_SLOPE_INDEX = 60
        const val CENTER_SLOPE_INDEX = 30
        const val DEFAULT_SLOPE_INDEX = 40 // +10.0°
        const val SLOPE_STEP_DEG = 1.0f

        const val MAX_DEPTH_INDEX = 20
        const val DEFAULT_DEPTH_INDEX = 7 // 35%

        fun yawDegToIndex(deg: Float): Int =
            (CENTER_YAW_INDEX + (deg / YAW_STEP_DEG)).toInt().coerceIn(0, MAX_YAW_INDEX)

        fun slopeDegToIndex(deg: Float): Int =
            (CENTER_SLOPE_INDEX + (deg / SLOPE_STEP_DEG)).toInt().coerceIn(0, MAX_SLOPE_INDEX)
    }
}

/**
 * Bit-packing layout inside native ClockInfo.extraFlag / ClockBean.extraFlag.
 * Bits 0..7 are reserved for OEM (e.g., bit 0 = graffiti hidden doodle).
 */
internal object LockscreenClockExtraFlags {
    const val EXTRA_FLAG_AVOIDANCE = 1 shl 8       // 0x00000100
    const val EXTRA_FLAG_TILT_3D = 1 shl 9         // 0x00000200
    const val EXTRA_FLAG_TILT_CUSTOM = 1 shl 10    // 0x00000400
    const val EXTRA_FLAG_COMPONENT_ROW_FOLLOW_TILT = 1 shl 28 // 0x10000000
    const val EXTRA_FLAG_FULL_AOD_KEEP_TILT = 1 shl 29         // 0x20000000

    private const val YAW_SHIFT = 11
    private const val YAW_MASK = 0x3F
    private const val SLOPE_SHIFT = 17
    private const val SLOPE_MASK = 0x3F
    private const val DEPTH_SHIFT = 23
    private const val DEPTH_MASK = 0x1F

    private const val TILT_PARAMS_CLEAR_MASK =
        ((YAW_MASK shl YAW_SHIFT) or (SLOPE_MASK shl SLOPE_SHIFT) or (DEPTH_MASK shl DEPTH_SHIFT)).inv()

    fun isAvoidanceEnabled(extraFlag: Int): Boolean =
        (extraFlag and EXTRA_FLAG_AVOIDANCE) != 0

    fun withAvoidance(extraFlag: Int, enabled: Boolean): Int =
        if (enabled) extraFlag or EXTRA_FLAG_AVOIDANCE else extraFlag and EXTRA_FLAG_AVOIDANCE.inv()

    fun isTilt3dEnabled(extraFlag: Int): Boolean =
        (extraFlag and EXTRA_FLAG_TILT_3D) != 0

    fun withTilt3d(extraFlag: Int, enabled: Boolean): Int =
        if (enabled) extraFlag or EXTRA_FLAG_TILT_3D else extraFlag and EXTRA_FLAG_TILT_3D.inv()

    fun hasCustomTiltParams(extraFlag: Int): Boolean =
        (extraFlag and EXTRA_FLAG_TILT_CUSTOM) != 0

    fun isComponentRowFollowTilt(extraFlag: Int): Boolean =
        (extraFlag and EXTRA_FLAG_COMPONENT_ROW_FOLLOW_TILT) != 0

    fun withComponentRowFollowTilt(extraFlag: Int, enabled: Boolean): Int =
        if (enabled) extraFlag or EXTRA_FLAG_COMPONENT_ROW_FOLLOW_TILT
        else extraFlag and EXTRA_FLAG_COMPONENT_ROW_FOLLOW_TILT.inv()

    fun isFullAodKeepTilt(extraFlag: Int): Boolean =
        (extraFlag and EXTRA_FLAG_FULL_AOD_KEEP_TILT) != 0

    fun withFullAodKeepTilt(extraFlag: Int, enabled: Boolean): Int =
        if (enabled) extraFlag or EXTRA_FLAG_FULL_AOD_KEEP_TILT
        else extraFlag and EXTRA_FLAG_FULL_AOD_KEEP_TILT.inv()

    fun readTiltParams(extraFlag: Int): ClockTilt3dParams {
        if (!hasCustomTiltParams(extraFlag)) return ClockTilt3dParams()
        val yawIndex = (extraFlag ushr YAW_SHIFT) and YAW_MASK
        val slopeIndex = (extraFlag ushr SLOPE_SHIFT) and SLOPE_MASK
        val depthIndex = (extraFlag ushr DEPTH_SHIFT) and DEPTH_MASK
        return ClockTilt3dParams(yawIndex, slopeIndex, depthIndex).normalized()
    }

    fun withTiltParams(extraFlag: Int, params: ClockTilt3dParams): Int {
        val norm = params.normalized()
        var next = (extraFlag and TILT_PARAMS_CLEAR_MASK) or EXTRA_FLAG_TILT_CUSTOM
        next = next or ((norm.yawIndex and YAW_MASK) shl YAW_SHIFT)
        next = next or ((norm.slopeIndex and SLOPE_MASK) shl SLOPE_SHIFT)
        next = next or ((norm.depthIndex and DEPTH_MASK) shl DEPTH_SHIFT)
        return next
    }
}
