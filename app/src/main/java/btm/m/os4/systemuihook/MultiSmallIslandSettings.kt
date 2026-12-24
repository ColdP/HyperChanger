// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import org.json.JSONObject

internal object MultiSmallIslandSettings {
    // Ignore the retired switch even when loading older presets.
    fun removeFromPreset(values: JSONObject) {
        values.remove("island_multiple_small_enabled")
    }
}
