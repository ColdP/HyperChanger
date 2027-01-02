// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Extend Xiaomi's own linkage player. No extra surface or wallpaper service. */
internal class InteractiveWallpaperEngineHooks(private val module: HyperSystemUiModule) {
    private val root = "com.miui.miwallpaper."
    private val main = Handler(Looper.getMainLooper())
    private val players = WeakHashMap<Any, Player>()
    private val lastVisible = WeakHashMap<Any, Boolean>()
    private lateinit var animator: Field
    private lateinit var current: Field
    private lateinit var seek: Method
    private lateinit var cancel: Method
    private var installed = false
    @Volatile private var lastHostState = -1
    private fun liveRenderEnabled(): Boolean = runCatching {
        module.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
            .getBoolean(KEY_DYN_WP_TENDIES_LIVE_RENDER, false)
    }.getOrDefault(false)
    private fun dbg(msg: String, err: Throwable? = null) {
        runCatching {
            HookModuleLogger.log(
                module,
                if (err != null) ModuleLog.WARN else ModuleLog.INFO,
                "HCTendiesDbg",
                msg,
                err,
            )
        }
        runCatching {
            val f = java.io.File("/data/user/0/com.miui.miwallpaper/files/hc-tendies-dbg.log")
            f.parentFile?.mkdirs()
            val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            val line = "$ts $msg" + (if (err != null) " :: ${err::class.java.simpleName}: ${err.message}" else "") + "\n"
            f.appendText(line)
        }
    }
    @Volatile private var report: Runnable? = null

    fun install(loader: ClassLoader) {
        if (installed) return
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) {
            dbg("blocked by ModuleSafetyRuntime LOCKSCREEN")
            return
        }
        installed = true
        val engine = loader.loadClass(root + "wallpaperservice.impl.LinkageVideoEngine")
        val player = loader.loadClass(root + "animation.LinkageVideoAnimator")
        animator = engine.declaredFields.single { it.type == player }.apply { isAccessible = true }
        val playerService = player.declaredFields.firstOrNull { it.type == WallpaperService::class.java }
            ?.apply { isAccessible = true }
        fun frameField(name: String, alias: String) = player.declaredFields.single {
            (it.name == name || it.name == alias) && it.type == Int::class.javaPrimitiveType
        }.apply { isAccessible = true }
        current = frameField("g", "f1865g")
        val total = frameField("h", "f1866h")
        seek = player.getDeclaredMethod("e", Int::class.javaPrimitiveType)
        cancel = player.getDeclaredMethod("a")
        val outer = engine.declaredFields.single { WallpaperService.Engine::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }

        val playerDMethod = player.getDeclaredMethod("d", Uri::class.java, SurfaceHolder::class.java)
        module.hookDeoptimized(playerDMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-player-${playerDMethod.declaringClass.simpleName}-${playerDMethod.name}")
            .intercept { chain ->
                val owner = chain.thisObject
                val path = chain.args.getOrNull(0)
                val holderArg = chain.args.getOrNull(1)
                if (owner == null) return@intercept chain.proceed()

                val rawPath = (path as? Uri)?.path
                val id = PersonaTrack.identity(rawPath, "linkage")
                val liveEnabled = id != null && id.startsWith("b") && liveRenderEnabled()
                if (liveEnabled && id != null) {
                    val ctx = runCatching { playerService?.get(owner) as? Context }.getOrNull()
                    val extracted = ctx?.let { TendiesLivePayload.extract(rawPath, id, it.cacheDir) }
                    if (ctx != null && extracted != null) {
                        var intercepted = false
                        protect("player.d live") {
                            remove(owner)
                            val savedVis = synchronized(players) { lastVisible[owner] }
                            val initFrame = runCatching { current.getInt(owner) }.getOrDefault(-1)
                            val homeFrame = PersonaTrack.home(id)
                            val loopSpec = PersonaTrack.readLoopSpec(rawPath, id)
                            val idlePerSide = loopSpec?.frames ?: PersonaTrack.IDLE_FRAMES_DEFAULT
                            val effectiveLoopSpec = loopSpec ?: PersonaTrack.LoopSpec(
                                idlePerSide,
                                if (idlePerSide >= PersonaTrack.IDLE_FRAMES_LONG - 2) PersonaTrack.IDLE_FPS_LONG
                                else PersonaTrack.IDLE_FPS_DEFAULT,
                            )
                            val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                                Configuration.UI_MODE_NIGHT_YES
                            runCatching { cancel.invoke(owner) }
                            val liveRenderer = TendiesLiveRenderer(ctx, extracted, dark) { m, e -> dbg(m, e) }.also { live ->
                                val sh = holderArg as? SurfaceHolder
                                if (sh?.surface?.isValid == true) {
                                    live.attachHolder(sh)
                                }
                                if (savedVis == true) live.setVisible(true)
                            }
                            dbg("player.d path=$rawPath id=$id initFrame=$initFrame home=$homeFrame idlePerSide=$idlePerSide loopFps=${effectiveLoopSpec.fps} savedVis=$savedVis live=true (MediaCodec bypassed)")
                            total.setInt(owner, homeFrame)
                            val track = Player(owner, id, idlePerSide, effectiveLoopSpec, liveRenderer)
                            synchronized(players) { players[owner] = track }
                            if (savedVis == true) track.visible(true)
                            if (initFrame in 0..homeFrame) track.position(initFrame)
                            scheduleReport()
                            intercepted = true
                        }
                        if (intercepted) return@intercept null
                    } else if (ctx != null) {
                        dbg("live enabled but no embedded payload in $rawPath; falling back to MP4 loop")
                    }
                }

                val result = chain.proceed()
                protect(playerDMethod.name) {
                    remove(owner)
                    val initFrame = runCatching { current.getInt(owner) }.getOrDefault(-1)
                    val origTotal = runCatching { total.getInt(owner) }.getOrDefault(-1)
                    val savedVis = synchronized(players) { lastVisible[owner] }
                    if (id == null) {
                        dbg("player.d path=$rawPath id=null initFrame=$initFrame origTotal=$origTotal savedVis=$savedVis")
                        return@protect
                    }
                    val homeFrame = PersonaTrack.home(id)
                    val loopSpec = if (id.startsWith("b")) PersonaTrack.readLoopSpec(rawPath, id) else null
                    val idlePerSide = when {
                        loopSpec != null -> loopSpec.frames
                        id.startsWith("b") && origTotal > homeFrame + 1 -> {
                            val raw = (origTotal - homeFrame - 1) / 2
                            if (raw >= PersonaTrack.IDLE_FRAMES_LONG - 2) PersonaTrack.IDLE_FRAMES_LONG
                            else PersonaTrack.IDLE_FRAMES_DEFAULT
                        }
                        else -> PersonaTrack.IDLE_FRAMES_DEFAULT
                    }
                    val effectiveLoopSpec = loopSpec ?: if (id.startsWith("b")) {
                        PersonaTrack.LoopSpec(
                            idlePerSide,
                            if (idlePerSide >= PersonaTrack.IDLE_FRAMES_LONG - 2) PersonaTrack.IDLE_FPS_LONG
                            else PersonaTrack.IDLE_FPS_DEFAULT,
                        )
                    } else null
                    dbg("player.d path=$rawPath id=$id initFrame=$initFrame origTotal=$origTotal idlePerSide=$idlePerSide loopFps=${effectiveLoopSpec?.fps} savedVis=$savedVis live=false")
                    // Keep the idle samples after Home outside the range driven by Folme.
                    total.setInt(owner, homeFrame)
                    val track = Player(owner, id, idlePerSide, effectiveLoopSpec, null)
                    synchronized(players) { players[owner] = track }
                    if (savedVis == true) track.visible(true)
                    if (initFrame in 0..homeFrame) track.position(initFrame)
                    scheduleReport()
                }
                result
            }

        // Resolve SurfaceHolder lifecycle method(s) across MiWallpaper R8 versions
        // (e.g. S in older builds; Q/R/l in 7.1.9.1-ALPHA).
        val surfaceMethods = engine.declaredMethods.filter {
            it.parameterCount == 1 &&
                it.parameterTypes[0] == SurfaceHolder::class.java &&
                it.returnType == Void.TYPE
        }
        val preferredSurface = surfaceMethods.filter { it.name == "S" }.ifEmpty { surfaceMethods }
        preferredSurface.forEach { method ->
            after(method) { owner, holderArg, _ ->
                val anim = animator.get(owner) ?: return@after
                val host = outer.get(owner) as? WallpaperService.Engine
                val vis = host?.isVisible == true
                synchronized(players) { lastVisible[anim] = vis }
                val track = find(anim)
                dbg("engine.${method.name}(SurfaceHolder) vis=$vis hasTrack=${track != null} live=${track?.live != null}")
                if (track != null) {
                    track.engine = WeakReference(owner)
                    val sh = holderArg as? SurfaceHolder
                    if (sh?.surface?.isValid == true) {
                        track.live?.attachHolder(sh)
                    } else {
                        track.live?.detachHolder()
                    }
                    track.visible(vis)
                }
            }
        }

        // Resolve visibility callback across MiWallpaper R8 versions
        // (h(Z) in older builds; g(Z) in 7.1.9.1-ALPHA).
        val visMethod = engine.declaredMethods.firstOrNull {
            it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                it.returnType == Void.TYPE &&
                (it.name == "h" || it.name == "g")
        } ?: engine.declaredMethods.firstOrNull {
            it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                it.returnType == Void.TYPE
        } ?: error("LinkageVideoEngine visibility method not found")
        after(visMethod) { owner, shown, _ ->
            val anim = animator.get(owner) ?: return@after
            val vis = shown == true
            synchronized(players) { lastVisible[anim] = vis }
            val track = find(anim)
            dbg("engine.${visMethod.name}(Boolean) vis=$vis hasTrack=${track != null}")
            track?.visible(vis)
        }

        after(player.getDeclaredMethod("b")) { owner, _, _ -> remove(owner) }

        // Resolve state transition callback across MiWallpaper R8 versions
        // (N(DeviceState, Z) in older builds; M(DeviceState, Z) in 7.1.9.1-ALPHA).
        val transition = engine.declaredMethods.firstOrNull {
            it.parameterCount == 2 &&
                it.parameterTypes[0].isEnum &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                (it.name == "N" || it.name == "M")
        } ?: engine.declaredMethods.single {
            it.parameterCount == 2 &&
                it.parameterTypes[0].isEnum &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType
        }
        module.hookDeoptimized(transition).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-transition").intercept { chain ->
                protect("transition") {
                    val state = chain.getArg(0) as? Enum<*>
                    val aod = state?.ordinal == 0
                    val track = find(animator.get(chain.thisObject))
                    dbg("engine.${transition.name} state=${state?.name} ord=${state?.ordinal} aod=$aod hasTrack=${track != null}")
                    track?.transition(aod)
                    state?.ordinal?.let { lastHostState = it }
                    if (track?.live != null) {
                        when (state?.ordinal) {
                            0 -> track.live.setAnchorState(0f)
                            1 -> track.live.setAnchorState(1f)
                            2 -> track.live.setAnchorState(2f)
                        }
                    }
                }
                chain.proceed()
            }

        module.hookDeoptimized(seek).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-player-${seek.declaringClass.simpleName}-${seek.name}")
            .intercept { chain ->
                val owner = chain.thisObject
                val frame = chain.args.getOrNull(0) as? Int
                val track = find(owner)
                if (track?.live != null) {
                    if (frame != null) {
                        protect("seek live") { track.position(frame) }
                    }
                    return@intercept null
                }
                val result = chain.proceed()
                if (frame != null) {
                    protect(seek.name) { track?.position(frame) }
                }
                result
            }

        protect("fullscreen AOD") {
            val fullscreen = loader.loadClass(root + "utils.FullscreenAodUtil")
            val enabled = fullscreen.getDeclaredMethod("b")
            val state = transition.parameterTypes[0].enumConstants!!.first()
            val service = engine.declaredFields.single { it.type == WallpaperService::class.java }
                .apply { isAccessible = true }
            // Device status 2 is reported on DOZE / DOZE_SUSPEND. Allow the host's native
            // spring to finish first. Recover only if the player missed the sleep command.
            after(fullscreen.getDeclaredMethod("d", Int::class.javaPrimitiveType)) { _, status, _ ->
                if (status != 2 || enabled.invoke(null) != true) return@after
                val active = synchronized(players) { players.values.toList() }
                active.forEach { track ->
                    val owner = track.engine?.get() ?: return@forEach
                    val power = (service.get(owner) as Context).getSystemService(PowerManager::class.java)
                    if (power?.isInteractive != false) return@forEach
                    track.transition(true)
                    main.postDelayed({
                        protect("AOD settle") {
                            if (track.needsAodFrame() && !power.isInteractive &&
                                enabled.invoke(null) == true && find(animator.get(owner)) === track) {
                                transition.invoke(owner, state, false)
                            }
                        }
                    }, 850L)
                }
            }
        }
        protect("gesture") {
            var lastDragLog = 0L
            fun dispatchDrag(owner: Any, source: String, ratioArg: Any?, durationArg: Any?): Boolean {
                val r = (ratioArg as? Float) ?: return false
                val d = (durationArg as? Long) ?: 0L
                // Block MiWallpaper's post-unlock reset (ratio=0.000 right after HOME) from flashing back to Lock.
                if (lastHostState == 2 && r <= 0f && d == 0L) {
                    dbg("drag blocked reset src=$source ratio=${"%.3f".format(r)} host=$lastHostState")
                    return true
                }
                if (lastHostState != -1 && lastHostState != 1) return false
                val matched = runCatching { find(animator.get(owner)) }.getOrNull()
                val targets = if (matched != null) {
                    listOf(matched)
                } else {
                    synchronized(players) { players.values.filter { it.live != null } }
                }
                val now = SystemClock.uptimeMillis()
                if (now - lastDragLog >= 80L || r <= 0f || r >= 1f || d > 0L) {
                    lastDragLog = now
                    dbg("drag src=$source ratio=${"%.3f".format(r)} dur=$d matched=${matched != null} targets=${targets.size}")
                }
                targets.forEach { it.drag(r, d) }
                return false
            }
            val gestureTargets = listOf(
                "keyguard" to root + "wallpaperservice.impl.keyguard.KeyguardLinkageVideoEngine",
                "desktop" to root + "wallpaperservice.impl.desktop.DesktopLinkageVideoEngine",
                "engine" to root + "wallpaperservice.impl.LinkageVideoEngine",
                "remote" to root + "server.MiuiWallPaperControllerService\$MiuiWallpaperRemoteService",
            )
            gestureTargets.forEach { (label, className) ->
                runCatching {
                    val cls = loader.loadClass(className)
                    cls.declaredMethods.firstOrNull {
                        it.name == "updateKeyguardWallpaperRatio" &&
                            it.parameterCount == 2 &&
                            it.parameterTypes[0] == Float::class.javaPrimitiveType &&
                            it.parameterTypes[1] == Long::class.javaPrimitiveType
                    }?.let { m ->
                        module.hookDeoptimized(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("hc-persona-drag-$label-${m.declaringClass.simpleName}")
                            .intercept { chain ->
                                val owner = chain.thisObject
                                val blocked = if (owner != null) {
                                    var b = false
                                    protect("drag-$label") {
                                        b = dispatchDrag(owner, label, chain.args.getOrNull(0), chain.args.getOrNull(1))
                                    }
                                    b
                                } else false
                                if (blocked) null else chain.proceed()
                            }
                        dbg("gesture hooked $label (${m.declaringClass.simpleName})")
                    }
                }
            }
        }
        protect("identity") { installIdentity(loader) }
        dbg(
            "installed ok surface=${preferredSurface.joinToString(",") { it.name }} " +
                "vis=${visMethod.name} transition=${transition.name}"
        )
    }

    private fun find(owner: Any?): Player? = synchronized(players) { players[owner] }

    private fun remove(owner: Any) {
        val removed = synchronized(players) { players.remove(owner) } ?: return
        removed.close()
        scheduleReport()
    }

    private fun scheduleReport() {
        report?.let { main.removeCallbacks(it); main.postDelayed(it, 120L) }
    }

    private fun installIdentity(loader: ClassLoader) {
        val app = loader.loadClass(root + "MiWallpaperApplication")
        val manager = loader.loadClass(root + "server.MiuiWallpaperManagerService")
        val singleton = manager.getDeclaredMethod("p")
        val type = manager.getDeclaredMethod("w", Int::class.javaPrimitiveType)
        val path = loader.loadClass(root + "utils.MiuiWallpaperPathUtils")
            .getDeclaredMethod("e", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        after(app.getDeclaredMethod("onCreate")) { instance, _, _ ->
            val context = instance as Context
            report = Runnable {
                protect("lock identity") {
                    val service = singleton.invoke(null) ?: return@protect
                    val scene = if (type.invoke(service, 2) == "linkage_video")
                        PersonaTrack.selection(path.invoke(null, 2, false) as? String, "linkage") else null
                    val status = Intent(POSTER_STATUS).setPackage("com.android.systemui")
                        .putExtra("ready", scene != null).putExtra("sceneId", scene?.id)
                        .putExtra("clockDepth", scene?.depth == true)
                    context.sendBroadcast(status, null, BroadcastOptions.makeBasic()
                        .setShareIdentityEnabled(true).toBundle())
                }
            }
            var lastSysUiDragLog = 0L
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (sentFromPackage != "com.android.systemui") return
                    when (intent.action) {
                        POSTER_QUERY -> scheduleReport()
                        POSTER_PROGRESS -> {
                            val r = intent.getFloatExtra("ratio", 0f)
                            val d = intent.getLongExtra("duration", 0L)
                            val unlock = intent.getBooleanExtra("unlock", false)
                            if (!r.isFinite()) return
                            // Never let a stale lockscreen drag broadcast pull Home or AOD back to Lock.
                            if (!unlock && lastHostState != -1 && lastHostState != 1) return
                            if (unlock) lastHostState = 2
                            val targets = synchronized(players) { players.values.filter { it.live != null } }
                            val now = SystemClock.uptimeMillis()
                            if (now - lastSysUiDragLog >= 80L || unlock || r <= 0f || r >= 1f || d > 0L) {
                                lastSysUiDragLog = now
                                dbg("drag src=sysui ratio=${"%.3f".format(r)} dur=$d unlock=$unlock host=$lastHostState targets=${targets.size}")
                            }
                            targets.forEach { it.drag(if (unlock) 1f else r, d) }
                        }
                    }
                }
            }, IntentFilter().apply {
                addAction(POSTER_QUERY)
                addAction(POSTER_PROGRESS)
            }, Context.RECEIVER_EXPORTED)
            scheduleReport()
        }
    }

    private inner class Player(
        owner: Any,
        private val id: String,
        private val idlePerSide: Int,
        private val loopSpec: PersonaTrack.LoopSpec?,
        val live: TendiesLiveRenderer?,
    ) : Runnable {
        private val lockFrame = PersonaTrack.lock(id)
        private val homeFrame = PersonaTrack.home(id)
        private val loop = id.startsWith("b")
        private val hasIdle = loop || PersonaTrack.isPersona(id)
        private val ref = WeakReference(owner)
        @Volatile var engine: WeakReference<Any>? = null
        @Volatile private var dozing = false
        @Volatile private var shown = false
        @Volatile private var frame = -1
        private var sample = -1
        @Volatile private var swiping = false
        @Volatile private var closed = false
        @Volatile private var gesture = 0
        private var settle: android.animation.ValueAnimator? = null

        @Synchronized fun visible(value: Boolean) {
            shown = value
            dbg("visible=$value id=$id frame=$frame dozing=$dozing swiping=$swiping live=${live != null}")
            live?.setVisible(value)
            if (!value) endDrag()
            schedule()
        }

        @Synchronized fun transition(aod: Boolean) {
            dozing = aod
            live?.setDozing(aod)
            endDrag()
            main.removeCallbacks(this)
        }

        fun needsAodFrame() = dozing && !closed && shown && frame != 0

        private fun endDrag() {
            gesture++
            swiping = false
            if (Looper.myLooper() == main.looper) settle?.cancel() else main.post { settle?.cancel() }
        }

        @Synchronized fun close() {
            closed = true
            visible(false)
            live?.close()
            main.removeCallbacks(this)
        }

        @Synchronized fun position(value: Int) {
            if (value !in 0..homeFrame) return
            if (value != frame) {
                dbg("position=$value (lock=$lockFrame home=$homeFrame) shown=$shown dozing=$dozing hasIdle=$hasIdle")
            }
            frame = value
            sample = -1
            if (live != null) {
                // Only use the very first frame as initial anchor before engine.M/drag drives the 120Hz spring.
                if (frame == -1) {
                    val initTarget = when {
                        value <= 0 -> 0f
                        value < lockFrame -> value.toFloat() / lockFrame.coerceAtLeast(1)
                        value == lockFrame -> 1f
                        value < homeFrame -> 1f + (value - lockFrame).toFloat() / (homeFrame - lockFrame).coerceAtLeast(1)
                        else -> 2f
                    }
                    live.snapInitialState(initTarget)
                }
            }
            schedule()
        }

        private fun schedule() {
            main.removeCallbacks(this)
            if (live != null) return
            if (hasIdle && shown && !closed && !dozing && !swiping && (frame == lockFrame || frame == homeFrame))
                main.postDelayed(this, 80L)
        }

        fun drag(ratio: Float, duration: Long) {
            if (!ratio.isFinite()) return
            if (live != null) {
                live.setDragRatio(ratio, duration)
                return
            }
            val generation = gesture
            main.post {
                protect("swipe") {
                    val target = ref.get() ?: return@protect
                    if (closed || !shown || dozing || generation != gesture ||
                        (!swiping && (frame !in lockFrame until homeFrame || ratio <= 0f)))
                        return@protect
                    settle?.cancel()
                    if (!swiping) cancel.invoke(target)
                    swiping = ratio > 0f
                    val to = PersonaTrack.seek(id, ratio)
                    if (duration <= 0L) {
                        seek.invoke(target, to)
                    } else {
                        settle = android.animation.ValueAnimator.ofInt(frame, to).also { animation ->
                            animation.duration = duration
                            animation.addUpdateListener {
                                if (closed || !shown || generation != gesture) it.cancel()
                                else runCatching { seek.invoke(target, it.animatedValue) }.onFailure { _ -> it.cancel() }
                            }
                            animation.start()
                        }
                    }
                }
            }
        }

        @Synchronized override fun run() {
            if (live != null) return
            val target = ref.get() ?: return
            if (!shown || closed || dozing || swiping) return
            val now = SystemClock.uptimeMillis()
            if (frame != lockFrame && frame != homeFrame) return
            val next = if (loopSpec != null) PersonaTrack.idle(id, frame, now, loopSpec) else PersonaTrack.idle(id, frame, now, idlePerSide)
            protect("idle frame") {
                if (sample == -1 || next % 16 == 0) {
                    dbg("idle tick frame=$frame next=$next loop=$loop idlePerSide=$idlePerSide")
                }
                if (sample != next) {
                    // Keep the host's currentFrame at the logical anchor between decoder requests.
                    if (next == frame) current.setInt(target, -1)
                    try {
                        seek.invoke(target, next)
                    } finally {
                        current.setInt(target, frame)
                    }
                    sample = next
                }
                main.removeCallbacks(this)
                val delay = if (loop && loopSpec != null) {
                    (1000L / loopSpec.fps.coerceAtLeast(1)).coerceIn(33L, 167L)
                } else if (loop) {
                    if (idlePerSide >= PersonaTrack.IDLE_FRAMES_LONG - 2) 83L else 63L
                } else if (frame == homeFrame) 67L else if (now % 500 >= 250) 500 - now % 500 else 25L
                main.postDelayed(this, delay)
            }
        }
    }

    private fun after(method: Method, action: (Any, Any?, Any?) -> Unit) {
        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-player-${method.declaringClass.simpleName}-${method.name}").intercept { chain ->
                val result = chain.proceed()
                protect(method.name) {
                    chain.thisObject?.let { action(it, chain.args.getOrNull(0), chain.args.getOrNull(1)) }
                }
                result
            }
    }

    private inline fun protect(step: String, block: () -> Unit) {
        runCatching(block).onFailure {
            dbg("error in $step", it)
            HookModuleLogger.log(module, ModuleLog.WARN, "HyperSystemUiHook", "P3R player $step", it)
        }
    }
}
