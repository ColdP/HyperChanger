// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

internal object ClockFontSubset {
    private val loaded by lazy {
        try {
            System.loadLibrary("hyperchanger_clockfont")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun create(source: ByteArray): ByteArray {
        ClockFontParser.inspect(source)
        check(loaded) { "clock font subset library unavailable" }
        return requireNotNull(subsetNative(source)) { "unable to subset clock font" }
    }

    private external fun subsetNative(source: ByteArray): ByteArray?
}
