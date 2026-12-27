// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Parcelable
import android.view.View
import android.view.ViewGroup
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.util.Collections
import java.util.WeakHashMap

// Tablet MIUISecurityCenterPad 13.8.1-pad glass background drawable referenced by TurboLayout.S().
// Validated at runtime via getResourceName before use; harmless if absent on another build.
private const val PAD_GLASS_BG_RES = 2131103607

/** SecurityCenter :ui surfaces. No App Vault, icon, or child-content hooks. */
internal class SidebarHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private lateinit var targets: SidebarTargets
    private var installed = false
    private var dockType: Class<*>? = null
    private val cards = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val recipes = Collections.synchronizedMap(WeakHashMap<View, SoftGlassRecipeCache>())
    @Volatile private var settings = SidebarSettings()
    @Volatile private var toolboxGlass = SidebarToolboxGlassSettings()
    private var global: SoftGlassRuntimeSettings? = null
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val toolboxLoggedDocks = Collections.synchronizedSet(HashSet<String>())
    @Volatile private var padMaterial: String? = null
    @Volatile private var padUFired = false
    private val padApplied = Collections.synchronizedMap(WeakHashMap<View, Boolean>())

    fun install(loader: ClassLoader, preferences: SharedPreferences, info: ApplicationInfo) {
        if (installed) return
        if (!ModuleSafetyRuntime.allows(SafetySection.GLASS)) {
            log("Sidebar install blocked: safety policy disallows GLASS")
            return
        }
        val initial = readSidebarSettings(preferences)
        val initialToolboxGlass = readSidebarToolboxGlassSettings(preferences)
        if (!initial.glass.enabled && !initial.unifyCards && !initialToolboxGlass.enabled) return
        val supportsToolbox = RequiredVersion.SIDEBAR.matchesApk(info)
        val archivePkg = runCatching {
            RequiredVersion.systemPackageManager().getPackageArchiveInfo(info.sourceDir, 0)
        }.getOrNull()
        val archiveVersion = archivePkg?.let { "${it.versionName} (${it.longVersionCode})" } ?: "unavailable"
        log(
            "Sidebar install: process=${runCatching { android.app.Application.getProcessName() }.getOrNull()} " +
                "pkg=${info.packageName} apkVersion=$archiveVersion expected=${RequiredVersion.SIDEBAR.version} " +
                "versionMatched=$supportsToolbox glass=${initial.glass.enabled} unifyCards=${initial.unifyCards} " +
                "toolboxGlass=${initialToolboxGlass.enabled}",
        )
        installed = true
        settings = initial
        // The exact version only proves the phone V14_2_1 mapping. On unmatched builds (tablet
        // / channel gamebooster-dock components) still load the switch and attempt reflection;
        // resolution + runtime checks decide whether anything is applied.
        toolboxGlass = initialToolboxGlass
        global = SoftGlassRuntimeSettings(preferences)
        // Unmatched / tablet SecurityCenter builds ship a different obfuscated component.
        // Copy the host APK to Downloads once so the real mapping can be reverse-engineered.
        HostApkExporter.exportIfNeeded(
            info.sourceDir,
            archivePkg?.versionName,
            archivePkg?.longVersionCode ?: 0L,
            supportsToolbox,
        ) { message, error -> log(message, error) }
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith(SIDEBAR_PREFIX)) settings = readSidebarSettings(preferences)
            if (key == null || key.startsWith(SIDEBAR_TOOLBOX_GLASS_PREFIX)) {
                toolboxGlass = readSidebarToolboxGlassSettings(preferences)
            }
        }.also(preferences::registerOnSharedPreferenceChangeListener)
        runCatching {
            // Return-type discovery follows the reference and avoids hardcoding p0.
            dockType = loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
                .getDeclaredMethod("getDockLayout").returnType
        }.onFailure { log("Could not resolve sidebar DockLayout", it) }
        installOpticalHooks()
        // Tablet MIUISecurityCenterPad uses the rq material root + TurboLayout.U() background entry.
        // Install before version-specific target resolution so a resolve failure cannot block it.
        val padGlassInstalled = runCatching { installPadToolboxGlass(loader) }.getOrDefault(false)
        if (padGlassInstalled) padMaterial = "rq"
        targets = runCatching { SidebarTargets.resolve(loader) }.getOrElse {
            log("Could not identify sidebar card targets; ${SidebarTargets.diagnose(loader)}", it)
            // Tablet / channel builds share the version but ship different obfuscation.
            // Dump the real dex class/method layout so a tablet mapping can be added.
            SidebarDiagnostics.dumpAsync(loader) { msg -> log(msg) }
            return
        }
        log(
            "Sidebar targets resolved: adapter=${targets.adapter} allApps=${targets.allAppsPanel} " +
                "material=${targets.material}.${targets.materialGlassCheck} turboBg=${targets.turboFinalBackgroundMethod} " +
                "applyGlass=${targets.turboApplyGlassMethod} applyShadow=${targets.turboApplyShadowMethod}",
        )

        // These adapters own the exact material roots, including plain FrameLayouts.
        // Avoid hooking the shared blur helper on unrelated surfaces such as toasts.
        installToolCard(loader, targets.video, targets.videoMaterialMethod, "b") // VideoBoxViewAdapter
        installToolCard(loader, targets.conversation, targets.conversationMaterialMethod, "d") // ConversationViewAdapter
        // GameTurboMainView.o() applies the background and outline to the receiver itself.
        installToolCard(loader, targets.gameMainView, "o")
        installAllAppsMaterial(loader)
        if (!padGlassInstalled && (supportsToolbox || toolboxGlass.enabled)) installToolboxSidebarGlass(loader)
    }

    private fun installAllAppsMaterial(loader: ClassLoader) {
        runCatching {
            val helper = loader.loadClass(targets.allAppsMaterialHelper)
            val method = if (targets.allAppsMaterialHasDockMode) {
                helper.getDeclaredMethod("c", ViewGroup::class.java, Context::class.java, Boolean::class.javaPrimitiveType)
            } else {
                helper.getDeclaredMethod("c", ViewGroup::class.java, Context::class.java)
            }
            val glassEnabled = if (targets.allAppsMaterialHasDockMode) {
                loader.loadClass("${targets.material}.g").getDeclaredMethod(targets.materialGlassCheck, Context::class.java)
            } else null
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:all-apps-material").intercept { chain ->
                    val view = chain.getArg(0) as? View
                    if (view != null) cards[view] = true
                    val context = chain.getArg(1) as? Context
                    val result = if (
                        targets.allAppsMaterialHasDockMode &&
                        toolboxGlass.enabled &&
                        chain.getArg(2) == false &&
                        context != null &&
                        glassEnabled?.invoke(null, context) == true
                    ) {
                        chain.proceed(arrayOf(chain.getArg(0), chain.getArg(1), true))
                    } else {
                        chain.proceed()
                    }
                    if (view != null && settings.unifyCards) applyNativeGlass(view, loader)
                    result
                }
        }.onFailure { log("Could not install sidebar all-apps material", it) }
    }

    private fun installToolboxSidebarGlass(loader: ClassLoader) {
        val finalBgName = targets.turboFinalBackgroundMethod
        val applyGlassName = targets.turboApplyGlassMethod
        val applyShadowName = targets.turboApplyShadowMethod
        if (finalBgName == null || applyGlassName == null || applyShadowName == null) {
            log(
                "Toolbox glass skipped: target mapping lacks turbo bg/glass/shadow methods " +
                    "(bg=$finalBgName glass=$applyGlassName shadow=$applyShadowName)",
            )
            SidebarDiagnostics.dumpAsync(loader) { msg -> log(msg) }
            return
        }
        runCatching {
            val turbo = loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
            val finalBg = turbo.getDeclaredMethod(finalBgName)
            val getDock = turbo.getDeclaredMethod("getDockLayout")
            val getDockWindowType = turbo.getDeclaredMethod("getDockWindowType")
            val isGeneralDock = getDockWindowType.returnType.getDeclaredMethod("f")
            val applyGlass = turbo.getDeclaredMethod(applyGlassName).apply { isAccessible = true }
            val applyShadow = turbo.getDeclaredMethod(applyShadowName).apply { isAccessible = true }
            val glassEnabled = loader.loadClass("${targets.material}.g")
                .getDeclaredMethod(targets.materialGlassCheck, Context::class.java)
            val clearBlend = View::class.java.getMethod("clearMiBackgroundBlendColor")
            hookDeoptimized(finalBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:toolbox-dock-glass").intercept { chain ->
                    val result = chain.proceed()
                    if (toolboxGlass.enabled) {
                        runCatching {
                            val owner = chain.thisObject ?: return@runCatching
                            val dock = getDock.invoke(owner) as? View ?: return@runCatching
                            val dockWindowType = getDockWindowType.invoke(owner) ?: return@runCatching
                            val generalDock = isGeneralDock.invoke(dockWindowType) as? Boolean
                            val glassAllowed = glassEnabled.invoke(null, dock.context) as? Boolean
                            val tablet = runCatching {
                                // sw600dp is the official large-screen / tablet threshold.
                                dock.context.resources.configuration.smallestScreenWidthDp >= 600
                            }.getOrDefault(false)
                            // Phones only apply to the non-general game dock. Tablet sidebar
                            // layouts may report generalDock=true even for the toolbox surface,
                            // so on tablets keep the material-support check but drop that veto.
                            val shouldApply = glassAllowed == true && (tablet || generalDock == false)
                            val probeKey = "${dock.javaClass.name}|${dockWindowType.javaClass.name}|general=$generalDock|glass=$glassAllowed|tablet=$tablet|apply=$shouldApply"
                            if (toolboxLoggedDocks.add(probeKey)) {
                                log("Toolbox dock probe: $probeKey")
                            }
                            if (shouldApply) {
                                runCatching { clearBlend.invoke(dock) }
                                applyGlass.invoke(owner)
                                applyShadow.invoke(owner)
                                log("Toolbox dock glass applied: tablet=$tablet general=$generalDock")
                            }
                        }.onFailure { log("Could not restore soft glass on toolbox sidebar", it) }
                    }
                    result
                }
        }.onFailure { log("Could not install toolbox sidebar glass hook", it) }
    }

    private fun isSurface(view: View): Boolean = dockType?.isInstance(view) == true || cards.containsKey(view)

    private fun installOpticalHooks() {
        runCatching {
            val method = View::class.java.getMethod("setMiGlass", FloatArray::class.java)
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:glass-parameters").intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val input = chain.getArg(0) as? FloatArray ?: return@intercept chain.proceed()
                    val local = settings
                    if (!local.glass.enabled || !isSurface(view) || !hasSoftGlassRecipe(input)) return@intercept chain.proceed()
                    val glass = resolveSidebarGlass(local, global?.settings ?: SoftGlassSettings())
                    val cache = synchronized(recipes) { recipes.getOrPut(view) { SoftGlassRecipeCache() } }
                    chain.proceedWith(view, arrayOf(cache.tune(input, glass)))
                }
        }.onFailure { log("Sidebar setMiGlass unavailable", it) }
        runCatching {
            val method = View::class.java.getMethod("setMiGlassBlurRadius", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:glass-blur").intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val local = settings
                    if (!local.glass.enabled || !isSurface(view)) return@intercept chain.proceed()
                    val glass = resolveSidebarGlass(local, global?.settings ?: SoftGlassSettings())
                    chain.proceedWith(view, arrayOf(
                        softGlassBlur(chain.getArg(0) as Int, glass.refractionBlur),
                        softGlassBlur(chain.getArg(1) as Int, glass.refractionBlur),
                    ))
                }
        }.onFailure { log("Sidebar glass blur API unavailable", it) }
    }

    private fun installToolCard(loader: ClassLoader, name: String, methodName: String, fieldName: String? = null) {
        runCatching {
            val type = loader.loadClass(name)
            val field = fieldName?.let { type.getDeclaredField(it).apply { isAccessible = true } }
            val method = type.getDeclaredMethod(methodName)
            if (field == null) {
                check(ViewGroup::class.java.isAssignableFrom(type) && method.returnType == Void.TYPE)
            }
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:tool-card:$name").intercept { chain ->
                    runCatching {
                        val preView = (if (field == null) chain.thisObject else field.get(chain.thisObject)) as? View
                        if (preView != null) cards[preView] = true
                    }
                    val result = chain.proceed()
                    runCatching {
                        val view = (if (field == null) chain.thisObject else field.get(chain.thisObject)) as? View
                        if (view != null) {
                            cards[view] = true
                            if (settings.unifyCards) applyNativeGlass(view, loader)
                        }
                    }.onFailure { log("Could not apply sidebar card material: $name", it) }
                    result
                }
        }.onFailure { log("Could not install sidebar card material: $name", it) }
    }

    /** Reuse the host's exact Dock/AllApps token and material adapter, including blur radii.
     * Resolve the complete recipe and APIs before changing the view. Never invent a fallback.
     */
    private fun applyNativeGlass(view: View, loader: ClassLoader) {
        runCatching {
            val materialPkg = padMaterial ?: targets.material
            val token = loader.loadClass("com.miui.gamebooster.utils.q").getField("a").get(null) ?: return
            val builderType = loader.loadClass("miuix.theme.token.MaterialToken\$b")
            val builder = builderType.getConstructor(Int::class.javaPrimitiveType).newInstance(40)
            builderType.getDeclaredMethod("i", token.javaClass).invoke(builder, token)
            val material = builderType.getDeclaredMethod("a").invoke(builder) ?: return
            val adapterType = loader.loadClass("${materialPkg}.j")
            val adapter = adapterType.getDeclaredMethod("a", Parcelable::class.java).invoke(null, material) ?: return
            val glass = adapterType.getDeclaredMethod("e").invoke(adapter) ?: return
            val recipe = glass.javaClass.getField("a").get(glass) as? FloatArray ?: return
            if (!hasSoftGlassRecipe(recipe)) return
            val apply = loader.loadClass("${materialPkg}.g").getDeclaredMethod("c", View::class.java, glass.javaClass)
            val clearBlend = View::class.java.getMethod("clearMiBackgroundBlendColor")
            // Do not change background blur/scale/opacity or any View alpha/geometry.
            apply.invoke(null, view, glass)
            clearBlend.invoke(view)
            val transparent = view.resources.getIdentifier("transparent", "color", "com.miui.securitycenter")
            if (transparent != 0) view.setBackgroundResource(transparent)
        }.onFailure { log("Could not apply native sidebar glass", it) }
    }

    /**
     * Tablet MIUISecurityCenterPad 13.8.1-pad (longVersionCode 40011381) ships the `rq` material
     * root and TurboLayout.U() as the final dock-background entry. The host gates its native glass
     * behind rq.g.u(ctx) = w() && s(ctx) && r(ctx) (system props + background_blur_enable /
     * material_style Secure settings), which default off on the tablet, so TurboLayout.S()'s
     * rq.g.c(dock, rq.j.a(token).e()) recipe is skipped and the phone s0/q0/r0 mapping is absent.
     *
     * Hook the public final-background entry U() and re-run the host's exact glass recipe on the
     * dock container (getDockLayout(), type p0). A one-shot getDockLayout() fallback covers a
     * build that applies the background before U(). Every reflection call is guarded, so a missing
     * system MiGlass API can never crash the host. Returns true when this tablet path is installed.
     */
    private fun installPadToolboxGlass(loader: ClassLoader): Boolean {
        val turboClass = runCatching {
            loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
        }.getOrNull() ?: return false
        val gClass = runCatching { loader.loadClass("rq.g") }.getOrNull() ?: return false
        // U() is void and parameterless on the tablet; on phone V14_2_1 "U" is a boolean isLeft
        // getter, so the return-type check keeps the two builds mutually exclusive.
        val uMethod = turboClass.declaredMethods.firstOrNull {
            it.name == "U" && it.parameterTypes.isEmpty() && it.returnType == Void.TYPE
        } ?: return false
        val getDock = runCatching { turboClass.getDeclaredMethod("getDockLayout") }.getOrNull() ?: return false
        val nClass = runCatching { loader.loadClass("com.miui.common.utils.n") }.getOrNull()
        val passWindow = nClass?.let {
            runCatching { it.getDeclaredMethod("k", View::class.java, Boolean::class.javaPrimitiveType) }.getOrNull()
        }
        val jClass = runCatching { loader.loadClass("rq.j") }.getOrNull() ?: return false
        val tokenField = runCatching {
            loader.loadClass("com.miui.gamebooster.utils.q").getField("a")
        }.getOrNull() ?: return false
        val builderClass = runCatching {
            loader.loadClass("miuix.theme.token.MaterialToken\$b")
        }.getOrNull() ?: return false
        val builderCtor = runCatching {
            builderClass.getConstructor(Int::class.javaPrimitiveType)
        }.getOrNull() ?: return false
        val adapterCreate = runCatching {
            jClass.getDeclaredMethod("a", Parcelable::class.java)
        }.getOrNull() ?: return false
        val adapterGlass = runCatching { jClass.getDeclaredMethod("e") }.getOrNull() ?: return false
        uMethod.isAccessible = true
        getDock.isAccessible = true

        fun buildGlass(): Any? {
            val token = tokenField.get(null) ?: return null
            val builder = builderCtor.newInstance(40)
            builderClass.getDeclaredMethod("i", token.javaClass).invoke(builder, token)
            val material = builderClass.getDeclaredMethod("a").invoke(builder) ?: return null
            val adapter = adapterCreate.invoke(null, material) ?: return null
            return adapterGlass.invoke(adapter)
        }

        fun gBool(name: String, ctx: Context?, withCtx: Boolean): Boolean? = runCatching {
            if (withCtx) {
                gClass.getDeclaredMethod(name, Context::class.java).invoke(null, ctx) as? Boolean
            } else {
                gClass.getDeclaredMethod(name).invoke(null) as? Boolean
            }
        }.getOrNull()

        fun applyToDock(turbo: View, dock: View) {
            // Mirror TurboLayout.S()'s material branch: glass base drawable + pass-window blur +
            // rq.g.c(View, rq.j$d) MiGlass material.
            runCatching {
                val res = dock.resources
                val resName = res.getResourceName(PAD_GLASS_BG_RES)
                if (resName != null && resName.startsWith("${dock.context.packageName}:drawable/")) {
                    dock.setBackgroundResource(PAD_GLASS_BG_RES)
                }
            }
            passWindow?.invoke(null, turbo, true)
            passWindow?.invoke(null, dock, true)
            val glass = buildGlass() ?: return
            val cMethod = gClass.declaredMethods.firstOrNull { m ->
                m.name == "c" && m.parameterTypes.size == 2 &&
                    View::class.java.isAssignableFrom(m.parameterTypes[0]) &&
                    m.parameterTypes[1].isInstance(glass)
            } ?: gClass.getDeclaredMethod("c", View::class.java, glass.javaClass)
            cMethod.isAccessible = true
            cMethod.invoke(null, dock, glass)
            padApplied[dock] = true
        }

        val probeLogged = Collections.synchronizedSet(HashSet<String>())
        hookDeoptimized(uMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("sidebar:pad-toolbox-glass").intercept { chain ->
                val result = chain.proceed()
                if (toolboxGlass.enabled) {
                    runCatching {
                        val owner = chain.thisObject as? View ?: return@runCatching
                        val dock = getDock.invoke(owner) as? View ?: return@runCatching
                        val sw = dock.context.resources.configuration.smallestScreenWidthDp
                        val probeKey = "${dock.javaClass.name}|$sw"
                        if (probeLogged.add(probeKey)) {
                            log(
                                "Pad toolbox probe: dock=${dock.javaClass.name} sw=$sw " +
                                    "u=${gBool("u", dock.context, true)} s=${gBool("s", dock.context, true)} " +
                                    "v=${gBool("v", null, false)} w=${gBool("w", null, false)} " +
                                    "p=${gBool("p", null, false)} passWindow=${passWindow != null}",
                            )
                        }
                        applyToDock(owner, dock)
                        padUFired = true
                        log("Pad toolbox glass applied via U")
                    }.onFailure { log("Pad toolbox glass apply failed", it) }
                }
                result
            }
        hookDeoptimized(getDock).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("sidebar:pad-dock-fallback").intercept { chain ->
                val result = chain.proceed()
                if (toolboxGlass.enabled && !padUFired && result is View) {
                    runCatching {
                        if (padApplied[result] != true) {
                            val owner = chain.thisObject as? View ?: return@runCatching
                            applyToDock(owner, result)
                            log("Pad toolbox glass applied via dock fallback")
                        }
                    }.onFailure { log("Pad dock fallback failed", it) }
                }
                result
            }
        log("Pad toolbox glass hooks installed (rq material + TurboLayout.U)")
        return true
    }

    private fun log(message: String, error: Throwable? = null) {
        HookModuleLogger.log(module, ModuleLog.WARN, logTag, message, error)
        SidebarDiagFile.append(logTag, message, error)
    }
}
