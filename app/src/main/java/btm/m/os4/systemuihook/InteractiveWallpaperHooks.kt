// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.KeyguardManager
import android.app.BroadcastOptions
import btm.m.os4.systemuihook.newnotificationcenter.ImmersiveShadeController
import btm.m.os4.systemuihook.newnotificationcenter.ShadePresentation
import btm.m.os4.systemuihook.newnotificationcenter.PersonaShadeWallpaper
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Method

internal const val POSTER_PROGRESS = "btm.m.os4.systemuihook.wallpaper.progress"

/** Synchronizes Keyguard with the scene attached to Xiaomi's wallpaper engines. */
internal class InteractiveWallpaperHooks(private val module: HyperSystemUiModule) {
    private var installed = false
    private var clock = WeakReference<View>(null)
    @Volatile private var sceneId: String? = null
    private val selected get() = sceneId != null
    private var depth: WallpaperClockDepth? = null
    private var locked = false
    private var dragging = false
    private var lastProgressSent = 0L
    private var effect: PosterClockEffect? = null
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            part("wallpaper state") {
                when (intent.action) {
                    POSTER_STATUS -> if (sentFromPackage == "com.miui.miwallpaper") {
                        select(if (intent.getBooleanExtra("ready", false))
                            intent.getStringExtra("sceneId") ?: PersonaTrack.LEGACY else null,
                            intent.getBooleanExtra("clockDepth", false))
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        PersonaShadeWallpaper.pause()
                        dragging = false
                        // Stop the Persona animation. Full-screen AOD animates the same masked
                        // time groups as Keyguard, including after isInteractive becomes false.
                        effect?.dispose()
                        effect = null
                    }
                    Intent.ACTION_WALLPAPER_CHANGED -> {
                        // A home-only change can report the same lock track. Wait for its identity.
                        if (depth == null) select(null)
                        query(context)
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        clock.get()?.let(::refresh)
                        query(context)
                    }
                }
            }
        }
    }

    private fun select(id: String?, useDepth: Boolean = false) {
        if (id != null && id != PersonaTrack.LEGACY && !PersonaTrack.idPattern.matches(id)) return
        val depthId = id?.takeIf { useDepth && !PersonaTrack.isPersona(it) }
        if (id == sceneId && (depthId != null) == (depth != null)) return
        depth?.dispose()
        depth = depthId?.let { WallpaperClockDepth(module, it) }
        effect?.dispose()
        effect = null
        sceneId = id
        ImmersiveShadeController.setPersonaLock(id, depth?.forShade())
        clock.get()?.let { view ->
            depth?.attach(view)
            refresh(view)
        }
    }

    private fun query(context: Context) {
        context.sendBroadcast(Intent(POSTER_QUERY).setPackage("com.miui.miwallpaper"), null,
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
    }

    private fun sendProgress(context: Context, ratio: Float, duration: Long, unlock: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!unlock && duration <= 0L && ratio > 0f && ratio < 1f && now - lastProgressSent < 4L) return
        lastProgressSent = now
        context.sendBroadcast(
            Intent(POSTER_PROGRESS)
                .setPackage("com.miui.miwallpaper")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("ratio", ratio.coerceIn(0f, 1f))
                .putExtra("duration", duration.coerceAtLeast(0L))
                .putExtra("unlock", unlock),
            null,
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
        )
    }

    private fun register(context: Context) {
        if (registered) return
        val app = context.applicationContext ?: context
        app.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_WALLPAPER_CHANGED)
            addAction(POSTER_STATUS)
        }, Context.RECEIVER_EXPORTED)
        registered = true
        query(app)
    }

    fun install(loader: ClassLoader) {
        if (installed || !ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        installed = true
        PersonaShadeWallpaper.source = { sceneId?.let { PersonaSource.find(module, it) } }
        part("application") {
            val app = loader.loadClass("com.android.systemui.SystemUIApplication")
            after(app.getDeclaredMethod("onCreate")) { owner, _ -> register(owner as Context) }
        }
        part("clock") {
            val host = loader.loadClass("com.android.keyguard.clock.KeyguardClockContainer")
            after(host.getDeclaredMethod("onAttachedToWindow")) { owner, _ ->
                val view = owner as View
                register(view.context)
                if (view.display?.displayId != 0 || ShadePresentation.isHostedClock(view)) return@after
                clock.get()?.takeUnless { it === view }?.let(::detach)
                clock = WeakReference(view)
                depth?.attach(view)
                refresh(view)
            }
            after(host.getDeclaredMethod("onDetachedFromWindow")) { owner, _ ->
                if (owner === clock.get()) detach(owner)
            }
            after(host.getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType)) { owner, chain ->
                if (owner === clock.get() && selected && locked && chain.getArg(0) == View.VISIBLE &&
                    owner.context.getSystemService(PowerManager::class.java)?.isInteractive == true) {
                    effect?.wake()
                }
            }
        }
        part("keyguard") {
            val state = loader.loadClass("com.android.systemui.statusbar.policy.KeyguardStateControllerImpl")
            after(state.getDeclaredMethod("notifyKeyguardState", Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType)) { _, chain ->
                val view = clock.get() ?: return@after
                val showing = chain.getArg(0) == true
                val occluded = chain.getArg(1) == true
                val wasLocked = locked
                locked = showing && !occluded
                dragging = false
                if (wasLocked && !showing && !occluded) {
                    sendProgress(view.context, 1f, 260L, unlock = true)
                }
                if (sceneId?.let { !PersonaTrack.isPersona(it) } == true) return@after
                if (selected && !occluded) {
                    if (showing && view.context.getSystemService(PowerManager::class.java)?.isInteractive == true) {
                        effect?.wake()
                    } else effect?.sleep()
                } else effect?.sleep()
            }
        }
        part("progress") {
            val manager = loader.loadClass("com.android.systemui.shade.ShadeExpansionStateManager")
            after(manager.getDeclaredMethod("onPanelExpansionChanged", Float::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)) { _, chain ->
                if (!selected || !locked) return@after
                val view = clock.get() ?: return@after
                val fraction = chain.getArg(0) as Float
                if (!fraction.isFinite()) return@after
                val progress = (1f - fraction).coerceIn(0f, 1f)
                if (chain.getArg(2) == true && fraction < 1f && view.isShown) {
                    dragging = true
                    effect?.seek(progress)
                    sendProgress(view.context, progress, 0L)
                } else if (dragging) {
                    dragging = false
                    effect?.wake()
                    // Only snap back to Lock when still locked and clearly canceled; otherwise let unlock/HOME win.
                    if (locked && fraction >= 0.5f) {
                        sendProgress(view.context, 0f, 260L)
                    }
                }
            }
        }
    }

    private fun refresh(view: View) {
        locked = view.context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        dragging = false
        // Keyguard reports unlocked before its exit animation has finished. The depth
        // mask follows the selected scene and clock attachment, never this logical state.
        if (sceneId?.let { !PersonaTrack.isPersona(it) } == true) return
        if (!selected || view.context.getSystemService(PowerManager::class.java)?.isInteractive != true) {
            effect?.dispose()
            effect = null
            return
        }
        if (effect == null) part("clock mesh") { effect = PosterClockEffect(view) }
        if (locked) {
            effect?.wake()
        } else effect?.sleep()
    }

    private fun detach(view: View) {
        if (clock.get() !== view) return
        effect?.dispose()
        effect = null
        dragging = false
        depth?.detach()
        clock.clear()
    }

    private fun after(method: Method, action: (Any, io.github.libxposed.api.XposedInterface.Chain) -> Unit) {
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("interactive-wallpaper-" + method.name)
            .intercept { chain ->
                val result = chain.proceed()
                chain.thisObject?.let { runCatching { action(it, chain) } }
                result
            }
    }

    private fun part(name: String, action: () -> Unit) {
        runCatching(action).onFailure {
            HookModuleLogger.log(module, ModuleLog.WARN, "HyperSystemUiHook", "Interactive wallpaper $name unavailable", it)
        }
    }
}

/** Sample the clock's own alpha so the red LIGHTEN layer also intersects the real glyphs. */
internal class PosterClockEffect(private val view: View) : Runnable {
    private val shader = RuntimeShader(CLOCK_SHADER)
    private val location = IntArray(2)
    private val motion = PosterMotion()
    private var applied = false
    private var active = false

    fun wake() {
        active = true
        motion.moveTo(PosterState.LOCKED, SystemClock.uptimeMillis())
        schedule()
    }

    fun seek(progress: Float) {
        motion.seek(progress)
        schedule()
    }

    fun sleep() {
        active = false
        motion.moveTo(PosterState.SLEEP, SystemClock.uptimeMillis())
        schedule()
    }

    private fun schedule() {
        view.removeCallbacks(this)
        if (view.isAttachedToWindow) view.postOnAnimation(this)
    }

    override fun run() {
        if (!view.isAttachedToWindow) return
        val now = SystemClock.uptimeMillis()
        val moving = motion.sample(now)
        if (!active && !moving) {
            dispose()
            return
        }
        val root = view.rootView
        if (root.height <= 0 || root.width <= 0 || !view.isShown) {
            if (moving) schedule() else dispose()
            return
        }
        if (!render(root, 0, 0, motion.lock, motion.home, posterPulse(now))) return
        if (moving || (active && motion.lock > 0f)) {
            view.postOnAnimationDelayed(this, if (moving) 0L else if (now % 500L >= 250L) 500L - now % 500L else 28L)
        }
    }

    // The shade has its own translated sheet and frame clock. Never start a second animator.
    fun renderShade(wallpaper: View, unlock: Float, pulse: Float) {
        if (wallpaper.width <= 0 || wallpaper.height <= 0 || !view.isAttachedToWindow) return
        wallpaper.getLocationOnScreen(location)
        render(wallpaper, location[0], location[1], 1f - unlock, unlock, pulse)
    }

    private fun render(root: View, x: Int, y: Int, lock: Float, home: Float, pulse: Float): Boolean {
        val scale = maxOf(root.width / POSTER_WIDTH, root.height / POSTER_HEIGHT)
        view.getLocationOnScreen(location)
        runCatching {
            shader.setFloatUniform("offset", location[0] - x - (root.width - POSTER_WIDTH * scale) / 2f,
                location[1] - y - (root.height - POSTER_HEIGHT * scale) / 2f)
            shader.setFloatUniform("zoom", scale)
            shader.setFloatUniform("pulse", pulse)
            shader.setFloatUniform("locked", lock)
            shader.setFloatUniform("home", home)
            view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "glyphs"))
            applied = true
        }.onFailure { dispose(); return false }
        return true
    }

    fun dispose() {
        view.removeCallbacks(this)
        if (applied) view.setRenderEffect(null)
        applied = false
    }

    companion object {
        // Inverse first two bands of the Floating backdrop mesh, then the Vector 4 triangle.
        private const val CLOCK_SHADER = """
            uniform shader glyphs;
            uniform float2 offset;
            uniform float zoom;
            uniform float pulse;
            uniform float locked;
            uniform float home;

            float row(float x, float4 a, float end) {
                if (x < .25) return mix(a.x, a.y, x * 4.);
                if (x < .52394366) return mix(a.y, a.z, (x - .25) / .27394366);
                if (x < .75) return mix(a.z, a.w, (x - .52394366) / .22605634);
                return mix(a.w, end, (x - .75) * 4.);
            }

            half4 main(float2 p) {
                float2 q = (p + offset) / zoom;
                float x = q.x / 1170.;
                float y = q.y / 2532.;
                float t = row(x,float4(.048279,.027157,.006658,-.012981),-.033039);
                float b = row(x,float4(.297240,.272128,.243256,.220022),.194287);
                float v = y < b ? .25 * (y-t)/(b-t) : .25 + .25 * (y-b)/(.5-b);
                float u = row(x,float4(0.,.25,.5,.75),1.);
                float2 src = float2(mix(x,u,1.-smoothstep(.25,.5,v)),v) * float2(1170.,2532.);
                float2 d = (q - float2(584., -156.5 + 625. * locked)) / pulse;
                float a = .0993892 - .0166712 * locked + .0000946 * home;
                float2 f = float2(d.x*cos(a)-d.y*sin(a), d.x*sin(a)+d.y*cos(a));
                float edge = min(min(f.y + .218*f.x + 77.5, .21*f.x + 114. - f.y),
                                 370. - .46*f.y - f.x);
                half4 c = glyphs.eval(p + (src-q)*zoom*(1.-home));
                half mask = half(1.-smoothstep(.33,.5,y));
                half red = half(smoothstep(-1.,1.,edge)) * c.a;
                return mix(c, half4(red,0.,0.,c.a), mask);
            }
        """
    }
}
