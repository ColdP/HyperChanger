// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
//
// Merged into HyperChanger as an Android library so the whole module ships inside the
// single host APK (one Xposed module identity, one hook scope). The original standalone
// app module (applicationId top.yzc26623.HMCEnhanced) was converted to a library; its
// META-INF/xposed declarations are not packaged here — the host app owns java_init.list.

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.os4.musiccover"
    // miuix 0.9.5-rc06 / Compose BOM 2026.08 require the 37.2 minor platform.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 35

        // The standalone app injected these via buildConfigField; the library keeps the same
        // BuildConfig shape so merged sources compile unchanged. APPLICATION_ID is set to the
        // HOST applicationId on purpose: every runtime "self package" lookup (the PROBE broadcast
        // sender allow-list in ProbeGuard, RemoteViews package, explicit intents, URI scheme and
        // signature self-checks) must resolve to the merged identity btm.m.os4.systemuihook.
        // HMCE self-update is disabled separately in UpdateApi.enabled().
        buildConfigField("String", "APPLICATION_ID", "\"btm.m.os4.systemuihook\"")
        buildConfigField("String", "VERSION_NAME", "\"1.2.0\"")
        buildConfigField("int", "VERSION_CODE", "10200000")
        buildConfigField("boolean", "LEGACY", "false")
        buildConfigField(
            "String",
            "UPDATE_API_URL",
            "\"https://api.github.com/repos/Lewewe/HyperMusicCover-Enhanced/releases\"",
        )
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
                "META-INF/CONTRIBUTORS.md",
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "kotlin/**",
                "DebugProbesKt.bin",
                // UniDic binary tables are downloaded on demand by the optional local
                // transliteration feature; keep tokenizer classes, not the 46 MiB data.
                "com/atilika/kuromoji/unidic/*.bin",
                // Xposed entry is owned by the host app (java_init.list).
                "META-INF/xposed/**",
            )
        }
    }
}

dependencies {
    // Modern Xposed API. compileOnly: the framework provides it at runtime.
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")

    // Lyric parser (pure Kotlin/JVM, Android-free, safe to load in SystemUI).
    implementation("com.mocharealm.accompanist:lyrics-core:0.4.7")
    // Lyric bridge published by LyricProvider plugins.
    implementation("io.github.proify.lyricon:subscriber:0.1.70")

    // Offline Japanese tokenisation/readings (data tables excluded, fetched on demand).
    implementation("com.atilika.kuromoji:kuromoji-unidic:0.9.0")

    // Markdown release-notes renderer + WebView helpers.
    implementation("org.commonmark:commonmark:0.30.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.30.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.30.0")
    implementation("org.commonmark:commonmark-ext-autolink:0.30.0")
    implementation("org.commonmark:commonmark-ext-task-list-items:0.30.0")
    implementation("androidx.webkit:webkit:1.17.0")

    // Tablet activity embedding (side-by-side settings on wide screens).
    implementation("androidx.window:window:1.5.0")

    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")

    implementation("top.yukonga.miuix.kmp:miuix-core-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-material-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-squircle-android:0.9.5-rc06")
    implementation("com.github.Lewewe.HyperLiquidGlass:liquidglass-compose:0.3.0")
}
