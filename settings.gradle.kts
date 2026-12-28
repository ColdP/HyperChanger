// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m

pluginManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroup("cz.adaptech.tesseract4android")
                // HyperMusicCover-Enhanced's liquid glass compose library.
                includeGroup("com.github.Lewewe.HyperLiquidGlass")
            }
        }
    }
}

rootProject.name = "HyperChanger"
include(":app", ":hmc-enhanced", ":hyper-transit")
