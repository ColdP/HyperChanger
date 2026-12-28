-dontwarn io.github.libxposed.annotation.**

# Mochi 0.3.0's default palette generator references MaterialKolor 4.x.
# AppMochiTheme supplies explicit MIUIX colors with MaterialKolor 6.x.
# Remove these exceptions when Mochi no longer references the legacy scheme.
-dontwarn com.materialkolor.scheme.DynamicScheme
-dontwarn com.materialkolor.scheme.DynamicScheme$Platform

-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# HyperMusicCover's Java runtime reaches this Kotlin bridge by its binary names.
# Keep the small reflection boundary stable without changing any gesture handling.
-keep class btm.m.os4.systemuihook.LockscreenMediaPresentationBridge { *; }
-keep enum btm.m.os4.systemuihook.LockscreenMediaPresentation { *; }
# HyperMusicCover is an Xposed entry point and also uses reflection for its
# SystemUI gesture bridge. Keep the implementation members intact in release
# builds so R8 cannot remove or rename callback helpers used by the runtime.
-keep class btm.m.os4.systemuihook.hypermusiccover.Main { *; }

# Root app_process starts this read-only preview helper by its binary name.
-keep class btm.m.os4.systemuihook.CcPreviewMediaRoot { *; }

# Standalone injected entry for solidified com.miui.home APK.
-keep class btm.m.os4.hyperpatch.HomeSolidifierEntry { *; }

# Separate native search paths for optional runtimes. Keep the child loader
# implementations and the public interfaces shared with the app loader.
-keep class btm.m.os4.systemuihook.OcrBridge { *; }
-keep class btm.m.os4.systemuihook.HeifBridge { *; }
-keep interface btm.m.os4.systemuihook.OcrFactory { *; }
-keep interface btm.m.os4.systemuihook.OcrSession { *; }
-keep interface btm.m.os4.systemuihook.HeifDecoder { *; }
-keep class com.googlecode.tesseract.** { *; }
-keep class com.googlecode.leptonica.** { *; }
-keep class com.radzivon.bartoshyk.avif.** { *; }

# Merged third-party Xposed modules shipped inside the single host APK. Keep their entry
# classes and reflection/RemoteViews boundaries intact for release R8. The generic
# XposedModule rule above plus -adaptresourcefilecontents already covers java_init.list, but
# broad keeps match each upstream's own consumer rules and protect reflective lookups.
# HyperMusicCover-Enhanced (AGPL-3.0, com.os4.musiccover).
-keep class com.os4.musiccover.** { *; }
-dontwarn io.github.libxposed.**
# HyperTransitIsland (AGPL-3.0, io.github.amadeusssssss.hypertransit).
-keep class io.github.amadeusssssss.hypertransit.** { *; }
