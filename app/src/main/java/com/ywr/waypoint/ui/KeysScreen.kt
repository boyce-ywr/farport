package com.ywr.waypoint.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.WaypointApp
import com.ywr.waypoint.core.creds.putString
import com.ywr.waypoint.core.files.LocalBackend
import com.ywr.waypoint.core.files.PosixPath
import com.ywr.waypoint.core.ssh.SshKeys
import com.ywr.waypoint.data.SshKeyEntry
import com.ywr.waypoint.feature.files.LocalPickerDialog
import com.ywr.waypoint.feature.files.StorageAccess
import com.ywr.waypoint.feature.files.inAppTextMenu
import com.ywr.waypoint.session.BiometricGate
import com.ywr.waypoint.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface KeyDialog {
    data object Generate : KeyDialog
    data object Import : KeyDialog
    data class Detail(val key: SshKeyEntry) : KeyDialog
    data class Delete(val key: SshKeyEntry) : KeyDialog
    data class ExportWarn(val key: SshKeyEntry) : KeyDialog
    data class ExportConfirm(val key: SshKeyEntry) : KeyDialog
}

/**
 * 密钥库：生成（ed25519 / RSA 2048 / RSA 4096）、导入（OpenSSH / PEM / PuTTY PPK，自动识别）、
 * 口令加密、查看公钥与指纹、导出（二次确认 + 身份验证）、删除；以及生物识别锁的开关。
 */
@Composable
fun KeysScreen(app: WaypointApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var dialog by remember { mutableStateOf<KeyDialog?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var locked by remember { mutableStateOf(app.settings.biometricLock) }

    fun copy(label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    /** 开/关生物识别锁：先验证身份，再把全部凭据换一把主密钥重新加密。 */
    fun setLock(enable: Boolean) {
        val availability = app.gate.availability()
        if (enable && availability != BiometricGate.Availability.Ready) {
            notice = availability.message
            return
        }
        busy = if (enable) "正在开启生物识别锁…" else "正在关闭生物识别锁…"
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                val auth = app.gate.authenticateBlocking(if (enable) "开启后，使用保存的密码和私钥前需要验证身份" else "关闭生物识别锁")
                if (!auth.ok) return@withContext "没有通过身份验证" + (auth.message?.let { "：$it" } ?: "")
                runCatching { app.creds.rewrapAll(protect = enable) }.exceptionOrNull()?.message
            }
            busy = null
            if (error == null) {
                app.settings.biometricLock = enable
                locked = enable
                notice = if (enable) "已开启：保存的密码和私钥现在由需要身份验证的主密钥保护（验证一次 5 分钟内有效）" else "已关闭生物识别锁"
            } else {
                notice = error
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextAction("‹ 返回", onClick = onBack)
            Spacer(Modifier.weight(1f))
            TextAction("导入", onClick = { dialog = KeyDialog.Import })
            TextAction("生成", emphasized = true, onClick = { dialog = KeyDialog.Generate })
        }
        Text("密钥与凭据", style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)

        Surface(shape = RoundedCornerShape(12.dp), color = scheme.surface) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(locked, enabled = busy == null, role = Role.Switch) { setLock(it) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("生物识别锁", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(
                        "使用保存的密码、私钥前先验证指纹 / 面容或锁屏密码。由 Android Keystore 强制，不只是界面上挡一下。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Switch(checked = locked, onCheckedChange = null, enabled = busy == null)
            }
        }
        busy?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.primary) }
        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }

        SectionTitle("SSH 密钥（${app.keys.keys.size}）")
        if (app.keys.keys.isEmpty()) {
            Text(
                "还没有密钥。点右上角「生成」新建一把，或「导入」已有的私钥（OpenSSH / PEM / PuTTY PPK）。",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        for (key in app.keys.keys) {
            ListCard(onClick = { dialog = KeyDialog.Detail(key) }) {
                Column(Modifier.weight(1f)) {
                    Text(key.name, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        key.typeLabel + (if (key.encrypted) " · 有口令" else "") + " · " + key.fingerprint,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
                TextAction("复制公钥") {
                    copy("ssh public key", key.publicKeyLine)
                    notice = "已复制「${key.name}」的公钥，追加到服务器的 ~/.ssh/authorized_keys 即可"
                }
            }
        }
    }

    /** 把一把新密钥落库：私钥进 CredentialStore，元数据进 keys.json。 */
    suspend fun store(entry: SshKeyEntry, privateKey: ByteArray, rememberPassphrase: CharArray?) {
        app.gate.unlockingAsync("保存密钥到加密存储") {
            app.creds.put(entry.privateCredId, privateKey)
            if (rememberPassphrase != null && rememberPassphrase.isNotEmpty()) {
                app.creds.putString(entry.passphraseCredId, String(rememberPassphrase))
            } else {
                app.creds.delete(entry.passphraseCredId)
            }
        }
        privateKey.fill(0)
        app.keys.upsert(entry)
    }

    when (val d = dialog) {
        null -> {}
        KeyDialog.Generate -> GenerateKeyDialog(
            onDismiss = { dialog = null },
            onGenerate = { name, algorithm, passphrase, remember ->
                val pw = passphrase.takeIf { it.isNotEmpty() }?.toCharArray()
                val g = withContext(Dispatchers.Default) { SshKeys.generate(algorithm, name, pw) }
                val info = withContext(Dispatchers.Default) { SshKeys.info(SshKeys.parsePrivateKey(g.privateKeyOpenSsh, pw), name) }
                val entry = SshKeyEntry(
                    name = name, keyType = info.keyType, bits = info.bits, fingerprint = info.fingerprint,
                    publicKeyLine = info.publicKeyLine, encrypted = pw != null,
                )
                store(entry, g.privateKeyOpenSsh, if (remember) pw else null)
                dialog = KeyDialog.Detail(entry)
            },
        )
        KeyDialog.Import -> ImportKeyDialog(
            app = app,
            onDismiss = { dialog = null },
            onImport = { name, data, passphrase, remember ->
                val pw = passphrase.takeIf { it.isNotEmpty() }?.toCharArray()
                val imported = withContext(Dispatchers.Default) { SshKeys.importPrivateKey(data, pw, name) }
                val entry = SshKeyEntry(
                    name = name, keyType = imported.info.keyType, bits = imported.info.bits,
                    fingerprint = imported.info.fingerprint, publicKeyLine = imported.info.publicKeyLine, encrypted = pw != null,
                )
                store(entry, imported.privateKeyOpenSsh, if (remember) pw else null)
                notice = "已从 ${imported.sourceFormat.label} 格式导入「$name」"
                dialog = KeyDialog.Detail(entry)
            },
        )
        is KeyDialog.Detail -> KeyDetailDialog(
            key = d.key,
            usedBy = app.hosts.hosts.filter { it.keyId == d.key.id }.map { it.name.ifBlank { it.host } },
            onCopy = {
                copy("ssh public key", d.key.publicKeyLine)
                notice = "已复制公钥"
            },
            onExport = { dialog = KeyDialog.ExportWarn(d.key) },
            onDelete = { dialog = KeyDialog.Delete(d.key) },
            onDismiss = { dialog = null },
        )
        is KeyDialog.Delete -> {
            val users = app.hosts.hosts.filter { it.keyId == d.key.id }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("删除密钥「${d.key.name}」？") },
                text = {
                    Text(
                        "私钥会从这台设备上彻底删除，无法恢复。" +
                            if (users.isEmpty()) "" else "\n\n还有 ${users.size} 台主机在用它：${users.joinToString("、") { it.name.ifBlank { it.host } }}。删除后这些主机会连不上，需要重新选择密钥。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    TextButton({
                        val key = d.key
                        dialog = null
                        app.keys.delete(key.id)
                        users.forEach { app.sessions.forgetHost(it.id) }
                        Thread { listOf(key.privateCredId, key.passphraseCredId).forEach(app.creds::delete) }.start()
                    }) { Text("删除", color = scheme.error) }
                },
                dismissButton = { TextButton({ dialog = null }) { Text("取消") } },
            )
        }
        // ── 导出：第一次确认（讲清楚后果） ──
        is KeyDialog.ExportWarn -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("导出私钥？") },
            text = {
                Text(
                    "私钥平时以密文存在这台设备上，取不出来。导出之后它就是一份普通文本：" +
                        "任何拿到它的人都能登录所有信任这把公钥的服务器。\n\n只在需要把密钥搬到另一台设备时才导出，用完就删掉那份副本。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = { TextButton({ dialog = KeyDialog.ExportConfirm(d.key) }) { Text("我知道，继续") } },
            dismissButton = { TextButton({ dialog = null }) { Text("取消") } },
        )
        // ── 导出：第二次确认（选去向 + 勾选确认），之后还要过一次身份验证 ──
        is KeyDialog.ExportConfirm -> ExportKeyDialog(
            key = d.key,
            canSaveToFile = StorageAccess.hasAllFilesAccess(context),
            downloadDir = app.files.downloadDir,
            onDismiss = { dialog = null },
            onExport = { toFile, exportPassphrase ->
                val key = d.key
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        // 设备有锁屏/指纹就一定先验证（不管生物识别锁开没开）
                        if (app.gate.availability() == BiometricGate.Availability.Ready) {
                            val auth = app.gate.authenticateBlocking("导出私钥「${key.name}」")
                            require(auth.ok) { "没有通过身份验证" + (auth.message?.let { "：$it" } ?: "") }
                        }
                        var bytes = app.creds.get(key.privateCredId) ?: error("密钥库里找不到这把私钥")
                        if (!key.encrypted && exportPassphrase.isNotEmpty()) {
                            // 存的是无口令私钥：导出的副本可以另加一道口令
                            val kp = SshKeys.parsePrivateKey(bytes, null)
                            bytes.fill(0)
                            bytes = SshKeys.toOpenSsh(kp, key.name, exportPassphrase.toCharArray())
                        }
                        try {
                            if (toFile) {
                                val local = LocalBackend()
                                val dir = app.files.downloadDir
                                val taken = local.list(dir).mapTo(HashSet()) { it.name.lowercase() }
                                val safe = key.name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").ifBlank { "key" }
                                val name = PosixPath.uniqueName("waypoint_$safe") { it.lowercase() in taken }
                                local.openWrite(PosixPath.join(dir, name)).use { it.write(bytes) }
                                "已导出到 $dir/$name"
                            } else {
                                withContext(Dispatchers.Main) { copy("ssh private key", String(bytes, Charsets.UTF_8)) }
                                "私钥已复制到剪贴板。粘贴完请尽快复制点别的东西把它顶掉。"
                            }
                        } finally {
                            bytes.fill(0)
                        }
                    }
                }
                notice = result.getOrElse { "导出失败：${it.message}" }
                dialog = null
            },
        )
    }
}

@Composable
private fun GenerateKeyDialog(
    onDismiss: () -> Unit,
    onGenerate: suspend (name: String, algorithm: SshKeys.Algorithm, passphrase: String, remember: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var algorithm by remember { mutableStateOf(SshKeys.Algorithm.Ed25519) }
    var passphrase by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var rememberPw by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("生成 SSH 密钥") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Column(Modifier.selectableGroup()) {
                    for (a in SshKeys.Algorithm.entries) {
                        Row(
                            Modifier.fillMaxWidth().selectable(algorithm == a, role = Role.RadioButton) { algorithm = a },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(algorithm == a, onClick = null, modifier = Modifier.padding(8.dp))
                            Text(
                                a.label + when (a) {
                                    SshKeys.Algorithm.Ed25519 -> "（推荐：又短又快）"
                                    SshKeys.Algorithm.Rsa2048 -> "（兼容老服务器）"
                                    SshKeys.Algorithm.Rsa4096 -> "（生成要几秒）"
                                },
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                PassphraseFields(passphrase, { passphrase = it }, again, { again = it }, rememberPw, { rememberPw = it })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                error = when {
                    name.isBlank() -> "给这把密钥起个名字"
                    passphrase != again -> "两次输入的口令不一致"
                    else -> null
                }
                if (error != null) return@TextButton
                busy = true
                scope.launch {
                    try {
                        onGenerate(name.trim(), algorithm, passphrase, rememberPw)
                    } catch (e: Exception) {
                        error = e.message ?: e.javaClass.simpleName
                    }
                    busy = false
                }
            }) { Text(if (busy) "生成中…" else "生成") }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun PassphraseFields(
    passphrase: String,
    onPassphrase: (String) -> Unit,
    again: String,
    onAgain: (String) -> Unit,
    remember: Boolean,
    onRemember: (Boolean) -> Unit,
) {
    OutlinedTextField(
        passphrase, onPassphrase, label = { Text("口令（可选，用来加密私钥本身）") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    if (passphrase.isNotEmpty()) {
        OutlinedTextField(
            again, onAgain, label = { Text("再输一遍口令") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        RememberRow(remember, onRemember)
    }
}

@Composable
private fun RememberRow(remember: Boolean, onRemember: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(remember, role = Role.Checkbox, onValueChange = onRemember),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(remember, onCheckedChange = null, modifier = Modifier.padding(8.dp))
        Text("记住口令（存进加密存储；不勾选则每次连接时询问）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun ImportKeyDialog(
    app: WaypointApp,
    onDismiss: () -> Unit,
    onImport: suspend (name: String, data: ByteArray, passphrase: String, remember: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var fileBytes by remember { mutableStateOf<ByteArray?>(null) }
    var fileName by remember { mutableStateOf<String?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var rememberPw by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }

    val data = fileBytes ?: text.trim().takeIf { it.isNotEmpty() }?.toByteArray()
    val format = remember(data) { data?.let(SshKeys::detectFormat) }
    val encrypted = remember(data) { data?.let(SshKeys::isEncrypted) ?: false }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("导入私钥") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (fileBytes == null) {
                    OutlinedTextField(
                        text, { text = it },
                        label = { Text("粘贴私钥（OpenSSH / PEM / PPK）") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        minLines = 3, maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("文件：$fileName", style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurface)
                }
                Row {
                    TextAction(if (fileBytes == null) "从文件选择…" else "换一个文件…", emphasized = true) {
                        if (StorageAccess.hasAllFilesAccess(context)) picking = true
                        else error = "还没有文件访问权限：先在首页授予「所有文件访问权限」，或者直接把私钥文本粘贴进来"
                    }
                    if (fileBytes != null) {
                        TextAction("改为粘贴") {
                            fileBytes = null
                            fileName = null
                        }
                    }
                }
                if (data != null) {
                    Text(
                        when {
                            format == null -> "没有识别出私钥格式"
                            encrypted -> "识别为 ${format.label} 格式 · 有口令保护"
                            else -> "识别为 ${format.label} 格式 · 没有口令"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (format == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                if (encrypted) {
                    OutlinedTextField(
                        passphrase, { passphrase = it }, label = { Text("这把私钥的口令") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RememberRow(rememberPw) { rememberPw = it }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && data != null && format != null, onClick = {
                val bytes = data ?: return@TextButton
                error = when {
                    name.isBlank() -> "给这把密钥起个名字"
                    encrypted && passphrase.isEmpty() -> "这把私钥有口令保护，请输入口令"
                    else -> null
                }
                if (error != null) return@TextButton
                busy = true
                scope.launch {
                    try {
                        onImport(name.trim(), bytes, if (encrypted) passphrase else "", rememberPw)
                    } catch (e: Exception) {
                        error = e.message ?: e.javaClass.simpleName
                    }
                    busy = false
                }
            }) { Text(if (busy) "导入中…" else "导入") }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("取消") } },
    )

    if (picking) {
        LocalPickerDialog(
            workspace = app.files,
            title = "选择私钥文件",
            confirmLabel = "选这个",
            singleFile = true,
            onDismiss = { picking = false },
        ) { backend, picked ->
            picking = false
            val entry = picked.firstOrNull() ?: return@LocalPickerDialog
            if (entry.size > MAX_KEY_FILE_BYTES) {
                error = "这个文件有 ${entry.size} 字节，不像是私钥"
                return@LocalPickerDialog
            }
            scope.launch {
                try {
                    fileBytes = withContext(Dispatchers.IO) { backend.openRead(entry.path).use { it.readBytes() } }
                    fileName = entry.name
                    if (name.isBlank()) name = PosixPath.baseName(entry.name)
                    error = null
                } catch (e: Exception) {
                    error = "读不了这个文件：${e.message}"
                }
            }
        }
    }
}

private const val MAX_KEY_FILE_BYTES = 64 * 1024L

@Composable
private fun KeyDetailDialog(
    key: SshKeyEntry,
    usedBy: List<String>,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(key.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).inAppTextMenu(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(key.typeLabel + if (key.encrypted) " · 私钥有口令" else " · 私钥没有口令", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Text("指纹", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                SelectionContainer { Text(key.fingerprint, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurface) }
                Text("公钥（追加到服务器 ~/.ssh/authorized_keys）", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                SelectionContainer { Text(key.publicKeyLine, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurface) }
                if (usedBy.isNotEmpty()) {
                    Text("在用它的主机：${usedBy.joinToString("、")}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Row {
                    TextAction("复制公钥", emphasized = true, onClick = onCopy)
                    TextAction("导出私钥", onClick = onExport)
                    TextAction("删除", onClick = onDelete)
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun ExportKeyDialog(
    key: SshKeyEntry,
    canSaveToFile: Boolean,
    downloadDir: String,
    onDismiss: () -> Unit,
    onExport: suspend (toFile: Boolean, exportPassphrase: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    var toFile by remember { mutableStateOf(false) }
    var understood by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("确认导出「${key.name}」") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.selectableGroup()) {
                    for ((file, label) in listOf(false to "复制到剪贴板", true to "保存为文件（$downloadDir）")) {
                        val enabled = !file || canSaveToFile
                        Row(
                            Modifier.fillMaxWidth().selectable(toFile == file, enabled = enabled, role = Role.RadioButton) { toFile = file },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(toFile == file, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
                            Text(
                                label + if (enabled) "" else "\n需要先授予所有文件访问权限",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (key.encrypted) {
                    Text("导出的私钥保持原有的口令加密。", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(
                        passphrase, { passphrase = it },
                        label = { Text("给导出的副本加一道口令（推荐）") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (passphrase.isEmpty()) {
                        Text("不填口令 = 导出明文私钥。", style = MaterialTheme.typography.bodySmall, color = scheme.error)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(understood, role = Role.Checkbox) { understood = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(understood, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    Text("我确认要把这把私钥导出到加密存储之外", style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = understood && !busy, onClick = {
                busy = true
                scope.launch {
                    onExport(toFile, passphrase)
                    busy = false
                }
            }) { Text(if (busy) "导出中…" else "导出", color = if (understood) scheme.error else scheme.onSurfaceVariant) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("取消") } },
    )
}
