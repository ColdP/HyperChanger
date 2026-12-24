// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.os.ParcelFileDescriptor
import io.github.libxposed.service.XposedService
import java.security.MessageDigest

/** Publish installed files before the catalog. The editor filters the IDs using live preferences,
 * so disabling a card hides it without invalidating the current lock screen. */
internal object InteractiveWallpaperRemote {
    @Synchronized
    fun publish(context: Context, service: XposedService, force: Boolean = false) {
        val entries = DynamicWallpaperLibrary(context).listCustomGroups().flatMap { it.entries }.filter { it.isInteractive }
        val existing = service.listRemoteFiles().toSet()
        val keep = mutableSetOf<String>()
        val catalog = StringBuilder()
        for (entry in entries) {
            val file = (entry.videoSource as DynamicWallpaperAssetSource.LocalFile).file
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val name = personaRemoteFile(hash)
            if (keep.add(name) && (force || name !in existing || service.openRemoteFile(name).use { it.statSize } != file.length())) {
                ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(name)).use { output ->
                    output.channel.truncate(0)
                    file.inputStream().use { check(it.copyTo(output) == file.length()) }
                    output.fd.sync()
                }
            }
            require('\n' !in entry.id && '\r' !in entry.id)
            val scene = PersonaBundle.open(file).use { it.id }
            catalog.append(hash).append(' ')
            if (scene != PersonaTrack.LEGACY) catalog.append(scene).append(' ')
            catalog.append(entry.id).append('\n')
        }
        if (catalog.isNotEmpty()) {
            ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(PERSONA_CATALOG)).use {
                it.channel.truncate(0)
                it.write(catalog.toString().toByteArray())
                it.fd.sync()
            }
        } else if (PERSONA_CATALOG in existing) {
            check(service.deleteRemoteFile(PERSONA_CATALOG))
        }
        existing.filter { it.matches(Regex("hc_p3r_[a-f0-9]{64}[.]mp4")) && it !in keep }
            .forEach { check(service.deleteRemoteFile(it)) }
    }
}
