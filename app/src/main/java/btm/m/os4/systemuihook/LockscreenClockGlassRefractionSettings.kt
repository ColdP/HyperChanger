// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION = "lockscreen_clock_glass_refraction"
internal const val KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION_SYSTEM = "hyperchanger_lockscreen_clock_glass_refraction"
internal const val LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN = 0
internal const val LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX = 100
internal const val LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT = 33
internal const val LOCKSCREEN_CLOCK_GLASS_DEFAULT_IOR = 1.33f

internal const val KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT = "lockscreen_clock_glass_highlight"
internal const val KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_SYSTEM = "hyperchanger_lockscreen_clock_glass_highlight"
internal const val LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT = 50
internal const val LOCKSCREEN_CLOCK_GLASS_DEFAULT_HIGHLIGHT = 6.0f

internal const val KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE = "lockscreen_clock_shadow_stroke"
internal const val KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_SYSTEM = "hyperchanger_lockscreen_clock_shadow_stroke"
internal const val LOCKSCREEN_CLOCK_SHADOW_STROKE_DEFAULT = false

internal const val KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH = "lockscreen_clock_shadow_stroke_strength"
internal const val KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM = "hyperchanger_lockscreen_clock_shadow_stroke_strength"
internal const val LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT = 50

internal const val KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS = "lockscreen_clock_liquid_glass"
internal const val KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SYSTEM = "hyperchanger_lockscreen_clock_liquid_glass"
internal const val LOCKSCREEN_CLOCK_LIQUID_GLASS_DEFAULT = false

internal const val KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED = "lockscreen_clock_liquid_glass_selected"
internal const val KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_SYSTEM = "hyperchanger_lockscreen_clock_liquid_glass_selected"
internal const val LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_DEFAULT = false

internal data class ClockGlassOptics(
    val refractionIor: Float = LOCKSCREEN_CLOCK_GLASS_DEFAULT_IOR,
    val highlight: Float = LOCKSCREEN_CLOCK_GLASS_DEFAULT_HIGHLIGHT,
)

internal fun clockGlassRefractionToIor(progress: Int): Float {
    val clamped = progress.coerceIn(
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
    )
    return if (clamped == LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT) {
        LOCKSCREEN_CLOCK_GLASS_DEFAULT_IOR
    } else {
        clamped * 0.04f
    }
}

internal fun clockGlassHighlightToParam(progress: Int): Float =
    progress.coerceIn(
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
    ) * 0.12f

internal fun clockShadowStrokeWeightDp(progress: Int): Float =
    0.4f + 0.8f * (progress.coerceIn(0, 100) / 100f)

internal fun clockShadowStrokeOpacity(progress: Int): Float =
    0.15f + 0.68f * (progress.coerceIn(0, 100) / 100f)

internal data class LockscreenClockGlassRefractionSettings(
    val refraction: Int = LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT,
    val highlight: Int = LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT,
    val shadowStroke: Boolean = LOCKSCREEN_CLOCK_SHADOW_STROKE_DEFAULT,
    val shadowStrokeStrength: Int = LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT,
    val liquidGlass: Boolean = LOCKSCREEN_CLOCK_LIQUID_GLASS_DEFAULT,
    val liquidGlassSelected: Boolean = LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_DEFAULT,
) {
    val isLiquidGlassActive: Boolean
        get() = liquidGlass && liquidGlassSelected

    fun normalized(): LockscreenClockGlassRefractionSettings = copy(
        refraction = refraction.coerceIn(
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
        ),
        highlight = highlight.coerceIn(
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
        ),
        shadowStrokeStrength = shadowStrokeStrength.coerceIn(0, 100),
    )

    fun toOptics(): ClockGlassOptics = ClockGlassOptics(
        refractionIor = clockGlassRefractionToIor(refraction),
        highlight = clockGlassHighlightToParam(highlight),
    )
}

internal fun readLockscreenClockGlassRefractionSettings(
    p: SharedPreferences,
): LockscreenClockGlassRefractionSettings = LockscreenClockGlassRefractionSettings(
    refraction = p.getInt(
        KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION,
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT,
    ),
    highlight = p.getInt(
        KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT,
        LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT,
    ),
    shadowStroke = p.getBoolean(
        KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE,
        LOCKSCREEN_CLOCK_SHADOW_STROKE_DEFAULT,
    ),
    shadowStrokeStrength = p.getInt(
        KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH,
        LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT,
    ),
    liquidGlass = p.getBoolean(
        KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS,
        LOCKSCREEN_CLOCK_LIQUID_GLASS_DEFAULT,
    ),
    liquidGlassSelected = p.getBoolean(
        KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED,
        LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_DEFAULT,
    ),
).normalized()

internal fun completeLockscreenClockGlassRefractionPreset(values: JSONObject) {
    if (!values.has(KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION,
            JSONObject()
                .put("type", "int")
                .put("value", LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT,
            JSONObject()
                .put("type", "int")
                .put("value", LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE,
            JSONObject()
                .put("type", "boolean")
                .put("value", LOCKSCREEN_CLOCK_SHADOW_STROKE_DEFAULT),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH,
            JSONObject()
                .put("type", "int")
                .put("value", LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS,
            JSONObject()
                .put("type", "boolean")
                .put("value", LOCKSCREEN_CLOCK_LIQUID_GLASS_DEFAULT),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED,
            JSONObject()
                .put("type", "boolean")
                .put("value", LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_DEFAULT),
        )
    }
}

internal class LockscreenClockGlassRefractionSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: LockscreenClockGlassRefractionSettings = readLockscreenClockGlassRefractionSettings(local)
        private set

    fun reload() {
        settings = readLockscreenClockGlassRefractionSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        val hasLocal = local.contains(KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION) ||
            local.contains(KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT) ||
            local.contains(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE) ||
            local.contains(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH) ||
            local.contains(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS) ||
            local.contains(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED)
        settings = if (hasLocal) {
            readLockscreenClockGlassRefractionSettings(local)
        } else {
            readLockscreenClockGlassRefractionSettings(remote)
        }
        val sysRefraction = readLockscreenClockGlassRefractionSystemOrNull(context)
        val sysHighlight = readLockscreenClockGlassHighlightSystemOrNull(context)
        val sysShadowStroke = readLockscreenClockShadowStrokeSystemOrNull(context)
        val sysShadowStrength = readLockscreenClockShadowStrokeStrengthSystemOrNull(context)
        val sysLiquidGlass = readLockscreenClockLiquidGlassSystemOrNull(context)
        val sysLiquidGlassSelected = readLockscreenClockLiquidGlassSelectedSystemOrNull(context)
        if (
            sysRefraction != null ||
            sysHighlight != null ||
            sysShadowStroke != null ||
            sysShadowStrength != null ||
            sysLiquidGlass != null ||
            sysLiquidGlassSelected != null
        ) {
            settings = settings.copy(
                refraction = sysRefraction ?: settings.refraction,
                highlight = sysHighlight ?: settings.highlight,
                shadowStroke = sysShadowStroke ?: settings.shadowStroke,
                shadowStrokeStrength = sysShadowStrength ?: settings.shadowStrokeStrength,
                liquidGlass = sysLiquidGlass ?: settings.liquidGlass,
                liquidGlassSelected = sysLiquidGlassSelected ?: settings.liquidGlassSelected,
            ).normalized()
        }
        write(local, settings)
        write(remote, settings)
    }

    fun update(
        service: XposedService?,
        transform: (LockscreenClockGlassRefractionSettings) -> LockscreenClockGlassRefractionSettings,
    ) {
        val previous = settings
        val updated = transform(previous).normalized()
        settings = updated
        write(local, updated)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, updated) }
        if (previous.refraction != updated.refraction) {
            writeLockscreenClockGlassRefractionSystem(context, updated.refraction)
        }
        if (previous.highlight != updated.highlight) {
            writeLockscreenClockGlassHighlightSystem(context, updated.highlight)
        }
        if (previous.shadowStroke != updated.shadowStroke) {
            writeLockscreenClockShadowStrokeSystem(context, updated.shadowStroke)
        }
        if (previous.shadowStrokeStrength != updated.shadowStrokeStrength) {
            writeLockscreenClockShadowStrokeStrengthSystem(context, updated.shadowStrokeStrength)
        }
        if (previous.liquidGlass != updated.liquidGlass) {
            writeLockscreenClockLiquidGlassSystem(context, updated.liquidGlass)
        }
        if (previous.liquidGlassSelected != updated.liquidGlassSelected) {
            writeLockscreenClockLiquidGlassSelectedSystem(context, updated.liquidGlassSelected)
        }
    }

    private fun write(p: SharedPreferences, value: LockscreenClockGlassRefractionSettings) {
        p.edit()
            .putInt(KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION, value.refraction)
            .putInt(KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT, value.highlight)
            .putBoolean(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE, value.shadowStroke)
            .putInt(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH, value.shadowStrokeStrength)
            .putBoolean(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS, value.liquidGlass)
            .putBoolean(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED, value.liquidGlassSelected)
            .apply()
    }
}

internal fun readLockscreenClockGlassIntSystemOrNull(
    context: Context,
    systemKey: String,
): Int? = runCatching {
    val raw = Settings.System.getInt(context.contentResolver, systemKey, -1)
    if (raw in LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN..LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX) {
        raw
    } else {
        null
    }
}.getOrNull()

internal fun writeLockscreenClockGlassIntSystem(
    context: Context,
    systemKey: String,
    progress: Int,
    allowRootFallback: Boolean = true,
): Boolean {
    val clamped = progress.coerceIn(
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
        LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
    )
    val direct = runCatching {
        Settings.System.putInt(context.contentResolver, systemKey, clamped)
    }.getOrDefault(false)
    if (direct) return true
    if (!allowRootFallback) return false
    return runCatching {
        ModuleRoot.run("settings put system $systemKey $clamped", 4096).code == 0
    }.getOrDefault(false)
}

internal fun readLockscreenClockGlassBoolSystemOrNull(
    context: Context,
    systemKey: String,
): Boolean? = runCatching {
    when (Settings.System.getInt(context.contentResolver, systemKey, -1)) {
        0 -> false
        1 -> true
        else -> null
    }
}.getOrNull()

internal fun writeLockscreenClockGlassBoolSystem(
    context: Context,
    systemKey: String,
    enabled: Boolean,
    allowRootFallback: Boolean = true,
): Boolean {
    val value = if (enabled) 1 else 0
    val direct = runCatching {
        Settings.System.putInt(context.contentResolver, systemKey, value)
    }.getOrDefault(false)
    if (direct) return true
    if (!allowRootFallback) return false
    return runCatching {
        ModuleRoot.run("settings put system $systemKey $value", 4096).code == 0
    }.getOrDefault(false)
}

internal fun readLockscreenClockGlassRefractionSystemOrNull(context: Context): Int? =
    readLockscreenClockGlassIntSystemOrNull(context, KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION_SYSTEM)

internal fun writeLockscreenClockGlassRefractionSystem(
    context: Context,
    progress: Int,
    allowRootFallback: Boolean = true,
): Boolean = writeLockscreenClockGlassIntSystem(
    context,
    KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION_SYSTEM,
    progress,
    allowRootFallback,
)

internal fun readLockscreenClockGlassHighlightSystemOrNull(context: Context): Int? =
    readLockscreenClockGlassIntSystemOrNull(context, KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_SYSTEM)

internal fun writeLockscreenClockGlassHighlightSystem(
    context: Context,
    progress: Int,
    allowRootFallback: Boolean = true,
): Boolean = writeLockscreenClockGlassIntSystem(
    context,
    KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_SYSTEM,
    progress,
    allowRootFallback,
)

internal fun readLockscreenClockShadowStrokeSystemOrNull(context: Context): Boolean? =
    readLockscreenClockGlassBoolSystemOrNull(context, KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_SYSTEM)

internal fun writeLockscreenClockShadowStrokeSystem(
    context: Context,
    enabled: Boolean,
    allowRootFallback: Boolean = true,
): Boolean = writeLockscreenClockGlassBoolSystem(
    context,
    KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_SYSTEM,
    enabled,
    allowRootFallback,
)

internal fun readLockscreenClockShadowStrokeStrengthSystemOrNull(context: Context): Int? =
    readLockscreenClockGlassIntSystemOrNull(context, KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM)

internal fun writeLockscreenClockShadowStrokeStrengthSystem(
    context: Context,
    progress: Int,
    allowRootFallback: Boolean = true,
): Boolean = writeLockscreenClockGlassIntSystem(
    context,
    KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM,
    progress,
    allowRootFallback,
)

internal fun readLockscreenClockLiquidGlassSystemOrNull(context: Context): Boolean? =
    readLockscreenClockGlassBoolSystemOrNull(context, KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SYSTEM)

internal fun writeLockscreenClockLiquidGlassSystem(
    context: Context,
    enabled: Boolean,
    allowRootFallback: Boolean = true,
): Boolean = writeLockscreenClockGlassBoolSystem(
    context,
    KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SYSTEM,
    enabled,
    allowRootFallback,
)

internal fun readLockscreenClockLiquidGlassSelectedSystemOrNull(context: Context): Boolean? =
    readLockscreenClockGlassBoolSystemOrNull(context, KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_SYSTEM)

internal fun writeLockscreenClockLiquidGlassSelectedSystem(
    context: Context,
    enabled: Boolean,
    allowRootFallback: Boolean = true,
): Boolean = writeLockscreenClockGlassBoolSystem(
    context,
    KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_SYSTEM,
    enabled,
    allowRootFallback,
)

internal fun readLockscreenClockGlassAllSettings(
    context: Context?,
    preferences: SharedPreferences?,
): LockscreenClockGlassRefractionSettings {
    val refraction = context?.let(::readLockscreenClockGlassRefractionSystemOrNull)
        ?: preferences?.getInt(
            KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION,
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT,
        )
        ?: LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT
    val highlight = context?.let(::readLockscreenClockGlassHighlightSystemOrNull)
        ?: preferences?.getInt(
            KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT,
            LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT,
        )
        ?: LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT
    val shadowStroke = context?.let(::readLockscreenClockShadowStrokeSystemOrNull)
        ?: preferences?.getBoolean(
            KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE,
            LOCKSCREEN_CLOCK_SHADOW_STROKE_DEFAULT,
        )
        ?: LOCKSCREEN_CLOCK_SHADOW_STROKE_DEFAULT
    val shadowStrokeStrength = context?.let(::readLockscreenClockShadowStrokeStrengthSystemOrNull)
        ?: preferences?.getInt(
            KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH,
            LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT,
        )
        ?: LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT
    val liquidGlass = context?.let(::readLockscreenClockLiquidGlassSystemOrNull)
        ?: preferences?.getBoolean(
            KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS,
            LOCKSCREEN_CLOCK_LIQUID_GLASS_DEFAULT,
        )
        ?: LOCKSCREEN_CLOCK_LIQUID_GLASS_DEFAULT
    val liquidGlassSelected = context?.let(::readLockscreenClockLiquidGlassSelectedSystemOrNull)
        ?: preferences?.getBoolean(
            KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED,
            LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_DEFAULT,
        )
        ?: LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_DEFAULT
    return LockscreenClockGlassRefractionSettings(
        refraction = refraction,
        highlight = highlight,
        shadowStroke = shadowStroke,
        shadowStrokeStrength = shadowStrokeStrength,
        liquidGlass = liquidGlass,
        liquidGlassSelected = liquidGlassSelected,
    ).normalized()
}

internal fun writeLockscreenClockGlassAllSystem(
    context: Context,
    settings: LockscreenClockGlassRefractionSettings,
    allowRootFallback: Boolean = true,
) {
    val normalized = settings.normalized()
    writeLockscreenClockGlassRefractionSystem(context, normalized.refraction, allowRootFallback)
    writeLockscreenClockGlassHighlightSystem(context, normalized.highlight, allowRootFallback)
    writeLockscreenClockShadowStrokeSystem(context, normalized.shadowStroke, allowRootFallback)
    writeLockscreenClockShadowStrokeStrengthSystem(context, normalized.shadowStrokeStrength, allowRootFallback)
    writeLockscreenClockLiquidGlassSystem(context, normalized.liquidGlass, allowRootFallback)
    writeLockscreenClockLiquidGlassSelectedSystem(context, normalized.liquidGlassSelected, allowRootFallback)
}

internal fun readLockscreenClockGlassRefraction(
    context: Context?,
    preferences: SharedPreferences?,
): Int = readLockscreenClockGlassAllSettings(context, preferences).refraction
