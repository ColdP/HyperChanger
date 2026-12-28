// SPDX-License-Identifier: AGPL-3.0-only
// Modifications Copyright (C) 2026 HyperChanger contributors
package com.os4.musiccover

/**
 * HyperChanger host integration flag.
 *
 * The HMCE / HyperTransitIsland activities are bundled into the HyperChanger APK and launched
 * from the host's own settings. When [embedded] is true the third-party screens are trimmed to
 * the surfaces the host exposes:
 *  - HMCE: only the Features and Settings tabs (Home/Extensions/About hidden);
 *  - HyperTransitIsland: status + core switches only (coexistence note, showcase/debug,
 *    about/update/language hidden).
 *
 * The flag is passed as [EXTRA_EMBEDDED] so it survives process death / task restoration.
 * It is intentionally a plain global: the host and the bundled activities live in one process.
 */
object HostEmbed {
    const val EXTRA_EMBEDDED = "com.os4.musiccover.extra.EMBEDDED"

    @Volatile
    var embedded: Boolean = false
}
