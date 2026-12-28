// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

/**
 * What this phone sent through the relay: a copy of each report or request in the app's files. The
 * relay knows them by an id only this phone holds, which gets the verdict and deletes them.
 */
object SentReports {
    /** [state] is the maintainer's verdict: "ok", "no", "again", or empty before one; [replies] what they wrote back. */
    data class Item(val id: String, val n: Int, val request: Boolean, val time: Long, val reason: String,
                    val name: String, val contact: String, val media: List<String>, val state: String = "",
                    val replies: List<String> = emptyList()) {
        val pending get() = state != "ok" && state != "no"
    }

    private fun dir(context: Context) = File(context.filesDir, "sent")

    fun log(context: Context, item: Item) = File(dir(context), "${item.id}.log")

    /** Where the copy of attachment [index] is kept, under the item's own folder. */
    fun media(context: Context, item: Item, index: Int) = File(dir(context), "${item.id}/$index")

    /** [sources] are the attachments, in the order of [Item.media], still readable. */
    fun save(context: Context, item: Item, log: ByteArray?, sources: List<Uri>) {
        File(dir(context), item.id).mkdirs()
        sources.forEachIndexed { i, uri ->
            runCatching {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    media(context, item, i).outputStream().use(input::copyTo)
                }
            }
        }
        log?.let { log(context, item).writeBytes(it) }
        write(context, item)
    }

    private fun write(context: Context, item: Item) = File(dir(context), "${item.id}.json").writeText(JSONObject()
        .put("n", item.n).put("request", item.request).put("time", item.time).put("reason", item.reason)
        .put("name", item.name).put("contact", item.contact).put("media", JSONArray(item.media))
        .put("state", item.state).put("replies", JSONArray(item.replies)).toString())

    /** Newest first. */
    fun list(context: Context): List<Item> = dir(context).listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull {
        runCatching {
            val o = JSONObject(it.readText())
            val media = o.getJSONArray("media")
            Item(it.nameWithoutExtension, o.getInt("n"), o.getBoolean("request"), o.getLong("time"),
                o.getString("reason"), o.getString("name"), o.getString("contact"),
                List(media.length(), media::getString), o.getString("state"), strings(o.optJSONArray("replies")))
        }.getOrNull()
    }.sortedByDescending { it.time }

    private fun strings(array: JSONArray?) = List(array?.length() ?: 0) { array!!.getString(it) }

    private suspend fun <T> call(path: String, method: String, body: String?, read: (HttpURLConnection) -> T): T = suspendCancellableCoroutine { cont ->
        val conn = URL(LogExport.RELAY + path).openConnection() as HttpURLConnection
        cont.invokeOnCancellation { Dispatchers.IO.asExecutor().execute { conn.disconnect() } }
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            check(conn.responseCode == 200)
            cont.resumeWith(Result.success(read(conn)))
        } catch (e: Exception) {
            cont.resumeWith(Result.failure(e))
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Asks the relay about [items]. With [wait] it holds the request until a verdict or a reply is
     * new, or the relay closes the wait; without, it answers at once.
     */
    suspend fun sync(context: Context, items: List<Item>, wait: Boolean = true): List<Item> = withContext(Dispatchers.IO) {
        val known = JSONObject()
        val seen = JSONObject()
        items.forEach {
            known.put(it.id, it.state)
            seen.put(it.id, it.replies.size)
        }
        val body = JSONObject().put("ids", JSONArray(items.map { it.id })).put("seen", seen)
        if (wait) body.put("known", known)
        val states = call("/mine", "POST", body.toString()) {
            JSONObject(it.inputStream.bufferedReader().readText())
        }
        val replies = states.optJSONObject("replies")
        synchronized(this@SentReports) {
            // A deletion or a new submission may have completed during the wait.
            list(context).map { item ->
                val state = states.optString(item.id, "")
                val said = strings(replies?.optJSONArray(item.id))
                val new = item.copy(
                    state = if (item.pending && state in listOf("ok", "no", "again")) state else item.state,
                    replies = if (said.isEmpty()) item.replies else said,
                )
                if (new != item) write(context, new)
                new
            }
        }
    }
    /** False, keeping the copy, when the relay could not delete its side. */
    suspend fun delete(context: Context, item: Item): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            call("/mine/${item.id}", "DELETE", null) {}
            log(context, item).delete()
            File(dir(context), item.id).deleteRecursively()
            synchronized(this@SentReports) { File(dir(context), "${item.id}.json").delete() }
        }.isSuccess
    }
}
