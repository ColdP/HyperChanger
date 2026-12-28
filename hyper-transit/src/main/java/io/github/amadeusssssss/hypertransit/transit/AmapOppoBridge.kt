package io.github.amadeusssssss.hypertransit.transit
import io.github.amadeusssssss.hypertransit.Xp
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.os.Bundle
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * What keeps 高德's live channel (bizType 113) talking on HyperOS.
 *
 * 高德's script only sends on a channel that has a connected device: on this phone nothing is
 * connected to 113, and a navigation then sends no plan (`type 24`) and no live data (`type 25`)
 * at all - measured on 2026-10-06 with this bridge taken out: `bizBegin(113)` and `bizBegin(103)`,
 * 103's cards, and not one 113 message. With it in, every 113 message the 10-05 ride and the
 * walking tests carried came through. So the OPPO intelligent card (bizType 10200,
 * thid_sdk_template_oppo_intelligent; `LiveCardOppoIntelligentTemplate` since 17.03, obfuscated
 * as `il3` in 17.00.0.2005) is made into that device:
 *
 *  - its `BizDeviceConfig` is appended to bizType 113's device list in `BizDeviceConfigManager`
 *    (obfuscated as `xn0` in 17.00), returning a fresh list so the factory's cached list is never
 *    mutated. On 17.03+, `AMapDeviceManager` connects and disconnects the injected device on
 *    bizType 113's own `bizBegin`/`bizEnd` lifecycle directly, so no separate `bizBegin(10200)`
 *    call is needed. Legacy builds where `NativesModuleWearable.bizBegin` still accepts an
 *    `IWearableService` keep the sibling `bizBegin(10200)` path as a fallback;
 *  - the card's provider and intent are armed before `isSupport` checks them (`arm`), via its
 *    public `onReceiveBizBeginData` method with a legacy field fallback;
 *  - the provider it then reaches for, IntelligentIntent (SceneService's on ColorOS), is stood in
 *    for: an acquire that would return null gets a client for Settings' provider instead, and the
 *    calls on that client are answered here, the way SceneService answers them, never reaching
 *    Settings. A phone with a real IntelligentIntent provider keeps its own.
 *
 * What the card then forwards (`shareIntent`) is 高德's raw 103/113 payloads re-wrapped, not an
 * intent entity; it is answered and dropped - AmapTransitShare reads the same payloads off the
 * channels directly.
 */
internal object AmapOppoBridge {

    private const val TAG = "MCAmap: bridge: "
    private const val AUTHORITY = "IntelligentIntent"
    /** Every app may reach it, and nothing below ever does. */
    private const val STAND_IN = "settings"
    private const val INTENT_NAME = "Navigation.NotifyPublicTransportStatus"
    private const val CODE_OK = 0
    private const val CODE_UNSUPPORTED = 1003
    private const val WEARABLE = "com.amap.bundle.wearable.ajx.NativesModuleWearable"
    private const val WEARABLE_SERVICE = "com.amap.bundle.wearable.WearableService"
    private val OPPO_CARDS = arrayOf(
        "com.amap.bundle.wearable.connect.template.oppo.intelligent.LiveCardOppoIntelligentTemplate",
        "il3",
    )
    private val BIZ_TABLES = arrayOf(
        "com.amap.bundle.wearable.connect.config.BizDeviceConfigManager",
        "xn0",
    )
    private const val BIZ_DEVICE_CONFIG = "com.amap.bundle.wearable.connect.config.BizDeviceConfig"
    private const val LIVE_BIZ = 113
    private const val OPPO_BIZ = 10200
    private const val OPPO_DEVICE = "thid_sdk_template_oppo_intelligent"
    private const val PROVIDER = "IntelligentIntent"
    private const val INTENT = "Navigation.NotifyPublicTransportStatus"
    private const val OPPO_BEGIN_DATA =
        "{\"authority\":\"$PROVIDER\",\"intentName\":\"$INTENT\"}"

    /** The clients handed out for the authority; weak, so a released one is forgotten. */
    private val ours: MutableSet<ContentProviderClient> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    private val bridging = AtomicBoolean(false)
    private val bridged = LinkedHashMap<String, String>()
    @Volatile private var oppoCard: Class<*>? = null
    @Volatile private var configLookup: Method? = null
    @Volatile private var oppoConfig: Any? = null
    private val acquires = AtomicInteger()
    private val shares = AtomicInteger()

    /** The clients still out, for the next generation (HotReload.saveFeatures). */
    fun save(): Array<Any?> = synchronized(ours) { ours.toTypedArray<Any?>() }

    /** The previous generation's clients, taken as ours before the hooks go in. */
    fun adopt(saved: Array<Any?>?) {
        val clients = saved?.filterIsInstance<ContentProviderClient>() ?: return
        ours.addAll(clients)
        if (clients.isNotEmpty()) Xp.log(TAG + "adopted ${clients.size} stand-in client(s)")
    }

    fun handle(cl: ClassLoader) {
        try {
            for (name in arrayOf("acquireUnstableContentProviderClient", "acquireContentProviderClient")) {
                Xp.hookAll("amap.bridge.acquire." + Xp.slug(name), ContentResolver::class.java, name) { chain ->
                    val out = chain.proceed()
                    val asked = chain.args.getOrNull(0)
                    if (out != null || asked !is String || asked != AUTHORITY) return@hookAll out
                    acquires.incrementAndGet()
                    // Re-enters this hook with the stand-in's authority, which passes straight on.
                    val client = (chain.thisObject as ContentResolver)
                        .acquireUnstableContentProviderClient(STAND_IN)
                    if (client == null) {
                        Xp.log(TAG + "no stand-in client for $AUTHORITY")
                        return@hookAll null
                    }
                    ours.add(client)
                    Xp.log(TAG + "$AUTHORITY asked for (#${acquires.get()}), answered here")
                    client
                }
            }
            Xp.hookAll("amap.bridge.provider_call", ContentProviderClient::class.java, "call") { chain ->
                if (chain.thisObject !in ours) return@hookAll chain.proceed()
                val a = chain.args
                // call(method, arg, extras), or call(authority, method, arg, extras).
                val off = if (a.size >= 4) 1 else 0
                answer(a.getOrNull(off) as String?, a.getOrNull(off + 1) as String?,
                    a.getOrNull(off + 2) as Bundle?)
            }
            Xp.log(TAG + "standing in for $AUTHORITY")
        } catch (t: Throwable) {
            Xp.w(TAG + "hooks failed: " + t)
        }
        bridgeOppo(cl)
        try {
            val service = Xp.findClass(WEARABLE_SERVICE, cl)
            // Legacy 17.00 path: the card's sibling 10200 channel closes when the script's does.
            Xp.hookAll("amap.bridge.biz_end", service, "bizEnd") { chain ->
                if (bridging.get()) return@hookAll chain.proceed()
                val biz = chain.args.firstOrNull { it is Int } as Int?
                val ours = synchronized(bridged) {
                    biz != null && biz != OPPO_BIZ && bridged.containsKey("bizBegin($biz)")
                }
                val svc = chain.thisObject
                val out = chain.proceed()
                if (ours && svc != null) close(svc, biz!!)
                out
            }
        } catch (t: Throwable) {
            Xp.log(TAG + "wearable service not bridged: $t")
        }
    }

    private fun answer(method: String?, arg: String?, extras: Bundle?): Bundle {
        val result = try {
            when (method) {
                "queryFeature" -> query(arg, extras)
                "shareIntent" -> share(extras?.getString("intentData"))
                "deleteIntent", "deleteEntity" -> result(CODE_OK, null)
                "getSid" -> result(CODE_OK, null)
                else -> {
                    Xp.log(TAG + "unknown call $method")
                    result(CODE_UNSUPPORTED, null)
                }
            }
        } catch (t: Throwable) {
            Xp.w(TAG + "$method failed: $t")
            result(CODE_UNSUPPORTED, null)
        }
        return Bundle().apply { putString("result", result.toString()) }
    }

    /** SceneService's QueryFeatureUtil.f, for the one intent this stands in for. */
    private fun query(feature: String?, extras: Bundle?): JSONObject {
        val data = JSONObject()
        when (feature) {
            "querySupportIntent" -> data.put(feature, extras?.getString("intentName") == INTENT_NAME)
            "querySupportIntentByPackage" -> data.put(INTENT_NAME, true)
            "enableIntelligentIntent" -> data.put(feature, true)
            else -> {
                Xp.log(TAG + "unknown feature $feature")
                return result(CODE_UNSUPPORTED, null)
            }
        }
        Xp.log(TAG + "queryFeature $feature ${extras?.getString("intentName").orEmpty()} -> $data")
        return result(CODE_OK, data.toString())
    }

    /** The card's forwarded payload: counted, answered, dropped (see the class's note). */
    private fun share(intentData: String?): JSONObject {
        if (intentData.isNullOrEmpty()) return result(CODE_UNSUPPORTED, null)
        shares.incrementAndGet()
        return result(CODE_OK, null)
    }

    private fun result(code: Int, data: String?): JSONObject = JSONObject()
        .put("code", code)
        .put("message", if (code == CODE_OK) "success" else "unsupported")
        .apply { if (data != null) put("data", data) }

    /**
     * Bridges the OPPO intelligent card (bizType 10200, thid_sdk_template_oppo_intelligent) into
     * 高德's live transit channel (bizType 113).
     *
     * Since 17.03, 高德 keeps `com.amap.bundle.wearable.connect.*` unobfuscated and dispatches
     * `NativesModuleWearable.bizBegin` straight to `AMapDeviceManager` (no `IWearableService`
     * parameter). Injecting 10200's `BizDeviceConfig` into `BizDeviceConfigManager`'s lookup for
     * bizType 113 lets `AMapDeviceManager` instantiate, probe (`isSupport`), connect, and later
     * disconnect the card on 113's own lifecycle. Legacy builds (17.00, `il3`/`xn0`) whose module
     * `bizBegin` still carries an `IWearableService` keep the sibling `bizBegin(10200)` path.
     */
    private fun bridgeOppo(cl: ClassLoader) {
        try {
            val card = findFirstClass(OPPO_CARDS, cl)
                ?: throw IllegalArgumentException("no OPPO card class (${OPPO_CARDS.joinToString()})")
            oppoCard = card
            hookOppoCard()
            Xp.log(TAG + "OPPO card hooked: ${card.name}")
        } catch (t: Throwable) {
            Xp.w(TAG + "OPPO card hooks failed: $t")
        }
        try {
            val table = findFirstClass(BIZ_TABLES, cl)
                ?: throw IllegalArgumentException("no biz table class (${BIZ_TABLES.joinToString()})")
            val lookup = findConfigLookup(table)
                ?: throw IllegalArgumentException("no config lookup on ${table.name}")
            configLookup = lookup
            lookup.isAccessible = true
            Xp.hook("amap.bridge.biz_table", lookup) { chain ->
                val out = chain.proceed()
                val biz = chain.args.firstOrNull { it is Int } as Int?
                if (biz != null && biz != OPPO_BIZ && out is List<*>) {
                    inject(biz, out, cl)
                } else {
                    out
                }
            }
            Xp.log(TAG + "device table hooked: ${table.name}.${lookup.name}")
        } catch (t: Throwable) {
            Xp.w(TAG + "device table not hooked: $t")
        }
        // Legacy 17.00 path: only hook module begin when its signature actually carries an
        // IWearableService parameter. In 17.03+ bizBegin takes (int, JsFunctionCallback, ...),
        // where direct bizType 113 injection above handles the entire lifecycle.
        try {
            val module = Xp.findClass(WEARABLE, cl)
            val begins = module.declaredMethods.filter {
                (it.name == "bizBegin" || it.name == "bizBeginWithData") &&
                    it.parameterTypes.firstOrNull() == Integer.TYPE
            }
            var legacyArmed = 0
            for (begin in begins) {
                val iface = ifaceOf(begin) ?: continue
                begin.isAccessible = true
                val data = begin.parameterTypes.getOrNull(1) == String::class.java
                Xp.hook("amap.bridge." + Xp.slug(begin.name), begin) { chain ->
                    val a = chain.args
                    val biz = a.firstOrNull { it is Int } as Int?
                    val svc = a.firstOrNull { iface.isInstance(it) }
                    if (biz != null && biz != OPPO_BIZ && svc != null) {
                        open(svc, begin, biz, a.getOrNull(1) as? String, data)
                    }
                    chain.proceed()
                }
                legacyArmed++
            }
            if (legacyArmed > 0) {
                Xp.log(TAG + "legacy OPPO channel bridge armed on $legacyArmed module begin(s)")
            } else {
                Xp.log(TAG + "direct OPPO channel injection mode (bizType $LIVE_BIZ)")
            }
        } catch (t: Throwable) {
            Xp.w(TAG + "OPPO channel bridge failed: $t")
        }
    }

    private fun findFirstClass(names: Array<String>, cl: ClassLoader): Class<*>? {
        for (name in names) {
            try {
                return Xp.findClass(name, cl)
            } catch (_: Throwable) {
            }
        }
        return null
    }

    /** Static `(int, String) -> List` lookup on `BizDeviceConfigManager` / legacy `xn0`. */
    private fun findConfigLookup(table: Class<*>): Method? =
        table.declaredMethods.firstOrNull { m ->
            Modifier.isStatic(m.modifiers) &&
                m.parameterTypes.size == 2 &&
                m.parameterTypes[0] == Integer.TYPE &&
                m.parameterTypes[1] == String::class.java &&
                List::class.java.isAssignableFrom(m.returnType)
        } ?: table.declaredMethods.firstOrNull { m ->
            m.name == "a" && m.parameterTypes.size == 2 && m.parameterTypes[0] == Integer.TYPE
        }

    /** The wearable service interface parameter on legacy module begins, or null on 17.03+. */
    private fun ifaceOf(begin: Method): Class<*>? =
        begin.parameterTypes.firstOrNull { it.name.contains("earable") && it.isInterface }

    /**
     * The card's instance, whichever begin built it: its provider and intent are set before its
     * own isSupport looks at them, so it counts as supported here even though the script never
     * handed it the data an OPPO's script would.
     */
    private fun hookOppoCard() {
        val card = oppoCard ?: return
        try {
            Xp.hookAll("amap.bridge.card_support", card, "isSupport") { chain ->
                arm(chain.thisObject)
                chain.proceed()
            }
        } catch (t: Throwable) {
            Xp.log(TAG + "card isSupport not hooked: $t")
        }
        try {
            Xp.hookAll("amap.bridge.card_connect", card, "connect") { chain ->
                setBridged("card", "connected")
                Xp.log(TAG + "$OPPO_DEVICE connected, provider=$PROVIDER intent=$INTENT")
                chain.proceed()
            }
        } catch (t: Throwable) {
            Xp.log(TAG + "card connect not hooked: $t")
        }
        try {
            Xp.hookAll("amap.bridge.card_disconnect", card, "disconnect") { chain ->
                setBridged("card", "disconnected")
                chain.proceed()
            }
        } catch (t: Throwable) {
            Xp.log(TAG + "card disconnect not hooked: $t")
        }
    }

    /**
     * Arms the OPPO card's authority and intentName before `isSupport` checks them.
     * Prefer the public `onReceiveBizBeginData(String)` so field renames across 高德 builds do
     * not break us; fall back to legacy `il3` field names `h`/`g` only if that method is absent.
     */
    private fun arm(device: Any?) {
        if (device == null) return
        try {
            val m = device.javaClass.getMethod("onReceiveBizBeginData", String::class.java)
            m.invoke(device, OPPO_BEGIN_DATA)
            return
        } catch (_: Throwable) {
        }
        try {
            Xp.setObjectField(device, "h", PROVIDER)
            Xp.setObjectField(device, "g", INTENT)
        } catch (t: Throwable) {
            Xp.log(TAG + "card not armed: $t")
        }
    }

    /**
     * Returns [list] with 10200's `BizDeviceConfig` appended when [biz] should carry the OPPO
     * card (always for bizType 113, or for channels opened by the legacy bridge). Always returns a
     * fresh `ArrayList` when appending so the factory's cached list is never mutated in place.
     */
    private fun inject(biz: Int, list: List<*>, cl: ClassLoader): List<*> {
        val legacyKey = "bizBegin($biz)"
        val active = biz == LIVE_BIZ || synchronized(bridged) { bridged.containsKey(legacyKey) }
        if (!active) return list
        val statusKey = if (biz == LIVE_BIZ) "biz($biz)" else legacyKey
        try {
            val cfg = oppoConfig ?: config(cl).also { oppoConfig = it }
            if (cfg == null) {
                setBridged(statusKey, "no 10200 config")
                return list
            }
            if (hasOppoConfig(list, cfg)) return list
            val copy = ArrayList<Any?>(list.size + 1)
            copy.addAll(list)
            copy.add(cfg)
            val prev = synchronized(bridged) { bridged[statusKey] }
            val next = "in channel, ${copy.size} devices"
            setBridged(statusKey, next)
            if (prev != next) {
                Xp.log(TAG + "$OPPO_DEVICE rides in bizType $biz (${copy.size} devices)")
            }
            return copy
        } catch (t: Throwable) {
            setBridged(statusKey, "inject failed $t")
            return list
        }
    }

    private fun hasOppoConfig(list: List<*>, cfg: Any): Boolean = list.any { item ->
        item === cfg || item == cfg || item?.toString()?.contains(OPPO_DEVICE) == true
    }

    /** One `BizDeviceConfig` for the OPPO card, from 高德's own table or constructor fallback. */
    private fun config(cl: ClassLoader): Any? {
        val lookup = configLookup
        if (lookup != null) {
            try {
                val out = lookup.invoke(null, OPPO_BIZ, null) as? List<*>
                if (!out.isNullOrEmpty()) return out[0]
            } catch (t: Throwable) {
                Xp.log(TAG + "10200 config not read from table: $t")
            }
        }
        return try {
            Xp.findClass(BIZ_DEVICE_CONFIG, cl)
                .getConstructor(String::class.java)
                .newInstance(OPPO_DEVICE)
        } catch (t: Throwable) {
            Xp.log(TAG + "10200 config not built: $t")
            null
        }
    }

    /** Opens 10200 beside the channel the script just began, once per bizType. */
    private fun open(svc: Any, begin: java.lang.reflect.Method, biz: Int, data: String?,
                     withData: Boolean) {
        val key = "bizBegin($biz)"
        Xp.log(TAG + "opening $OPPO_DEVICE for bizType $biz (withData=" + withData + ")")
        synchronized(bridged) {
            if (bridged.containsKey(key)) return
            bridged[key] = "opening"
            while (bridged.size > 8) bridged.remove(bridged.keys.first())
        }
        try {
            if (!bridging.compareAndSet(false, true)) return
            try {
                val method = on(svc, "bizBeginWithData")
                val plain = on(svc, "bizBegin")
                val cbType = (method ?: plain)?.parameterTypes?.get(1) ?: return
                // The service drops a begin whose callback is null, so a stand-in of the script's
                // own kind is made; only the card's connection state ever goes to it.
                // The service keeps it for the ride, past a retirement; a retired generation's
                // copy answers nothing. Its identity is answered either way - null there was an
                // NPE for whoever put it in a map.
                val cb = java.lang.reflect.Proxy.newProxyInstance(
                    cbType.classLoader, arrayOf(cbType)
                ) { self, m, args ->
                    when (m.name) {
                        "hashCode" -> System.identityHashCode(self)
                        "equals" -> self === args?.firstOrNull()
                        "toString" -> "MusicCover OPPO card callback"
                        "callback" -> {
                            setBridged(key, "callback " + args?.firstOrNull())
                            null
                        }
                        else -> null
                    }
                }
                if (method != null) {
                    // The card's provider and intent come from the begin data (il3.onReceiveBizBeginData),
                    // so 高德's own for an OPPO is used; the script's is not that shape.
                    method.invoke(svc, OPPO_BIZ, OPPO_BEGIN_DATA, cb, null)
                } else if (plain != null) {
                    plain.invoke(svc, OPPO_BIZ, cb, null)
                    beginOppoWithData(svc, cb)
                } else {
                    setBridged(key, "no begin on the service")
                    return
                }
            } finally {
                bridging.set(false)
            }
            if (bridged[key] == "opening") setBridged(key, "asked")
            Xp.log(TAG + "bridged $OPPO_DEVICE for bizType $biz -> bizBegin($OPPO_BIZ)")
        } catch (t: Throwable) {
            setBridged(key, "failed " + t)
            Xp.w(TAG + "bridge for $biz failed: $t")
        }
    }

    /** One of the service's own methods, by name, whatever its object is. */
    private fun on(svc: Any, name: String): java.lang.reflect.Method? =
        svc.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.firstOrNull() == Integer.TYPE
        }

    /** il3.onReceiveBizBeginData with the card's two fields, for a data-less begin. */
    private fun beginOppoWithData(svc: Any, cb: Any) {
        val method = on(svc, "bizBeginWithData") ?: return
        method.invoke(svc, OPPO_BIZ, OPPO_BEGIN_DATA, cb, null)
    }

    /** The card's channel goes when the script's does, so it never outlives the ride. */
    private fun close(svc: Any, biz: Int) {
        try {
            val method = on(svc, "bizEnd") ?: return
            if (!bridging.compareAndSet(false, true)) return
            try {
                method.invoke(svc, OPPO_BIZ)
            } finally {
                bridging.set(false)
            }
            synchronized(bridged) { bridged.remove("bizBegin($biz)") }
            Xp.log(TAG + "closed $OPPO_DEVICE with bizType $biz")
        } catch (t: Throwable) {
            Xp.w(TAG + "close for $biz failed: $t")
        }
    }

    private fun setBridged(key: String, what: String) {
        synchronized(bridged) { bridged[key] = what }
    }

    fun describe(): String = "bridge: acquires=" + acquires.get() + " shares=" + shares.get() + " " +
        synchronized(bridged) { if (bridged.isEmpty()) "nothing yet" else bridged.entries.joinToString(" ") { it.key + "=" + it.value } }
}
