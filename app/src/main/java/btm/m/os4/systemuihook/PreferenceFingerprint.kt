// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m

package btm.m.os4.systemuihook

import android.content.SharedPreferences

/**
 * Canonical snapshot of every preference value matching [prefixes] or [keys].
 *
 * SharedPreferences listeners fire even when the persisted value is unchanged
 * (repeated apply() calls, cloud remote-preference write-back, full preset
 * rewrites). Runtime settings compare this fingerprint before rebuilding their
 * snapshot or bumping their version so an identical configuration does not
 * trigger a global refresh / material replay.
 *
 * The fingerprint intentionally covers raw key/value pairs instead of a single
 * parsed data class: a listener that also reacts to parameters owned by another
 * feature (e.g. the classic control center listening to soft-glass/frost keys)
 * must not skip a refresh just because its own parsed model stayed equal.
 */
internal fun relevantPreferenceFingerprint(
    preferences: SharedPreferences,
    prefixes: Collection<String> = emptyList(),
    keys: Collection<String> = emptyList(),
): String {
    val all = runCatching { preferences.all }.getOrNull() ?: return ""
    if (all.isEmpty() && prefixes.isEmpty() && keys.isEmpty()) return ""
    val builder = StringBuilder(all.size * 24)
    all.entries
        .filter { (key, _) -> keys.contains(key) || prefixes.any { key.startsWith(it) } }
        .sortedBy { it.key }
        .forEach { (key, value) ->
            builder.append(key).append('=').append(value?.toString() ?: "null").append('\n')
        }
    return builder.toString()
}
