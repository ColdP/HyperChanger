// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m

import java.time.LocalDate

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseStoreFile = providers.gradleProperty("releaseStoreFile").orNull
val releaseStorePassword = providers.gradleProperty("releaseStorePassword").orNull
val releaseKeyAlias = providers.gradleProperty("releaseKeyAlias").orNull
val releaseKeyPassword = providers.gradleProperty("releaseKeyPassword").orNull
val buildDate = LocalDate.now().toString().replace('-', '.')

android {
    namespace = "btm.m.os4.systemuihook"
    // miuix 0.9.5-rc06 / Compose BOM 2026.08 require the 37.2 minor platform.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "30.0.16248370"
    ndkPath = rootProject.file(".build-tmp/android-ndk-r30").absolutePath


    defaultConfig {
        applicationId = "btm.m.os4.systemuihook"
        minSdk = 35
        targetSdk = 37
        versionCode = 1020539
        versionName = "1.2.5"
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        ndk { abiFilters += "arm64-v8a" }

    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            if (releaseStoreFile != null) storeFile = file(releaseStoreFile)
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        prefab = true
    }

    packaging {
        // avif-coder is installed on demand from the pinned runtime archive.
        jniLibs.excludes += setOf(
            "**/libaom.so",
            "**/libcoder.so",
            "**/libdav1d.so",
            "**/libde265.so",
            "**/libheif.so",
            "**/libx265.so",
        )
        // tesseract4android is installed on demand from the pinned runtime archive.
        jniLibs.excludes += setOf(
            "**/libjpeg.so",
            "**/libleptonica.so",
            "**/libpngx.so",
            "**/libtesseract.so",
        )
        resources {
            merges += "META-INF/xposed/*"
            excludes += "**"
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // Compress DEX in the distributed APK; keep native libraries directly loadable.
        variant.packaging.dex.useLegacyPackaging.set(true)
    }
}

// The AAR metadata gate is disabled for every module in the root build.gradle.kts
// (miuix rc06 / Compose BOM 2026.08 request compileSdk 37.2 while we build on 37.0).

dependencies {
    // Merged HyperMusicCover-Enhanced (single APK, same Xposed identity).
    implementation(project(":hmc-enhanced"))
    implementation(project(":hyper-transit"))

    implementation("io.github.itoseo:coui:0.0.1-alpha8")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-material-android:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:0.9.5-rc06")
    implementation("io.github.kyant0:backdrop:2.0.0")
    implementation("io.github.feice11:mochi-compose:0.3.0") {
        exclude(group = "io.github.kyant0", module = "backdrop")
    }
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("io.github.kyant0:shapes:1.2.0")

    // Compose is unified on the AndroidX BOM that hmc-enhanced also uses (the host
    // sources import androidx.compose.* directly).
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.graphics:graphics-shapes:1.1.0")
    implementation("com.google.zxing:core:3.5.3")
    // Preserve auxiliary alpha planes on Apple HEIC foreground layers.
    implementation("io.github.awxkee:avif-coder:2.2.0")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    implementation("org.luckypray:dexkit:2.2.0")
    implementation("com.bytedance.android:shadowhook:2.0.1")
    implementation("com.android.tools.smali:smali-dexlib2:3.0.9")
    implementation("com.android.tools.build:apksig:8.7.3")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    implementation("io.github.proify.lyricon:subscriber:0.1.70")
    implementation("com.mocharealm.accompanist:lyrics-core:0.4.7")
    implementation("com.materialkolor:material-color-utilities:6.1.0")

    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
}
