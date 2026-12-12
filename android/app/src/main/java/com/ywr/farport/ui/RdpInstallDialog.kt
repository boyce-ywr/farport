package com.ywr.farport.ui

import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.R
import com.ywr.farport.feature.remote.R as RemoteR
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.ywr.farport.core.rdp.RdpLibrary
import com.ywr.farport.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** RDP 组件当前状态的一句话（设置卡片与组件框共用）。 */
fun rdpStatusText(library: RdpLibrary): String = when (val st = library.status) {
    is RdpLibrary.Status.Ready -> tx(R.string.loaded, st.version, st.source)
    is RdpLibrary.Status.Failed -> st.reason
    RdpLibrary.Status.NotLoaded -> if (library.isInstalled) tx(R.string.component_pack_imported_it_loads_on) else tx(R.string.not_loaded_yet_the_bundled_component)
}

/**
 * 设置 › 远控 › 高级：替换内置的 RDP 组件（libwaypoint-rdp.so，D14）。**只从设置进来**，连接流程从不打开它。
 *
 * release 包已经自带 so，正常不需要来这里；这里只是「不重装 APK 就换 so」的覆盖路径：
 * 把 `rdp-pack-<abi>.zip` 拷到手机上，用系统文件选择器导入。整包 SHA-256 必须是已知的构建（[RdpLibrary.KNOWN_PACKS]）。
 * 导入的包优先于 APK 自带的；同一进程里 so 加载后卸不掉，所以已经加载过时要重启应用才换成新的。
 */
@Composable
fun RdpInstallDialog(library: RdpLibrary, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var installed by remember { mutableStateOf(library.isInstalled) }
    // 导入 / 移除之后重新读状态
    var tick by remember { mutableIntStateOf(0) }
    val loadedBefore = remember { library.status is RdpLibrary.Status.Ready }
    val expected = RdpLibrary.KNOWN_PACKS.firstOrNull { it.abi == library.abi }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        error = null
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    (context.contentResolver.openInputStream(uri) ?: throw IllegalStateException(tx(R.string.can_t_open_the_selected_file))).use { library.install(it) }
                    if (loadedBefore) library.status else library.load()
                }
            }
            busy = false
            installed = library.isInstalled
            tick++
            result.fold(
                onSuccess = { st ->
                    when {
                        loadedBefore -> message = tx(R.string.imported_an_older_rdp_component_is)
                        // 成功时状态行会变成「已加载：…（导入的组件包）」；导入的包加载失败会退回内置的，把原因写出来
                        st is RdpLibrary.Status.Ready && library.packError == null -> {}
                        else -> error = tx(R.string.imported_but_loading_failed) + ": " + (library.packError ?: (st as? RdpLibrary.Status.Failed)?.reason.orEmpty())
                    }
                },
                onFailure = { error = it.message ?: it.javaClass.simpleName },
            )
        }
    }

    val status = remember(tick, busy) { rdpStatusText(library) }
    val failure = library.status as? RdpLibrary.Status.Failed

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(tx(R.string.rdp_replace_component)) },
        text = {
            // 组件状态、报错原文、ABI / 包名都可以长按选中
            Selectable {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tx(R.string.rdp_uses_freerdp_native_library_installed, RdpLibrary.FREERDP_VERSION) +
                        tx(R.string.you_can_import_a_newer_component),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                failure?.detail?.let { DetailsToggle(it) }
                Text(
                    tx(R.string.this_device_2, library.abi) + (expected?.let { tx(R.string.suffix_pack, RdpLibrary.packFileName(it.abi)) } ?: tx(R.string.suffix_no_pack)) +
                        if (installed) tx(R.string.suffix_override_imported) else "",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) Text(tx(R.string.verifying_and_importing), style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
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
                        tick++
                        message = tx(R.string.removed_the_imported_pack) + if (loadedBefore) tx(R.string.restart_the_app_to_switch_back) else tx(R.string.the_bundled_one_will_be_used)
                    }) { Text(tx(R.string.remove_override_pack)) }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text(tx(R.string.close)) }
            }
        },
    )
}

/**
 * 连接 RDP 时组件确实加载失败：提示一次。人话原因在正文，dlopen / JNI 原文折叠在「详情」里，
 * 给一个去设置（远控 › 高级）导入组件包的入口；JNI 接口对不上（[RdpLibrary.Problem.Incompatible]）时只叫人升级应用。
 * 这里本身不导入任何东西。
 */
@Composable
fun RdpUnavailableDialog(failure: RdpLibrary.Status.Failed, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val outdated = failure.problem == RdpLibrary.Problem.Incompatible
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(if (outdated) RemoteR.string.remote_fail_outdated_component else RemoteR.string.remote_fail_missing_component)) },
        text = {
            Selectable {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(failure.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                // 接口对不上只能升级应用：不给「导入组件包」这条会误导人的路
                if (!outdated) Text(tx(RemoteR.string.remote_fail_missing_component_next), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                failure.detail?.let { DetailsToggle(it) }
            }
            }
        },
        confirmButton = {
            if (outdated) {
                TextButton(onClick = onDismiss) { Text(tx(R.string.got_it)) }
            } else {
                TextButton(onClick = onOpenSettings) { Text(tx(RemoteR.string.remote_import_rdp_component)) }
            }
        },
        dismissButton = { if (!outdated) TextButton(onClick = onDismiss) { Text(tx(R.string.close)) } },
    )
}

/** 「详情」：点开才显示报错原文。 */
@Composable
private fun DetailsToggle(detail: String) {
    var open by remember(detail) { mutableStateOf(false) }
    Text(
        tx(R.string.rdp_details_show) + if (open) " ▴" else " ▾",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { open = !open },
    )
    if (open) Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant)
}
