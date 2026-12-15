// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

/** Names from one SecurityCenter build must stay together. z7.c changes roles between builds. */
internal enum class SidebarTargets(
    val adapter: String,
    val video: String,
    val conversation: String,
    val material: String,
    val bloom: String,
    val displayUtils: String,
    val item: String,
    val app: String,
    val shortcut: String,
) {
    V13_6_3("x7.e", "gb.p", "s8.i", "vq", "c", "q4", "a8.i", "a8.c", "c8.c"),
    V13_8_1("w7.e", "fb.p", "r8.i", "qq", "a", "t4", "z7.i", "z7.c", "b8.c");

    companion object {
        fun resolve(loader: ClassLoader): SidebarTargets {
            // Use the actual adapter owned by DockLayout. Unrelated classes can reuse either name.
            val dock = loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
                .getDeclaredMethod("getDockLayout").returnType
            val adapterName = dock.getDeclaredField("d").type.name
            return entries.single { it.adapter == adapterName }
        }
    }
}
