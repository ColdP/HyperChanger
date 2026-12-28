// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Amadeusssssss (HyperTransitIsland, https://github.com/Amadeusssssss/HyperTransitIsland)
//
// Merged into HyperChanger as an Android library so HyperTransitIsland ships inside the
// single host APK (one Xposed module identity / scope). The upstream standalone :app module
// (applicationId io.github.amadeusssssss.hypertransit, v0.2.0) was converted to a library;
// its META-INF/xposed declarations are not packaged here — the host app owns java_init.list.
// Versions are aligned with the host toolchain (AGP 9.4 / Compose BOM 2026.08 /
// miuix 0.9.5-rc06) rather than upstream's newer AGP 9.5 / BOM 2026.09.

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.amadeusssssss.hypertransit"
    // miuix 0.9.5-rc06 / Compose BOM 2026.08 require the 37.2 minor platform.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 35

        // Upstream injected these via buildConfigField. APPLICATION_ID is forced to the HOST
        // package because RemoteViews(packageName, layout) and self-intent resolution must load
        // resources from the merged APK (AmapTransitFocus). VERSION_NAME/CODE keep the upstream
        // HyperTransitIsland version for the settings/about UI and PROBE pings.
        buildConfigField("String", "APPLICATION_ID", "\"btm.m.os4.systemuihook\"")
        buildConfigField("String", "VERSION_NAME", "\"0.2.0\"")
        buildConfigField("int", "VERSION_CODE", "8")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/**/LICENSE*",
                "META-INF/LICENSE*",
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "kotlin/**",
                "DebugProbesKt.bin",
                // Xposed entry is owned by the host app (java_init.list).
                "META-INF/xposed/**",
            )
        }
    }
}

dependencies {
    // Shared engine gate with the merged HMCE module: HTI installs only under the
    // "enhanced" music engine so it never double-hooks Amap/SystemUI alongside the legacy
    // HyperMusicCover transit runtime that stays active under the default "legacy" engine.
    implementation(project(":hmc-enhanced"))

    // Modern Xposed API. compileOnly: the framework provides it at runtime.
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")

    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    // AnimatedVisibility / expandVertically / fadeIn / shrinkVertically + animation-core.
    implementation("androidx.compose.animation:animation")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")

    implementation("top.yukonga.miuix.kmp:miuix-core-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc06")
    // Upstream also declared miuix-icons-android, but that artifact stopped at 0.9.5-rc02
    // (rc06 ships miuix-icons-symbol-android). HTI sources import no miuix icon class (only
    // android.graphics.drawable.Icon and miuix IconButton), so it is intentionally omitted.
}
