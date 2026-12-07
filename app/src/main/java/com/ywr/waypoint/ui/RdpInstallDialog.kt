package com.ywr.waypoint.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.ywr.waypoint.core.rdp.RdpLibrary
import com.ywr.waypoint.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * RDP 组件（libwaypoint-rdp.so）的状态与覆盖安装（D14）。
 *
 * release 包已经自带 arm64 的 so，正常不需要来这里；这里只是「不重装 APK 就换 so」的覆盖路径：
 * 把 `rdp-pack-<abi>.zip` 拷到手机上，用系统文件选择器导入。整包 SHA-256 必须是已知的构建（[RdpLibrary.KNOWN_PACKS]）。
 * 导入的包优先于 APK 自带的；同一进程里 so 加载后卸不掉，所以已经加载过时要重启应用才换成新的。
 */
@Composable
fun RdpInstallDialog(library: RdpLibrary, onInstalled: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var installed by remember { mutableStateOf(library.isInstalled) }
    val loadedBefore = remember { library.status is RdpLibrary.Status.Ready }
    val expected = RdpLibrary.KNOWN_PACKS.firstOrNull { it.abi == library.abi }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    (context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("打不开所选文件")).use { library.install(it) }
                    library.load()
                }
            }
            busy = false
            installed = library.isInstalled
            result.fold(
                onSuccess = { st ->
                    when {
                        loadedBefore -> message = "已导入。当前进程里已经加载了旧的 RDP 组件，重启应用后生效。"
                        st is RdpLibrary.Status.Ready -> onInstalled()
                        else -> error = (st as? RdpLibrary.Status.Failed)?.reason ?: "已导入，但加载失败"
                    }
                },
                onFailure = { error = it.message ?: it.javaClass.simpleName },
            )
        }
    }

    val status = when (val st = library.status) {
        is RdpLibrary.Status.Ready -> "已加载：${st.version}（${st.source}）"
        is RdpLibrary.Status.Failed -> st.reason
        RdpLibrary.Status.NotInstalled -> if (installed) "已导入组件包，下次连接 RDP 时加载" else "还没有加载（连接 RDP 时加载 APK 自带的组件）"
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("RDP 组件") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "RDP 用 FreeRDP ${RdpLibrary.FREERDP_VERSION}（原生库），已经随应用安装。" +
                        "这里可以导入新的组件包来替换它，不用重装应用。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "本机 ${library.abi}" + (expected?.let { " · 组件包 ${RdpLibrary.packFileName(it.abi)}" } ?: " · 没有对应的组件包") +
                        if (installed) " · 已导入覆盖包" else "",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) Text("正在校验并导入…", style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { runCatching { pick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) } }) {
                Text("导入组件包")
            }
        },
        dismissButton = {
            Row {
                if (installed) {
                    TextButton(enabled = !busy, onClick = {
                        library.uninstall()
                        installed = false
                        message = "已移除导入的组件包，" + if (loadedBefore) "重启应用后改用 APK 自带的。" else "将使用 APK 自带的。"
                    }) { Text("移除覆盖包") }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}
