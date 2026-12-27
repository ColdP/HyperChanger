// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

/** Names from one SecurityCenter build must stay together. Obfuscated classes change roles between builds. */
internal enum class SidebarTargets(
    val adapter: String,
    val adapterCreateHolder: String,
    val video: String,
    val videoMaterialMethod: String,
    val conversation: String,
    val conversationMaterialMethod: String,
    val gameMainView: String,
    val brightnessView: String,
    val material: String,
    val materialGlassCheck: String,
    val bloom: String,
    val displayUtils: String,
    val displayPortraitMethod: String,
    val applicationGetter: String,
    val blurPassWindowMethod: String,
    val item: String,
    val app: String,
    val shortcut: String,
    val turboInitMethod: String,
    val turboFixedParamsMethod: String,
    val turboIsLeftMethod: String,
    val turboMaterialRefreshMethod: String,
    val turboFinalBackgroundMethod: String?,
    val turboApplyGlassMethod: String?,
    val turboApplyShadowMethod: String?,
    val turboUtils: String,
    val utilsContentHeight: String,
    val utilsToolboxHeight: String?,
    val utilsLayoutHeight: String,
    val utilsLayoutHeightWithArg: String,
    val utilsAnimWidth: String,
    val utilsMaxHeight: String,
    val animHeightWithViewGroup: Boolean,
    val dockInitBottomMethod: String,
    val dockInitListMethod: String,
    val dockBottomMaterialMethod: String,
    val dockBottomIconMethod: String,
    val sidebarWrapper: String,
    val allAppsPanel: String,
    val allAppsUpdateSpecMethod: String,
    val allAppsSpecHelper: String,
    val allAppsSpecData: String,
    val allAppsMaterialHelper: String,
    val allAppsMaterialHasDockMode: Boolean,
    val allAppsViewModel: String,
) {
    V13_6_3(
        adapter = "x7.e",
        adapterCreateHolder = "H",
        video = "gb.p",
        videoMaterialMethod = "t",
        conversation = "s8.i",
        conversationMaterialMethod = "E",
        gameMainView = "com.miui.gamebooster.windowmanager.newbox.z1",
        brightnessView = "com.miui.gamebooster.windowmanager.newbox.w1",
        material = "vq",
        materialGlassCheck = "u",
        bloom = "c",
        displayUtils = "q4",
        displayPortraitMethod = "M",
        applicationGetter = "B",
        blurPassWindowMethod = "k",
        item = "a8.i",
        app = "a8.c",
        shortcut = "c8.c",
        turboInitMethod = "C",
        turboFixedParamsMethod = "v",
        turboIsLeftMethod = "G",
        turboMaterialRefreshMethod = "S",
        turboFinalBackgroundMethod = null,
        turboApplyGlassMethod = null,
        turboApplyShadowMethod = null,
        turboUtils = "com.miui.gamebooster.windowmanager.newbox.y2",
        utilsContentHeight = "c",
        utilsToolboxHeight = null,
        utilsLayoutHeight = "e",
        utilsLayoutHeightWithArg = "f",
        utilsAnimWidth = "g",
        utilsMaxHeight = "i",
        animHeightWithViewGroup = false,
        dockInitBottomMethod = "s",
        dockInitListMethod = "t",
        dockBottomMaterialMethod = "L",
        dockBottomIconMethod = "M",
        sidebarWrapper = "com.miui.dock.sidebar.p",
        allAppsPanel = "com.miui.dock.allapps.w",
        allAppsUpdateSpecMethod = "v0",
        allAppsSpecHelper = "com.miui.dock.allapps.x",
        allAppsSpecData = "com.miui.dock.allapps.y",
        allAppsMaterialHelper = "com.miui.dock.allapps.f0",
        allAppsMaterialHasDockMode = false,
        allAppsViewModel = "com.miui.dock.allapps.g0",
    ),
    V13_8_1(
        adapter = "w7.e",
        adapterCreateHolder = "H",
        video = "fb.p",
        videoMaterialMethod = "t",
        conversation = "r8.i",
        conversationMaterialMethod = "E",
        gameMainView = "com.miui.gamebooster.windowmanager.newbox.z1",
        brightnessView = "com.miui.gamebooster.windowmanager.newbox.w1",
        material = "qq",
        materialGlassCheck = "u",
        bloom = "a",
        displayUtils = "t4",
        displayPortraitMethod = "M",
        applicationGetter = "B",
        blurPassWindowMethod = "k",
        item = "z7.i",
        app = "z7.c",
        shortcut = "b8.c",
        turboInitMethod = "C",
        turboFixedParamsMethod = "v",
        turboIsLeftMethod = "G",
        turboMaterialRefreshMethod = "S",
        turboFinalBackgroundMethod = null,
        turboApplyGlassMethod = null,
        turboApplyShadowMethod = null,
        turboUtils = "com.miui.gamebooster.windowmanager.newbox.y2",
        utilsContentHeight = "c",
        utilsToolboxHeight = null,
        utilsLayoutHeight = "e",
        utilsLayoutHeightWithArg = "f",
        utilsAnimWidth = "g",
        utilsMaxHeight = "i",
        animHeightWithViewGroup = false,
        dockInitBottomMethod = "s",
        dockInitListMethod = "t",
        dockBottomMaterialMethod = "L",
        dockBottomIconMethod = "M",
        sidebarWrapper = "com.miui.dock.sidebar.p",
        allAppsPanel = "com.miui.dock.allapps.w",
        allAppsUpdateSpecMethod = "v0",
        allAppsSpecHelper = "com.miui.dock.allapps.x",
        allAppsSpecData = "com.miui.dock.allapps.y",
        allAppsMaterialHelper = "com.miui.dock.allapps.f0",
        allAppsMaterialHasDockMode = false,
        allAppsViewModel = "com.miui.dock.allapps.g0",
    ),
    V14_2_1(
        adapter = "w7.e",
        adapterCreateHolder = "J",
        video = "fb.p",
        videoMaterialMethod = "v",
        conversation = "r8.i",
        conversationMaterialMethod = "H",
        gameMainView = "com.miui.gamebooster.windowmanager.newbox.a2",
        brightnessView = "com.miui.gamebooster.windowmanager.newbox.x1",
        material = "oq",
        materialGlassCheck = "x",
        bloom = "a",
        displayUtils = "f5",
        displayPortraitMethod = "P",
        applicationGetter = "F",
        blurPassWindowMethod = "g",
        item = "z7.i",
        app = "z7.c",
        shortcut = "b8.c",
        turboInitMethod = "O",
        turboFixedParamsMethod = "G",
        turboIsLeftMethod = "U",
        turboMaterialRefreshMethod = "s0",
        turboFinalBackgroundMethod = "s0",
        turboApplyGlassMethod = "q0",
        turboApplyShadowMethod = "r0",
        turboUtils = "com.miui.gamebooster.windowmanager.newbox.c3",
        utilsContentHeight = "d",
        utilsToolboxHeight = "f",
        utilsLayoutHeight = "h",
        utilsLayoutHeightWithArg = "i",
        utilsAnimWidth = "j",
        utilsMaxHeight = "l",
        animHeightWithViewGroup = true,
        dockInitBottomMethod = "w",
        dockInitListMethod = "x",
        dockBottomMaterialMethod = "S",
        dockBottomIconMethod = "T",
        sidebarWrapper = "com.miui.dock.sidebar.q",
        allAppsPanel = "com.miui.dock.allapps.y",
        allAppsUpdateSpecMethod = "B0",
        allAppsSpecHelper = "com.miui.dock.allapps.z",
        allAppsSpecData = "com.miui.dock.allapps.a0",
        allAppsMaterialHelper = "com.miui.dock.allapps.h0",
        allAppsMaterialHasDockMode = true,
        allAppsViewModel = "com.miui.dock.allapps.i0",
    );

    companion object {
        fun resolve(loader: ClassLoader): SidebarTargets {
            // Match both the DockLayout adapter and the AllApps panel class so builds sharing w7.e stay distinct.
            val turbo = loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
            val dock = turbo.getDeclaredMethod("getDockLayout").returnType
            val adapterName = dock.getDeclaredField("d").type.name
            val appsPanelName = turbo.getDeclaredMethod("getAppsLayout").returnType.name
            return entries.single { it.adapter == adapterName && it.allAppsPanel == appsPanelName }
        }

        /**
         * Best-effort signature dump used when [resolve] fails on an unrecognized build
         * (e.g. a tablet whose gamebooster/dock component is a different obfuscated build).
         * The output is enough to map a new SidebarTargets entry without the APK.
         */
        fun diagnose(loader: ClassLoader): String = runCatching {
            val sb = StringBuilder()
            val turbo = runCatching {
                loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
            }.getOrNull()
            if (turbo == null) {
                return@runCatching "TurboLayout(com.miui.gamebooster.windowmanager.newbox.TurboLayout) not found in this classloader"
            }
            sb.append("TurboLayout=").append(turbo.name)
            val dock = runCatching { turbo.getDeclaredMethod("getDockLayout").returnType }.getOrNull()
            sb.append("; getDockLayout=").append(dock?.name)
            if (dock != null) {
                sb.append("; dockFields=[")
                dock.declaredFields.joinTo(sb, ",") { "${it.name}:${it.type.name}" }
                sb.append("]")
            }
            val apps = runCatching { turbo.getDeclaredMethod("getAppsLayout").returnType }.getOrNull()
            sb.append("; getAppsLayout=").append(apps?.name)
            val dockWindowType = runCatching { turbo.getDeclaredMethod("getDockWindowType").returnType }.getOrNull()
            sb.append("; getDockWindowType=").append(dockWindowType?.name)
            if (dockWindowType != null) {
                sb.append("; dockWindowMethods=[")
                dockWindowType.declaredMethods.joinTo(sb, ",") { m ->
                    "${m.name}(${m.parameterTypes.joinToString(",") { p -> p.simpleName }})"
                }
                sb.append("]")
            }
            sb.append("; turboGlassDockMethods=[")
            turbo.declaredMethods
                .filter { m ->
                    val n = m.name
                    n.contains("Glass", true) || n.contains("Background", true) ||
                        n.contains("Shadow", true) || n.contains("Dock", true) || n.contains("Layout", true)
                }
                .joinTo(sb, ",") { m ->
                    "${m.name}(${m.parameterTypes.joinToString(",") { p -> p.simpleName }})"
                }
            sb.append("]")
            sb.toString()
        }.getOrElse { "diagnose failed: ${it.javaClass.simpleName}: ${it.message}" }
    }
}
