// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.io.File

/**
 * 跨进程诊断回收通道。
 *
 * Hook 运行在宿主进程（桌面 com.miui.home、负一屏 personalassistant、安全服务等），
 * 这些进程写公共 Download 目录后，用户很难在文件管理器里找到对应文件。
 * SidebarDiagFile 在落盘后，通过 ContentResolver.call 把同一批文本发到本 Provider，
 * 由模块 App 进程写入私有目录 files/remote-diag/<proc>.log，DesktopProbe 再汇总进报告。
 *
 * 仅接收文本、按进程分文件、文件名净化、单文件大小封顶；exported 但不提供读/删/查询，
 * 外部应用只能追加诊断文本，无法读取或控制路径。
 */
class RemoteDiagProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_APPEND || extras == null) return null
        val proc = extras.getString(KEY_PROC)?.takeIf { it.isNotBlank() } ?: return null
        val lines = extras.getString(KEY_LINES) ?: return null
        val ctx = context ?: return null

        val safeProc = proc.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
        val ok = runCatching {
            val dir = File(ctx.filesDir, DIR).apply { mkdirs() }
            val f = File(dir, "$safeProc.log")
            if (f.exists() && f.length() > MAX_BYTES) {
                val old = f.readText(Charsets.UTF_8)
                f.writeText(old.takeLast((MAX_BYTES / 2).toInt()), Charsets.UTF_8)
            }
            f.appendText(lines, Charsets.UTF_8)
            true
        }.getOrDefault(false)

        return Bundle().apply { putBoolean(KEY_OK, ok) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "btm.m.os4.systemuihook.remotediag"
        private const val DIR = "remote-diag"
        private const val METHOD_APPEND = "append"
        private const val KEY_PROC = "proc"
        private const val KEY_LINES = "lines"
        private const val KEY_OK = "ok"
        private const val MAX_BYTES = 384 * 1024L
    }
}
