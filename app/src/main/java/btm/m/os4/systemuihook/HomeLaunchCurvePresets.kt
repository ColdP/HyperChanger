// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class HomeLaunchCurveParameters(
    val useSystemSpring: Boolean = false,
    val dampingPercent: Int = 82,
    val responseMs: Int = 260,
    val velocityBoostPercent: Int = 135,
    val tiltAngleTenths: Int = 65,
    val tiltEnvelopePercent: Int = 78,
    val cornerCompensationPercent: Int = 120,
    val maxDurationMs: Int = 460,
) {
    fun normalized() = copy(
        dampingPercent = dampingPercent.coerceIn(40, 140),
        responseMs = responseMs.coerceIn(140, 800),
        velocityBoostPercent = velocityBoostPercent.coerceIn(50, 220),
        tiltAngleTenths = tiltAngleTenths.coerceIn(0, 300),
        tiltEnvelopePercent = tiltEnvelopePercent.coerceIn(30, 200),
        cornerCompensationPercent = cornerCompensationPercent.coerceIn(20, 250),
        maxDurationMs = maxDurationMs.coerceIn(240, 1400),
    )

    fun matches(other: HomeLaunchCurveParameters): Boolean {
        val a = normalized()
        val b = other.normalized()
        return a == b
    }
}

internal data class HomeLaunchCurvePreset(
    val name: String,
    val params: HomeLaunchCurveParameters,
    val id: String = UUID.randomUUID().toString(),
    val builtIn: Boolean = false,
)

internal object HomeLaunchCurvePresetCodec {
    const val MAX_PAYLOAD_LENGTH = 16384

    fun encode(preset: HomeLaunchCurvePreset): String = JSONObject().apply {
        put("type", "HyperChangerLaunchCurvePreset")
        put("version", 1)
        put("name", preset.name.trim().take(40))
        val p = preset.params.normalized()
        put("curve", JSONObject().apply {
            put("use_system_spring", p.useSystemSpring)
            put("damping_percent", p.dampingPercent)
            put("response_ms", p.responseMs)
            put("velocity_boost_percent", p.velocityBoostPercent)
            put("tilt_angle_tenths", p.tiltAngleTenths)
            put("tilt_envelope_percent", p.tiltEnvelopePercent)
            put("corner_compensation_percent", p.cornerCompensationPercent)
            put("max_duration_ms", p.maxDurationMs)
        })
    }.toString()

    fun decode(payload: String): HomeLaunchCurvePreset {
        require(payload.length <= MAX_PAYLOAD_LENGTH)
        val root = JSONObject(payload)
        require(root.get("type") == "HyperChangerLaunchCurvePreset" && root.get("version") is Number)
        require(root.getDouble("version") == 1.0)
        val rootKeys = setOf("type", "version", "name", "curve")
        require(root.keys().asSequence().all { it in rootKeys })
        require(root.get("name") is String)
        val name = root.getString("name").trim()
        require(name.isNotEmpty() && name.length <= 40)
        val curve = root.getJSONObject("curve")
        val curveKeys = setOf(
            "use_system_spring",
            "damping_percent",
            "response_ms",
            "velocity_boost_percent",
            "tilt_angle_tenths",
            "tilt_envelope_percent",
            "corner_compensation_percent",
            "max_duration_ms",
        )
        require(curve.keys().asSequence().all { it in curveKeys })
        fun JSONObject.intIn(key: String, range: IntRange, default: Int): Int {
            if (!has(key)) return default
            val raw = get(key)
            require(raw is Number)
            val d = raw.toDouble()
            require(d.isFinite() && d == raw.toInt().toDouble() && raw.toInt() in range)
            return raw.toInt()
        }
        val useSystem = if (curve.has("use_system_spring")) {
            val raw = curve.get("use_system_spring")
            require(raw is Boolean)
            raw
        } else false
        return HomeLaunchCurvePreset(
            name = name,
            params = HomeLaunchCurveParameters(
                useSystemSpring = useSystem,
                dampingPercent = curve.intIn("damping_percent", 40..140, 82),
                responseMs = curve.intIn("response_ms", 140..800, 280),
                velocityBoostPercent = curve.intIn("velocity_boost_percent", 50..220, 120),
                tiltAngleTenths = curve.intIn("tilt_angle_tenths", 0..300, 65),
                tiltEnvelopePercent = curve.intIn("tilt_envelope_percent", 30..200, 78),
                cornerCompensationPercent = curve.intIn("corner_compensation_percent", 20..250, 120),
                maxDurationMs = curve.intIn("max_duration_ms", 240..1400, 500),
            ).normalized(),
        )
    }

    fun encodeLibrary(presets: List<HomeLaunchCurvePreset>): String = JSONArray().apply {
        presets.forEach { put(JSONObject().put("id", it.id).put("preset", JSONObject(encode(it)))) }
    }.toString()

    fun decodeLibrary(payload: String): List<HomeLaunchCurvePreset> = runCatching {
        val entries = JSONArray(payload)
        (0 until entries.length().coerceAtMost(100)).mapNotNull { index ->
            runCatching {
                val entry = entries.getJSONObject(index)
                decode(entry.getJSONObject("preset").toString()).copy(id = entry.getString("id"))
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}

internal const val PRESET_ID_IOS26_BETA6 = "builtin-ios26-beta6"
internal const val PRESET_ID_IOS_SPRING = "builtin-ios-spring"
internal const val PRESET_ID_IOS_SOFT = "builtin-ios-soft"
internal const val PRESET_ID_SNAPPY = "builtin-snappy"
internal const val PRESET_ID_SILKY = "builtin-silky"
internal const val PRESET_ID_BOUNCY = "builtin-bouncy"
internal const val PRESET_ID_SYSTEM_CURVE = "builtin-system-curve"
internal const val PRESET_ID_ZHOU = "builtin-zhou"

internal fun builtInHomeLaunchCurvePresets(): List<HomeLaunchCurvePreset> = listOf(
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveIos26Beta6",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 82,
            responseMs = 260,
            velocityBoostPercent = 135,
            tiltAngleTenths = 65,
            tiltEnvelopePercent = 78,
            cornerCompensationPercent = 120,
            maxDurationMs = 460,
        ),
        id = PRESET_ID_IOS26_BETA6,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveIosSpring",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 86,
            responseMs = 340,
            velocityBoostPercent = 100,
            tiltAngleTenths = 45,
            tiltEnvelopePercent = 85,
            cornerCompensationPercent = 100,
            maxDurationMs = 560,
        ),
        id = PRESET_ID_IOS_SPRING,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveIosJelly",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 78,
            responseMs = 400,
            velocityBoostPercent = 115,
            tiltAngleTenths = 62,
            tiltEnvelopePercent = 82,
            cornerCompensationPercent = 108,
            maxDurationMs = 640,
        ),
        id = PRESET_ID_IOS_SOFT,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveSnappy",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 95,
            responseMs = 240,
            velocityBoostPercent = 120,
            tiltAngleTenths = 28,
            tiltEnvelopePercent = 90,
            cornerCompensationPercent = 100,
            maxDurationMs = 420,
        ),
        id = PRESET_ID_SNAPPY,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveSilky",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 98,
            responseMs = 380,
            velocityBoostPercent = 90,
            tiltAngleTenths = 36,
            tiltEnvelopePercent = 88,
            cornerCompensationPercent = 105,
            maxDurationMs = 600,
        ),
        id = PRESET_ID_SILKY,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveBouncy",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 72,
            responseMs = 420,
            velocityBoostPercent = 130,
            tiltAngleTenths = 68,
            tiltEnvelopePercent = 80,
            cornerCompensationPercent = 112,
            maxDurationMs = 680,
        ),
        id = PRESET_ID_BOUNCY,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveSystem",
        params = HomeLaunchCurveParameters(
            useSystemSpring = true,
            dampingPercent = 94,
            responseMs = 340,
            velocityBoostPercent = 100,
            tiltAngleTenths = 55,
            tiltEnvelopePercent = 85,
            cornerCompensationPercent = 100,
            maxDurationMs = 550,
        ),
        id = PRESET_ID_SYSTEM_CURVE,
        builtIn = true,
    ),
    HomeLaunchCurvePreset(
        name = "homeLaunchCurveZhou",
        params = HomeLaunchCurveParameters(
            useSystemSpring = false,
            dampingPercent = 100,
            responseMs = 408,
            velocityBoostPercent = 123,
            tiltAngleTenths = 80,
            tiltEnvelopePercent = 78,
            cornerCompensationPercent = 100,
            maxDurationMs = 500,
        ),
        id = PRESET_ID_ZHOU,
        builtIn = true,
    ),
)

internal fun HomeLaunchCurvePreset.localizedName(): String = when (id) {
    PRESET_ID_IOS26_BETA6 -> tr("homeLaunchCurveIos26Beta6", "iOS 26 极速灵动")
    PRESET_ID_IOS_SPRING -> tr("homeLaunchCurveIosSpring", "iOS 灵动弹簧")
    PRESET_ID_IOS_SOFT -> tr("homeLaunchCurveIosJelly", "iOS 舒缓果冻")
    PRESET_ID_SNAPPY -> tr("homeLaunchCurveSnappy", "疾速直达")
    PRESET_ID_SILKY -> tr("homeLaunchCurveSilky", "丝滑阻尼")
    PRESET_ID_BOUNCY -> tr("homeLaunchCurveBouncy", "柔和回弹")
    PRESET_ID_SYSTEM_CURVE -> tr("homeLaunchCurveSystem", "跟随系统曲线")
    PRESET_ID_ZHOU -> tr("homeLaunchCurveZhou", "周-zhou的预设")
    else -> name
}