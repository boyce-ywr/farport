package com.ywr.waypoint.ui

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.R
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
                    (context.contentResolver.openInputStream(uri) ?: throw IllegalStateException(tx(R.string.can_t_open_the_selected_file))).use { library.install(it) }
                    library.load()
                }
            }
            busy = false
            installed = library.isInstalled
            result.fold(
                onSuccess = { st ->
                    when {
                        loadedBefore -> message = tx(R.string.imported_an_older_rdp_component_is)
                        st is RdpLibrary.Status.Ready -> onInstalled()
                        else -> error = (st as? RdpLibrary.Status.Failed)?.reason ?: tx(R.string.imported_but_loading_failed)
                    }
                },
                onFailure = { error = it.message ?: it.javaClass.simpleName },
            )
        }
    }

    val status = when (val st = library.status) {
        is RdpLibrary.Status.Ready -> tx(R.string.loaded, st.version, st.source)
        is RdpLibrary.Status.Failed -> st.reason
        RdpLibrary.Status.NotInstalled -> if (installed) tx(R.string.component_pack_imported_it_loads_on) else tx(R.string.not_loaded_yet_the_bundled_component)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(tx(R.string.rdp_component)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tx(R.string.rdp_uses_freerdp_native_library_installed, RdpLibrary.FREERDP_VERSION) +
                        tx(R.string.you_can_import_a_newer_component),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    tx(R.string.this_device_2, library.abi) + (expected?.let { tx(R.string.suffix_pack, RdpLibrary.packFileName(it.abi)) } ?: tx(R.string.suffix_no_pack)) +
                        if (installed) tx(R.string.suffix_override_imported) else "",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) Text(tx(R.string.verifying_and_importing), style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { runCatching { pick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) } }) {
                Text(tx(R.string.import_component_pack))
            }
        },
        dismissButton = {
            Row {
                if (installed) {
                    TextButton(enabled = !busy, onClick = {
                        library.uninstall()
                        installed = false
                        message = tx(R.string.removed_the_imported_pack) + if (loadedBefore) tx(R.string.restart_the_app_to_switch_back) else tx(R.string.the_bundled_one_will_be_used)
                    }) { Text(tx(R.string.remove_override_pack)) }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text(tx(R.string.close)) }
            }
        },
    )
}
