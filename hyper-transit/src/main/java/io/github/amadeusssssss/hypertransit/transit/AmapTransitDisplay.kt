package io.github.amadeusssssss.hypertransit.transit

import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only, best-effort display mirror for Notification.extras. Follows AmapTransitFocus.Model
 * without a cross-version compatibility guarantee. Never forward the navigation payload.
 */
internal object AmapTransitDisplay {
    private fun AmapTransitFocus.PillSpec.json() = JSONObject()
        .put("text", text).put("color", color).put("isBus", isBus)

    private fun AmapTransitFocus.TrackSpec.json() = JSONObject()
        .put("segments", JSONArray().also { array ->
            for (leg in segments) {
                array.put(JSONObject()
                    .put("shortName", leg.shortName)
                    .put("color", leg.color)
                    .put("stops", leg.stops)
                    .put("isBus", leg.isBus))
            }
        })
        .put("doneStops", doneStops.toDouble())
        .put("atTransfer", atTransfer)

    fun encode(kind: String, model: AmapTransitFocus.Model?, param: JSONObject): String? {
        if (model == null) return null
        return runCatching {
            // Reuse the template's legPercent / stop fallback and minimum visible progress.
            // The expanded card's multi-leg track has its own coordinate system (stops).
            val progress = param.optJSONObject("progressInfo")?.optInt("progress", -1) ?: -1
            with(model) {
                JSONObject()
                    .put("v", 1)
                    .put("kind", kind)
                    .put("badgeKind", badgeKind.name)
                    .put("iconMain", iconMain)
                    .put("iconSub", iconSub)
                    .put("iconBus", iconBus)
                    .put("iconColor", iconColor)
                    .put("pillLeftText", pillLeftText)
                    .put("prefix", prefix)
                    .put("title", title)
                    .put("titlePill", titlePill?.json())
                    .put("eta", eta)
                    .put("contentPre", contentPre)
                    .put("contentPill", contentPill?.json())
                    .put("contentPost", contentPost)
                    .put("contentWarn", contentWarn)
                    .put("contentDanger", contentDanger)
                    .put("subText1", subText1)
                    .put("subText2", subText2)
                    .put("subWarn1", subWarn1)
                    .put("footerPill", footerPill?.json())
                    .put("footerDir", footerDir)
                    .put("footerCountdown", footerCountdown?.let {
                        JSONObject().put("text1", it.text1).put("text2", it.text2).put("warn1", it.warn1)
                    })
                    .put("progress", progress.takeIf { it in 0..100 })
                    .put("track", track?.json())
                    .toString()
            }
        }.getOrNull()
    }
}
