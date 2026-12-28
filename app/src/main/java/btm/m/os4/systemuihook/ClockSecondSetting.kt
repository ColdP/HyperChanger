// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import btm.m.os4.systemuihook.InterfaceArrowPreference as ArrowPreference
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference

/**
 * 三级页「图标与材质 → 桌面图标」分组内的桌面时钟秒针行：开关 + 只读诊断。
 *
 * 自包含状态、root 协程与结果对话框，可直接放进任意桌面设置 [Group] 的 ColumnScope。
 * 挂载 / 开机重放 / 诊断见 [ClockSecondRoot]，开关持久化见 [ClockSecondPrefs]。
 * 第三方 dynamicicons 资源未随公开仓库分发：缺少资源时启用会得到可复制的明确提示，
 * 关闭与诊断不依赖该资源。
 */
@Composable
internal fun ClockSecondPreferenceRows() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var enabled by remember { mutableStateOf(ClockSecondPrefs.isEnabled(context)) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var resultTitle by remember { mutableStateOf("") }

    fun apply(enable: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val output = withContext(Dispatchers.IO) {
                ClockSecondRoot.apply(context.applicationContext, enable)
            }
            busy = false
            val ok = output != null &&
                (output.contains("RESULT_ENABLED") || output.contains("RESULT_DISABLED"))
            if (ok) {
                ClockSecondPrefs.setEnabled(context.applicationContext, enable)
                enabled = enable
            } else {
                // 部署失败时把开关回滚到已持久化的实际状态，避免 UI 与系统不一致。
                enabled = ClockSecondPrefs.isEnabled(context.applicationContext)
            }
            resultTitle = if (enable) {
                tr("home_clock_second_result_on", "秒针应用结果")
            } else {
                tr("home_clock_second_result_off", "秒针关闭结果")
            }
            result = output ?: tr("home_clock_second_root_unavailable", "root 不可用或执行超时")
        }
    }

    fun diagnose() {
        if (busy) return
        busy = true
        scope.launch {
            val output = withContext(Dispatchers.IO) {
                ClockSecondRoot.diagnose(context.applicationContext)
            }
            busy = false
            resultTitle = tr("home_clock_second_diag_title", "秒针诊断")
            result = output ?: tr("home_clock_second_root_unavailable", "root 不可用或执行超时")
        }
    }

    SwitchPreference(
        title = tr("home_clock_second_title", "桌面时钟图标秒针"),
        summary = if (busy) {
            tr("home_clock_second_working", "正在通过 root 部署，桌面可能短暂重启…")
        } else {
            tr(
                "home_clock_second_summary",
                "用带秒针的动态图标资源覆盖系统桌面时钟；需 root，开启后会重启桌面使图标重读，关闭即恢复原厂资源。",
            )
        },
        checked = enabled,
        enabled = !busy,
        onCheckedChange = { apply(it) },
    )
    ArrowPreference(
        title = tr("home_clock_second_diag", "秒针诊断"),
        summary = tr(
            "home_clock_second_diag_summary",
            "只读探测资源路径、桌面打开句柄与挂载状态，结果可复制回传",
        ),
        enabled = !busy,
        onClick = { diagnose() },
    )

    result?.let { text ->
        WindowDialog(
            show = true,
            title = resultTitle,
            summary = null,
            onDismissRequest = { result = null },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = text,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassDialogButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("hyperchanger-clock", text),
                            )
                            Toast.makeText(
                                context,
                                tr("home_clock_second_copied", "已复制"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(tr("home_clock_second_copy", "复制")) }
                    GlassDialogButton(
                        onClick = { result = null },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text(tr("home_clock_second_close", "关闭")) }
                }
            }
        }
    }
}
