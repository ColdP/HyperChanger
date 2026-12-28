/*
 * Adapted from HyperNavBar (https://github.com/HyperNavBar/HyperNavBar),
 * licensed under the Apache License, Version 2.0.
 *
 * Changes in HyperMusicCover: package renamed, project links and strings replaced,
 * and the pieces this project does not use removed.
 */
// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

package com.os4.musiccover.ui.component.effect

internal object BgEffectConfig {

    internal class Config(
        val points: FloatArray,
        val colors1: FloatArray,
        val colors2: FloatArray,
        val colors3: FloatArray,
        val colorInterpPeriod: Float,
        val lightOffset: Float,
        val saturateOffset: Float,
        val pointOffset: Float,
    )

    // OS2 Data

    private val OS2_PHONE_LIGHT_COLORS = floatArrayOf(
        0.57f, 0.76f, 0.98f, 1.0f, 0.98f, 0.85f, 0.68f, 1.0f, 0.98f, 0.75f, 0.93f, 1.0f, 0.73f, 0.70f, 0.98f, 1.0f,
    )
    private val OS2_PHONE_LIGHT = Config(
        points = floatArrayOf(0.67f, 0.42f, 1.0f, 0.69f, 0.75f, 1.0f, 0.14f, 0.71f, 0.95f, 0.14f, 0.27f, 0.8f),
        colors1 = OS2_PHONE_LIGHT_COLORS,
        colors2 = OS2_PHONE_LIGHT_COLORS,
        colors3 = OS2_PHONE_LIGHT_COLORS,
        colorInterpPeriod = 100f,
        lightOffset = 0.1f,
        saturateOffset = 0.2f,
        pointOffset = 0.1f,
    )

    private val OS2_PHONE_DARK_COLORS = floatArrayOf(
        0.0f, 0.31f, 0.58f, 1.0f, 0.53f, 0.29f, 0.15f, 1.0f, 0.46f, 0.06f, 0.27f, 1.0f, 0.16f, 0.12f, 0.45f, 1.0f,
    )
    private val OS2_PHONE_DARK = Config(
        points = floatArrayOf(0.63f, 0.50f, 0.88f, 0.69f, 0.75f, 0.80f, 0.17f, 0.66f, 0.81f, 0.14f, 0.24f, 0.72f),
        colors1 = OS2_PHONE_DARK_COLORS,
        colors2 = OS2_PHONE_DARK_COLORS,
        colors3 = OS2_PHONE_DARK_COLORS,
        colorInterpPeriod = 100f,
        lightOffset = -0.1f,
        saturateOffset = 0.2f,
        pointOffset = 0.1f,
    )

    private val OS2_PAD_LIGHT_COLORS = floatArrayOf(
        0.57f, 0.76f, 0.98f, 1.0f, 0.98f, 0.85f, 0.68f, 1.0f, 0.98f, 0.75f, 0.93f, 0.95f, 0.73f, 0.70f, 0.98f, 0.90f,
    )
    private val OS2_PAD_LIGHT = Config(
        points = floatArrayOf(0.67f, 0.37f, 0.88f, 0.54f, 0.66f, 1.0f, 0.37f, 0.71f, 0.68f, 0.28f, 0.26f, 0.62f),
        colors1 = OS2_PAD_LIGHT_COLORS,
        colors2 = OS2_PAD_LIGHT_COLORS,
        colors3 = OS2_PAD_LIGHT_COLORS,
        colorInterpPeriod = 100f,
        lightOffset = 0.1f,
        saturateOffset = 0f,
        pointOffset = 0.1f,
    )

    private val OS2_PAD_DARK_COLORS = floatArrayOf(
        0.0f, 0.31f, 0.58f, 1.0f, 0.53f, 0.29f, 0.15f, 1.0f, 0.46f, 0.06f, 0.27f, 1.0f, 0.16f, 0.12f, 0.45f, 1.0f,
    )
    private val OS2_PAD_DARK = Config(
        points = floatArrayOf(0.55f, 0.42f, 1.0f, 0.56f, 0.75f, 1.0f, 0.40f, 0.59f, 0.71f, 0.43f, 0.09f, 0.75f),
        colors1 = OS2_PAD_DARK_COLORS,
        colors2 = OS2_PAD_DARK_COLORS,
        colors3 = OS2_PAD_DARK_COLORS,
        colorInterpPeriod = 100f,
        lightOffset = -0.1f,
        saturateOffset = 0.2f,
        pointOffset = 0.1f,
    )

    // OS3 Data

    // Four blobs (RGBA each) per stage, and the stages cycle. Taken from the icons: HMC-E's
    // coral and pink, HyperCanvas green, HyperImmersive violet and gold, HyperOcean aqua and
    // blue, HyperRear peach. Each stage puts the colours on different blobs.
    private val OS3_LIGHT_1 = floatArrayOf(1.00f, 0.70f, 0.72f, 1.00f, 0.64f, 0.94f, 0.72f, 1.00f, 0.86f, 0.77f, 0.98f, 1.00f, 0.63f, 0.92f, 0.92f, 1.00f)
    private val OS3_LIGHT_2 = floatArrayOf(0.52f, 0.80f, 0.95f, 1.00f, 1.00f, 0.80f, 0.61f, 1.00f, 0.95f, 0.62f, 0.78f, 1.00f, 0.62f, 0.92f, 0.60f, 1.00f)
    private val OS3_LIGHT_3 = floatArrayOf(0.98f, 0.82f, 0.50f, 1.00f, 0.60f, 0.88f, 0.95f, 1.00f, 1.00f, 0.66f, 0.66f, 1.00f, 1.00f, 0.80f, 0.61f, 1.00f)
    private val OS3_DARK_1 = floatArrayOf(0.65f, 0.20f, 0.32f, 0.50f, 0.11f, 0.50f, 0.28f, 0.50f, 0.45f, 0.28f, 0.65f, 0.50f, 0.12f, 0.45f, 0.60f, 0.50f)
    private val OS3_DARK_2 = floatArrayOf(0.10f, 0.35f, 0.62f, 0.50f, 0.65f, 0.35f, 0.18f, 0.50f, 0.58f, 0.18f, 0.40f, 0.50f, 0.20f, 0.55f, 0.25f, 0.50f)
    private val OS3_DARK_3 = floatArrayOf(0.60f, 0.42f, 0.12f, 0.50f, 0.12f, 0.48f, 0.60f, 0.50f, 0.62f, 0.22f, 0.28f, 0.50f, 0.62f, 0.32f, 0.20f, 0.50f)

    private val OS3_PHONE_LIGHT = Config(
        points = floatArrayOf(0.8f, 0.2f, 1.0f, 0.8f, 0.9f, 1.0f, 0.2f, 0.9f, 1.0f, 0.2f, 0.2f, 1.0f),
        colors1 = OS3_LIGHT_1,
        colors2 = OS3_LIGHT_2,
        colors3 = OS3_LIGHT_3,
        colorInterpPeriod = 12.0f,
        lightOffset = 0.1f,
        saturateOffset = 0.2f,
        pointOffset = 0.2f,
    )

    private val OS3_PHONE_DARK = Config(
        points = floatArrayOf(0.8f, 0.2f, 1.0f, 0.8f, 0.9f, 1.0f, 0.2f, 0.9f, 1.0f, 0.2f, 0.2f, 1.0f),
        colors1 = OS3_DARK_1,
        colors2 = OS3_DARK_2,
        colors3 = OS3_DARK_3,
        colorInterpPeriod = 12.0f,
        lightOffset = 0.0f,
        saturateOffset = 0.17f,
        pointOffset = 0.25f,
    )

    private val OS3_PAD_LIGHT = Config(
        points = floatArrayOf(0.8f, 0.2f, 1.0f, 0.8f, 0.9f, 1.0f, 0.2f, 0.9f, 1.0f, 0.2f, 0.2f, 1.0f),
        colors1 = OS3_LIGHT_1,
        colors2 = OS3_LIGHT_2,
        colors3 = OS3_LIGHT_3,
        colorInterpPeriod = 7.0f,
        lightOffset = 0.1f,
        saturateOffset = 0.2f,
        pointOffset = 0.2f,
    )

    private val OS3_PAD_DARK = Config(
        points = floatArrayOf(0.8f, 0.2f, 1.0f, 0.8f, 0.9f, 1.0f, 0.2f, 0.9f, 1.0f, 0.2f, 0.2f, 1.0f),
        colors1 = OS3_DARK_1,
        colors2 = OS3_DARK_2,
        colors3 = OS3_DARK_3,
        colorInterpPeriod = 7.0f,
        lightOffset = 0.0f,
        saturateOffset = 0.0f,
        pointOffset = 0.2f,
    )

    internal fun get(
        deviceType: DeviceType,
        isDark: Boolean,
        isOs3: Boolean,
    ): Config = if (!isOs3) {
        when (deviceType) {
            DeviceType.PHONE -> if (!isDark) OS2_PHONE_LIGHT else OS2_PHONE_DARK
            DeviceType.PAD -> if (!isDark) OS2_PAD_LIGHT else OS2_PAD_DARK
        }
    } else {
        when (deviceType) {
            DeviceType.PHONE -> if (!isDark) OS3_PHONE_LIGHT else OS3_PHONE_DARK
            DeviceType.PAD -> if (!isDark) OS3_PAD_LIGHT else OS3_PAD_DARK
        }
    }
}
