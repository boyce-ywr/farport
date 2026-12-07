package com.ywr.waypoint.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.ywr.waypoint.core.rdp.RdpLibrary
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 安装 RDP 组件包（libwaypoint-rdp.so，D7：不进主 APK）。两种来源：
 * - 从文件导入：把 `rdp-pack-<abi>.zip` 拷到手机上，用系统文件选择器选它
 * - 下载：地址模板可改（`{abi}` 自动替换），默认指向仓库 release
 * 两条路都会校验整包 SHA-256 必须是已知的构建（[RdpLibrary.KNOWN_PACKS]）。
 */
@Composable
fun RdpInstallDialog(library: RdpLibrary, settings: Settings, onInstalled: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(settings.rdpPackUrl) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val expected = RdpLibrary.KNOWN_PACKS.firstOrNull { it.abi == library.abi }

    fun install(open: () -> InputStream) {
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    open().use { input ->
                        library.install(input) { n -> progress = "%.1f MB".format(n / 1048576f) }
                    }
                    library.load()
                }
            }
            busy = false
            result.fold(
                onSuccess = { st ->
                    if (st is RdpLibrary.Status.Ready) onInstalled()
                    else error = (st as? RdpLibrary.Status.Failed)?.reason ?: "已安装，但加载失败；请重启应用后再试"
                },
                onFailure = { error = it.message ?: it.javaClass.simpleName },
            )
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) install { context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("打不开所选文件") }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("安装 RDP 组件") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "RDP 用 FreeRDP ${RdpLibrary.FREERDP_VERSION}（原生库）。为了主程序小，它单独打包，按需安装一次即可。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "本机：${library.abi}" + (expected?.let { " · 组件包 ${RdpLibrary.packFileName(it.abi)}（%.1f MB）".format(it.size / 1048576f) } ?: " · 没有对应的组件包"),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    url, { url = it }, label = { Text("下载地址（{abi} 会被替换）") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    modifier = Modifier.fillMaxWidth(), enabled = !busy,
                )
                progress?.takeIf { busy }?.let { Text("正在安装… $it", style = MaterialTheme.typography.bodySmall) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                settings.rdpPackUrl = url.trim()
                val target = url.trim().replace("{abi}", library.abi)
                install {
                    val c = URL(target).openConnection() as HttpURLConnection
                    c.connectTimeout = 15_000
                    c.readTimeout = 30_000
                    c.instanceFollowRedirects = true
                    if (c.responseCode !in 200..299) throw IllegalStateException("下载失败：HTTP ${c.responseCode}")
                    c.inputStream
                }
            }) { Text("下载并安装") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = { runCatching { pick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) } }) {
                    Text("从文件导入")
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            }
        },
    )
}
