// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 桌面时钟图标秒针的 root 部署通道（免刷 KSU 模块包）。
 *
 * 把 APK assets 内的 dynamicicons 资源与 clock_root.sh 释放到应用私有目录，再由 root
 * 脚本进入 PID1 主挂载命名空间（late-load KSU 的 su 可能落在隔离 mount namespace，
 * 直接 mount 桌面不可见），枚举所有候选 dynamicicons 路径并做单文件 bind mount，
 * 随后强停桌面 / 主题进程使其重读；关闭即 umount 恢复。
 *
 * 脚本同时负责安装 / 移除 /data/adb/post-fs-data.d 与 service.d 的开机幂等重放。
 * 所有输出（含失败原因与诊断）原样返回给设置页展示 / 复制，便于真机定位。
 */
internal object ClockSecondRoot {
    private const val ASSET_RES = "clock/dynamicicons"
    private const val ASSET_SCRIPT = "clock/clock_root.sh"
    private const val SHA256 =
        "fbe7c7501cf95d9d495df86e8ace0abedac8288009ff8e9ec9522c7f3b27453d"

    /** 启用 / 关闭并返回完整脚本输出；su 不可用、资源缺失或超时返回以 FAIL: 开头的文本。 */
    fun apply(context: Context, enable: Boolean): String? =
        run(context, if (enable) "enable" else "disable", 75_000L)

    /** 只读诊断：不挂载、不重启桌面，返回候选路径 / 主题 / 句柄 / avc 信息。 */
    fun diagnose(context: Context): String? = run(context, "diag", 40_000L)

    private fun run(context: Context, action: String, timeoutMs: Long): String? {
        val dir = File(context.filesDir, "clock")
        val scriptFile = File(dir, "clock_root.sh")
        if (!copyAsset(context, ASSET_SCRIPT, scriptFile)) return "FAIL:script"
        scriptFile.setReadable(true, false)

        // 仅 enable 强制要求内置资源并校验哈希；disable / diag 不依赖资源，
        // 这样即使资源副本被清理、或用户改用不含资源的包，关闭仍能 umount 恢复。
        val localRes = File(dir, "dynamicicons")
        var resPath = ""
        var shaArg = ""
        if (action == "enable") {
            if (!copyAsset(context, ASSET_RES, localRes)) {
                return "FAIL:asset\n内置秒针资源缺失：当前构建未包含第三方 dynamicicons（公开版本出于版权未内置）。\n" +
                    "请使用已注入资源的本地验证包，或在获得授权后将资源放入 assets/$ASSET_RES。"
            }
            val actualSha = sha256(localRes)
            if (!actualSha.equals(SHA256, ignoreCase = true)) {
                return "FAIL:sha\n资源校验失败，已中止挂载。\n期望 $SHA256\n实际 $actualSha"
            }
            resPath = localRes.absolutePath
            shaArg = SHA256
        } else if (localRes.exists() && localRes.length() > 0) {
            resPath = localRes.absolutePath
        }

        // 路径位于应用私有目录，不含空格 / 单引号；action 为固定枚举，无命令注入面。
        val scriptPath = scriptFile.absolutePath
        val inner =
            "if command -v nsenter >/dev/null 2>&1; then " +
                "nsenter -t 1 -m -- /system/bin/sh '$scriptPath' $action '$resPath' '$shaArg'; " +
                "else /system/bin/sh '$scriptPath' $action '$resPath' '$shaArg'; fi"
        return execSu(inner, timeoutMs)
    }

    private fun copyAsset(context: Context, asset: String, dest: File): Boolean = try {
        dest.parentFile?.mkdirs()
        context.assets.open(asset).use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, 8192) }
        }
        dest.length() > 0
    } catch (_: Throwable) {
        false
    }

    private fun sha256(file: File): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                md.update(buffer, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    } catch (_: Throwable) {
        ""
    }

    private fun execSu(command: String, timeoutMs: Long): String? {
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            val reader = Thread {
                try {
                    BufferedReader(process.inputStream.reader()).use { buffered ->
                        while (true) {
                            val line = buffered.readLine() ?: break
                            output.append(line).append('\n')
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            reader.start()

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return "FAIL:timeout\n执行超过 ${timeoutMs / 1000}s，已终止。"
            }
            reader.join(3_000L)
            "exit=${process.exitValue()}\n$output"
        } catch (t: Throwable) {
            "FAIL:su:${t.javaClass.simpleName}:${t.message}"
        } finally {
            runCatching { process?.destroy() }
        }
    }
}
