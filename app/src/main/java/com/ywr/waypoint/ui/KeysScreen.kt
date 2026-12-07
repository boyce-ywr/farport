package com.ywr.waypoint.ui

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.R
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
        busy = if (enable) tx(R.string.turning_on_the_biometric_lock) else tx(R.string.turning_off_the_biometric_lock)
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                val auth = app.gate.authenticateBlocking(if (enable) tx(R.string.once_on_saved_passwords_and_private) else tx(R.string.turn_off_the_biometric_lock))
                if (!auth.ok) return@withContext tx(R.string.identity_verification_failed) + (auth.message?.let { tx(R.string.colon_detail, it) } ?: "")
                runCatching { app.creds.rewrapAll(protect = enable) }.exceptionOrNull()?.message
            }
            busy = null
            if (error == null) {
                app.settings.biometricLock = enable
                locked = enable
                notice = if (enable) tx(R.string.on_saved_passwords_and_private_keys) else tx(R.string.biometric_lock_turned_off)
            } else {
                notice = error
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextAction(tx(R.string.back), onClick = onBack)
            Spacer(Modifier.weight(1f))
            TextAction(tx(R.string.import_), onClick = { dialog = KeyDialog.Import })
            TextAction(tx(R.string.generate), emphasized = true, onClick = { dialog = KeyDialog.Generate })
        }
        Text(tx(R.string.keys_credentials), style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)

        Surface(shape = RoundedCornerShape(12.dp), color = scheme.surface) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(locked, enabled = busy == null, role = Role.Switch) { setLock(it) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(tx(R.string.biometric_lock), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(
                        tx(R.string.verify_fingerprint_face_or_the_screen),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Switch(checked = locked, onCheckedChange = null, enabled = busy == null)
            }
        }
        busy?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.primary) }
        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }

        SectionTitle(tx(R.string.ssh_keys, app.keys.keys.size))
        if (app.keys.keys.isEmpty()) {
            Text(
                tx(R.string.no_keys_yet_tap_generate_at),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        for (key in app.keys.keys) {
            ListCard(onClick = { dialog = KeyDialog.Detail(key) }) {
                Column(Modifier.weight(1f)) {
                    Text(key.name, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        key.typeLabel + (if (key.encrypted) tx(R.string.suffix_has_passphrase) else "") + " · " + key.fingerprint,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
                TextAction(tx(R.string.copy_public_key)) {
                    copy("ssh public key", key.publicKeyLine)
                    notice = tx(R.string.copied_the_public_key_of_append, key.name)
                }
            }
        }
    }

    /** 把一把新密钥落库：私钥进 CredentialStore，元数据进 keys.json。 */
    suspend fun store(entry: SshKeyEntry, privateKey: ByteArray, rememberPassphrase: CharArray?) {
        app.gate.unlockingAsync(tx(R.string.save_key_to_encrypted_storage)) {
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
                notice = tx(R.string.imported_from_format, imported.sourceFormat.label, name)
                dialog = KeyDialog.Detail(entry)
            },
        )
        is KeyDialog.Detail -> KeyDetailDialog(
            key = d.key,
            usedBy = app.hosts.hosts.filter { it.keyId == d.key.id }.map { it.name.ifBlank { it.host } },
            onCopy = {
                copy("ssh public key", d.key.publicKeyLine)
                notice = tx(R.string.public_key_copied)
            },
            onExport = { dialog = KeyDialog.ExportWarn(d.key) },
            onDelete = { dialog = KeyDialog.Delete(d.key) },
            onDismiss = { dialog = null },
        )
        is KeyDialog.Delete -> {
            val users = app.hosts.hosts.filter { it.keyId == d.key.id }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(tx(R.string.delete_key, d.key.name)) },
                text = {
                    Text(
                        tx(R.string.the_private_key_will_be_permanently) +
                            if (users.isEmpty()) "" else tx(R.string.host_s_still_use_it_they, users.size, users.joinToString(tx(R.string.list_separator)) { it.name.ifBlank { it.host } }),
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
                    }) { Text(tx(R.string.delete), color = scheme.error) }
                },
                dismissButton = { TextButton({ dialog = null }) { Text(tx(R.string.cancel)) } },
            )
        }
        // ── 导出：第一次确认（讲清楚后果） ──
        is KeyDialog.ExportWarn -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(tx(R.string.export_private_key)) },
            text = {
                Text(
                    tx(R.string.the_private_key_is_normally_stored) +
                        tx(R.string.anyone_who_gets_it_can_sign),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = { TextButton({ dialog = KeyDialog.ExportConfirm(d.key) }) { Text(tx(R.string.i_understand_continue)) } },
            dismissButton = { TextButton({ dialog = null }) { Text(tx(R.string.cancel)) } },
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
                            val auth = app.gate.authenticateBlocking(tx(R.string.export_private_key_2, key.name))
                            require(auth.ok) { tx(R.string.identity_verification_failed) + (auth.message?.let { tx(R.string.colon_detail, it) } ?: "") }
                        }
                        var bytes = app.creds.get(key.privateCredId) ?: error(tx(R.string.this_private_key_is_missing_from))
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
                                tx(R.string.exported_to, dir, name)
                            } else {
                                withContext(Dispatchers.Main) { copy("ssh private key", String(bytes, Charsets.UTF_8)) }
                                tx(R.string.private_key_copied_to_the_clipboard)
                            }
                        } finally {
                            bytes.fill(0)
                        }
                    }
                }
                notice = result.getOrElse { tx(R.string.export_failed, it.message) }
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
        title = { Text(tx(R.string.generate_ssh_key)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(tx(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Column(Modifier.selectableGroup()) {
                    for (a in SshKeys.Algorithm.entries) {
                        Row(
                            Modifier.fillMaxWidth().selectable(algorithm == a, role = Role.RadioButton) { algorithm = a },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(algorithm == a, onClick = null, modifier = Modifier.padding(8.dp))
                            Text(
                                a.label + when (a) {
                                    SshKeys.Algorithm.Ed25519 -> tx(R.string.hint_ed25519)
                                    SshKeys.Algorithm.Rsa2048 -> tx(R.string.hint_rsa)
                                    SshKeys.Algorithm.Rsa4096 -> tx(R.string.hint_slow)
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
                    name.isBlank() -> tx(R.string.give_this_key_a_name)
                    passphrase != again -> tx(R.string.the_two_passphrases_don_t_match)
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
            }) { Text(if (busy) tx(R.string.generating) else tx(R.string.generate)) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text(tx(R.string.cancel)) } },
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
        passphrase, onPassphrase, label = { Text(tx(R.string.passphrase_optional_encrypts_the_private_key)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    if (passphrase.isNotEmpty()) {
        OutlinedTextField(
            again, onAgain, label = { Text(tx(R.string.repeat_passphrase)) }, singleLine = true,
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
        Text(tx(R.string.remember_passphrase_kept_in_encrypted_storag), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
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
        title = { Text(tx(R.string.import_private_key)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(tx(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (fileBytes == null) {
                    OutlinedTextField(
                        text, { text = it },
                        label = { Text(tx(R.string.paste_private_key_openssh_pem_ppk)) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        minLines = 3, maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(tx(R.string.file, fileName), style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurface)
                }
                Row {
                    TextAction(if (fileBytes == null) tx(R.string.choose_a_file) else tx(R.string.choose_another_file), emphasized = true) {
                        if (StorageAccess.hasAllFilesAccess(context)) picking = true
                        else error = tx(R.string.no_file_access_yet_grant_all)
                    }
                    if (fileBytes != null) {
                        TextAction(tx(R.string.paste_instead)) {
                            fileBytes = null
                            fileName = null
                        }
                    }
                }
                if (data != null) {
                    Text(
                        when {
                            format == null -> tx(R.string.private_key_format_not_recognised)
                            encrypted -> tx(R.string.recognised_as_passphrase_protected, format.label)
                            else -> tx(R.string.recognised_as_no_passphrase, format.label)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (format == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                if (encrypted) {
                    OutlinedTextField(
                        passphrase, { passphrase = it }, label = { Text(tx(R.string.passphrase_of_this_private_key)) }, singleLine = true,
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
                    name.isBlank() -> tx(R.string.give_this_key_a_name)
                    encrypted && passphrase.isEmpty() -> tx(R.string.this_private_key_is_passphrase_protected)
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
            }) { Text(if (busy) tx(R.string.importing) else tx(R.string.import_)) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text(tx(R.string.cancel)) } },
    )

    if (picking) {
        LocalPickerDialog(
            workspace = app.files,
            title = tx(R.string.choose_a_private_key_file),
            confirmLabel = tx(R.string.use_this),
            singleFile = true,
            onDismiss = { picking = false },
        ) { backend, picked ->
            picking = false
            val entry = picked.firstOrNull() ?: return@LocalPickerDialog
            if (entry.size > MAX_KEY_FILE_BYTES) {
                error = tx(R.string.this_file_is_bytes_it_doesn, entry.size)
                return@LocalPickerDialog
            }
            scope.launch {
                try {
                    fileBytes = withContext(Dispatchers.IO) { backend.openRead(entry.path).use { it.readBytes() } }
                    fileName = entry.name
                    if (name.isBlank()) name = PosixPath.baseName(entry.name)
                    error = null
                } catch (e: Exception) {
                    error = tx(R.string.can_t_read_this_file, e.message)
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
                Text(key.typeLabel + if (key.encrypted) tx(R.string.suffix_key_has_passphrase) else tx(R.string.suffix_key_no_passphrase), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Text(tx(R.string.fingerprint_2), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                SelectionContainer { Text(key.fingerprint, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurface) }
                Text(tx(R.string.public_key_append_to_ssh_authorized), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                SelectionContainer { Text(key.publicKeyLine, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurface) }
                if (usedBy.isNotEmpty()) {
                    Text(tx(R.string.hosts_using_it, usedBy.joinToString(tx(R.string.list_separator))), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Row {
                    TextAction(tx(R.string.copy_public_key), emphasized = true, onClick = onCopy)
                    TextAction(tx(R.string.export_private_key_3), onClick = onExport)
                    TextAction(tx(R.string.delete), onClick = onDelete)
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tx(R.string.close)) } },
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
        title = { Text(tx(R.string.confirm_export_of, key.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.selectableGroup()) {
                    for ((file, label) in listOf(false to tx(R.string.copy_to_clipboard), true to tx(R.string.save_as_file, downloadDir))) {
                        val enabled = !file || canSaveToFile
                        Row(
                            Modifier.fillMaxWidth().selectable(toFile == file, enabled = enabled, role = Role.RadioButton) { toFile = file },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(toFile == file, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
                            Text(
                                label + if (enabled) "" else tx(R.string.all_files_access_must_be_granted),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (key.encrypted) {
                    Text(tx(R.string.the_exported_key_keeps_its_existing), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(
                        passphrase, { passphrase = it },
                        label = { Text(tx(R.string.add_a_passphrase_to_the_exported)) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (passphrase.isEmpty()) {
                        Text(tx(R.string.no_passphrase_the_private_key_is), style = MaterialTheme.typography.bodySmall, color = scheme.error)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(understood, role = Role.Checkbox) { understood = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(understood, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    Text(tx(R.string.i_confirm_exporting_this_private_key), style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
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
            }) { Text(if (busy) tx(R.string.exporting) else tx(R.string.export), color = if (understood) scheme.error else scheme.onSurfaceVariant) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text(tx(R.string.cancel)) } },
    )
}
