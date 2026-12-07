package com.ywr.waypoint.feature.files

import com.ywr.waypoint.core.base.tx
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.files.ContentResolverDocumentSource
import com.ywr.waypoint.core.files.SafBackend

/**
 * 本机文件访问权限。
 *
 * - Android 11+：`MANAGE_EXTERNAL_STORAGE`（「所有文件访问权限」），只能把用户带到系统设置页去开
 * - Android 8–10：运行时权限 `READ/WRITE_EXTERNAL_STORAGE`
 * - 用户不愿意给全盘权限：走 SAF，用系统的目录选择器授权一棵目录树（[SafBackend]）
 *
 * 这里调起的都是系统自己的授权界面，不是把文件甩给别的应用。
 */
object StorageAccess {
    fun hasAllFilesAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** Android 11+ 的「所有文件访问权限」设置页（直达本应用那一项；个别 ROM 不支持直达时退到总列表）。 */
    fun allFilesAccessIntents(context: Context): List<Intent> = listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
    )

    /** 把用户之前授权过的目录树（持久化权限）列出来。 */
    fun persistedTrees(context: Context): List<Uri> =
        context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }

    fun openTree(context: Context, treeUri: Uri): SafBackend =
        SafBackend(ContentResolverDocumentSource(context, treeUri), "saf:$treeUri")

    /** 记住这棵树的读写权限（重启后仍然有效）。 */
    fun persist(context: Context, treeUri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
    }

    fun release(context: Context, treeUri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.releasePersistableUriPermission(treeUri, flags) }
    }
}

/**
 * 授权引导卡片：说明为什么要、给两条路（全盘 / 只授权一个目录）。
 *
 * @param onGranted 从系统设置页回来后由调用方重新检查 [StorageAccess.hasAllFilesAccess]
 * @param onTreePicked 用户用系统目录选择器选了一个目录
 */
@Composable
fun StorageAccessCard(
    onGranted: () -> Unit,
    onTreePicked: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    onLater: (() -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onGranted() }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onGranted() }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            StorageAccess.persist(context, uri)
            onTreePicked(uri)
        }
    }
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surface)
            .padding(14.dp),
    ) {
        Text(tx(R.string.fm_the_file_manager_needs_storage_access), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
        Text(
            tx(R.string.fm_with_all_files_access_you_can) +
                tx(R.string.fm_if_you_d_rather_not_grant),
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        ChromeAction(tx(R.string.fm_grant_all_files_access), Modifier.padding(top = 6.dp), emphasized = true) {
            if (Build.VERSION.SDK_INT >= 30) {
                // 先试直达本应用的那一页；ROM 不支持（ActivityNotFoundException）再退到总列表
                for (intent in StorageAccess.allFilesAccessIntents(context)) {
                    if (runCatching { settings.launch(intent) }.isSuccess) break
                }
            } else {
                legacy.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }
        }
        ChromeAction(tx(R.string.fm_grant_just_one_folder)) { runCatching { tree.launch(null) } }
        if (onLater != null) ChromeAction(tx(R.string.fm_later), onClick = onLater)
    }
}
