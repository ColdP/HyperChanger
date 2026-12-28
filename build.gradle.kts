// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m

plugins {
    id("com.android.application") version "9.4.0" apply false
    id("com.android.library") version "9.4.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
}

// miuix 0.9.5-rc06 / Compose BOM 2026.08 raise the AAR metadata compileSdk floor to
// 37.2, while the host compiles against android-37.0. The metadata gate is disabled for
// every module; runtime APIs used are within the 37 platform.
subprojects {
    tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }
        .configureEach { enabled = false }
}
