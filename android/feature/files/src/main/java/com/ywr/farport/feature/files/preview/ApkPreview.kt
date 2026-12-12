package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.feature.files.R
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.files.FileKind
import com.ywr.farport.core.files.Formats
import com.ywr.farport.feature.files.CenterMessage
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.PreviewRequest
import com.ywr.farport.feature.files.PropertyRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** 从 APK 文件里解析出来的信息。 */
internal class ApkInfo(
    val label: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val permissions: List<String>,
    /** 每个签名证书的 SHA-256（冒号分隔的十六进制）。 */
    val signers: List<String>,
    val icon: Bitmap?,
    /** 设备上已装的同包名应用的版本；没装为 null。 */
    val installedVersion: String?,
    val installedVersionCode: Long?,
    /** 已装版本的签名是否与这个 APK 一致；没装为 null。 */
    val signatureMatches: Boolean?,
)

internal object ApkInspector {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }

    @Suppress("DEPRECATION")
    fun inspect(context: Context, file: File): ApkInfo {
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or
            (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        // 带签名标志的解析会让系统去校验签名；校验本身失败（比如旁边有 .idsig 而存储不支持 fs-verity）时
        // 整个调用返回 null。这时退一步：不要签名再解析一次，至少把清单信息显示出来。
        val info: PackageInfo = pm.getPackageArchiveInfo(file.path, flags)
            ?: pm.getPackageArchiveInfo(file.path, PackageManager.GET_PERMISSIONS)
            ?: throw IllegalArgumentException(tx(R.string.fm_not_a_valid_apk_the_system))
        val app = info.applicationInfo ?: throw IllegalArgumentException(tx(R.string.fm_the_apk_has_no_application_info))
        // 图标和名字在 APK 自己的资源里：告诉系统去这个文件里找
        app.sourceDir = file.path
        app.publicSourceDir = file.path
        val icon = runCatching {
            val d = app.loadIcon(pm)
            val size = 192
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { b ->
                d.setBounds(0, 0, size, size)
                d.draw(Canvas(b))
            }
        }.getOrNull()

        val signers = signatures(info)
        val installed = runCatching { pm.getPackageInfo(info.packageName, flags) }.getOrNull()
        val installedSigners = installed?.let(::signatures)
        return ApkInfo(
            label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(info.packageName),
            packageName = info.packageName,
            versionName = info.versionName ?: "—",
            versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(),
            minSdk = app.minSdkVersion,
            targetSdk = app.targetSdkVersion,
            permissions = info.requestedPermissions?.toList().orEmpty(),
            signers = signers,
            icon = icon,
            installedVersion = installed?.versionName,
            installedVersionCode = installed?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() },
            // 这个 APK 的签名没读到时不下结论（null），免得把「读不到」说成「不一致」
            signatureMatches = installedSigners?.takeIf { signers.isNotEmpty() && it.isNotEmpty() }?.let { it.toSet() == signers.toSet() },
        )
    }

    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo): List<String> {
        val raw = if (Build.VERSION.SDK_INT >= 28) {
            val s = info.signingInfo
            when {
                s == null -> emptyArray()
                s.hasMultipleSigners() -> s.apkContentsSigners
                else -> s.signingCertificateHistory
            }
        } else {
            info.signatures
        }
        return raw?.map { sha256Hex(it.toByteArray()) }.orEmpty()
    }
}

private sealed interface InstallState {
    data object Idle : InstallState
    data class Copying(val progress: Float) : InstallState
    data object WaitingForUser : InstallState
    data object Installed : InstallState
    data class Failed(val message: String) : InstallState
}

/**
 * APK 详情：图标、应用名、包名、版本、SDK 范围、权限、签名摘要；以及应用内安装。
 *
 * 安装走 `PackageInstaller` 会话（不是 `ACTION_VIEW` / `ACTION_INSTALL_PACKAGE` 把文件甩给别的应用）：
 * 把 APK 字节写进会话 → commit → 系统回调 `STATUS_PENDING_USER_ACTION` 时弹出**系统自己的**确认框 → 回调成功/失败。
 * 没有「安装未知应用」授权（`REQUEST_INSTALL_PACKAGES` 对应的开关）时，先引导到系统设置里本应用那一页。
 */
@Composable
internal fun ApkPreview(workspace: FilesWorkspace, request: PreviewRequest, file: File) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val colors = LocalFilesStyle.current.colors
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<ApkInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var install by remember { mutableStateOf<InstallState>(InstallState.Idle) }
    var canInstall by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var copyProgress by remember { mutableFloatStateOf(0f) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(file, reload) {
        try {
            info = withContext(Dispatchers.IO) { ApkInspector.inspect(context, file) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    // 「安装未知应用」设置页回来后重新查一次
    val unknownSources = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        canInstall = context.packageManager.canRequestPackageInstalls()
    }
    // 系统的安装确认框
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    // 安装结果的回调：一个只对本应用可见的广播
    val action = remember { "com.ywr.farport.feature.files.INSTALL_RESULT.${System.nanoTime()}" }
    DisposableEffect(action) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        install = InstallState.WaitingForUser
                        @Suppress("DEPRECATION")
                        val ask = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        } else {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        }
                        if (ask != null) runCatching { confirm.launch(ask) }.onFailure { install = InstallState.Failed(tx(R.string.fm_can_t_show_the_system_s)) }
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        install = InstallState.Installed
                        reload++
                    }
                    else -> install = InstallState.Failed(describeInstallFailure(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)))
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, IntentFilter(action))
        }
        onDispose { context.unregisterReceiver(receiver) }
    }

    fun startInstall() {
        install = InstallState.Copying(0f)
        copyProgress = 0f
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val installer = context.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setSize(file.length())
                        info?.packageName?.let(::setAppPackageName)
                        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                    }
                    val sessionId = installer.createSession(params)
                    installer.openSession(sessionId).use { session ->
                        val total = file.length().coerceAtLeast(1)
                        session.openWrite("base.apk", 0, file.length()).use { out ->
                            file.inputStream().use { input ->
                                val buf = ByteArray(256 * 1024)
                                var done = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    copyProgress = done.toFloat() / total
                                }
                            }
                            session.fsync(out)
                        }
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        val callback = PendingIntent.getBroadcast(
                            context, sessionId, Intent(action).setPackage(context.packageName), flags,
                        )
                        session.commit(callback.intentSender)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                install = InstallState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    val apk = info
    when {
        error != null -> CenterMessage(tx(R.string.fm_can_t_parse_this_apk), detail = error, isError = true)
        apk == null -> CenterMessage(tx(R.string.fm_parsing))
        else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant), contentAlignment = Alignment.Center) {
                    apk.icon?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize()) }
                }
                // 应用名、包名常要抄走（查应用商店、adb 命令）
                Selectable(Modifier.padding(start = 12.dp)) {
                    Column {
                        Text(apk.label, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                        Text(apk.packageName, style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono), color = scheme.onSurfaceVariant)
                    }
                }
            }

            // ── 安装 ──
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surface).padding(12.dp)) {
                val relation = when {
                    apk.installedVersionCode == null -> tx(R.string.fm_this_app_isn_t_installed_on)
                    apk.signatureMatches == false -> tx(R.string.fm_is_installed_but_with_a_different, apk.installedVersion)
                    apk.versionCode > apk.installedVersionCode -> tx(R.string.fm_is_installed_this_is_a_newer, apk.installedVersion, apk.installedVersionCode)
                    apk.versionCode == apk.installedVersionCode -> tx(R.string.fm_this_exact_version_is_already_installed, apk.installedVersion)
                    else -> tx(R.string.fm_the_installed_version_is_newer_the, apk.installedVersion)
                }
                Text(relation, style = MaterialTheme.typography.bodySmall, color = if (apk.signatureMatches == false) colors.error else scheme.onSurfaceVariant)
                when (val st = install) {
                    InstallState.Idle -> if (canInstall) {
                        ChromeAction(if (apk.installedVersionCode == null) tx(R.string.fm_install) else tx(R.string.fm_install_over), emphasized = true, onClick = ::startInstall)
                    } else {
                        Text(
                            tx(R.string.fm_waypoint_isn_t_allowed_to_install),
                            modifier = Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurface,
                        )
                        ChromeAction(tx(R.string.fm_allow_installing_unknown_apps), emphasized = true) {
                            runCatching {
                                unknownSources.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                            }
                        }
                    }
                    is InstallState.Copying -> {
                        Text(tx(R.string.fm_handing_the_package_to_the_system), modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
                        LinearProgressIndicator(
                            progress = { copyProgress },
                            modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(2.dp),
                            color = scheme.primary,
                            trackColor = scheme.outline,
                        )
                    }
                    InstallState.WaitingForUser -> Text(tx(R.string.fm_waiting_for_you_to_confirm_in), modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = colors.busy)
                    InstallState.Installed -> Text(tx(R.string.fm_installed_successfully), modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = colors.ok)
                    is InstallState.Failed -> {
                        Selectable { Text(tx(R.string.fm_install_failed, st.message), modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = colors.error) }
                        ChromeAction(tx(R.string.fm_retry), emphasized = true, onClick = ::startInstall)
                    }
                }
            }

            Selectable {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PropertyRow(tx(R.string.fm_prop_version), tx(R.string.fm_paren_pair, apk.versionName, apk.versionCode))
                    PropertyRow("SDK", tx(R.string.fm_sdk_min_target, apk.minSdk, apk.targetSdk))
                    PropertyRow(tx(R.string.fm_file_size), Formats.size(request.entry.size))
                    Text(tx(R.string.fm_signing_certificate_sha_256), modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    if (apk.signers.isEmpty()) {
                        Text(tx(R.string.fm_no_signature_could_be_read_the), style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                    for (s in apk.signers) {
                        Text(s, style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono), color = scheme.onSurface)
                    }
                    Text(tx(R.string.fm_permissions_count, apk.permissions.size), modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    if (apk.permissions.isEmpty()) Text(tx(R.string.fm_requests_no_permissions), style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
                    for (p in apk.permissions) {
                        Text(
                            p.removePrefix("android.permission."),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                            color = if (p in SENSITIVE_PERMISSIONS) colors.busy else scheme.onSurface,
                        )
                    }
                }
            }
            ChromeAction(tx(R.string.fm_browse_package_contents_open_as_zip)) {
                workspace.preview(request.backend, request.entry, FileKind.Archive, replace = false)
            }
        }
    }
}

internal fun describeInstallFailure(status: Int, message: String?): String {
    val reason = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> tx(R.string.fm_cancelled)
        PackageInstaller.STATUS_FAILURE_BLOCKED -> tx(R.string.fm_blocked_by_the_system_or_device)
        PackageInstaller.STATUS_FAILURE_CONFLICT -> tx(R.string.fm_conflicts_with_the_installed_app_different)
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> tx(R.string.fm_incompatible_with_this_device_cpu_architectu)
        PackageInstaller.STATUS_FAILURE_INVALID -> tx(R.string.fm_the_package_is_invalid_or_corrupted)
        PackageInstaller.STATUS_FAILURE_STORAGE -> tx(R.string.fm_not_enough_storage_space)
        else -> tx(R.string.fm_the_system_refused_the_installation)
    }
    return if (message.isNullOrBlank() || status == PackageInstaller.STATUS_FAILURE_ABORTED) reason else tx(R.string.fm_paren_pair, reason, message)
}

/** 在权限列表里用强调色标出来的那些（能碰到隐私或钱的）。 */
private val SENSITIVE_PERMISSIONS = setOf(
    "android.permission.READ_SMS", "android.permission.SEND_SMS", "android.permission.RECEIVE_SMS",
    "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS", "android.permission.READ_CALL_LOG",
    "android.permission.CALL_PHONE", "android.permission.RECORD_AUDIO", "android.permission.CAMERA",
    "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.MANAGE_EXTERNAL_STORAGE", "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.SYSTEM_ALERT_WINDOW", "android.permission.BIND_ACCESSIBILITY_SERVICE",
    "android.permission.QUERY_ALL_PACKAGES", "android.permission.READ_PHONE_STATE",
)
