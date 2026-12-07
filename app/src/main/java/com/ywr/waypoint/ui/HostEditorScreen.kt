package com.ywr.waypoint.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.creds.CredentialStore
import com.ywr.waypoint.core.creds.putString
import com.ywr.waypoint.core.ssh.SshKeys
import com.ywr.waypoint.data.AuthMethod
import com.ywr.waypoint.data.HostProfile
import com.ywr.waypoint.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 新建/编辑 SSH 主机。秘密（密码、私钥、私钥口令）只经过内存进 CredentialStore，不进 hosts.json。
 * 密码留空 = 不保存，连接时再问。
 */
@Composable
fun HostEditorScreen(
    initial: HostProfile?,
    creds: CredentialStore,
    onSave: (HostProfile) -> Unit,
    onDelete: (HostProfile) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var port by remember { mutableStateOf((initial?.port ?: 22).toString()) }
    var user by remember { mutableStateOf(initial?.username.orEmpty()) }
    var auth by remember { mutableStateOf(initial?.auth ?: AuthMethod.Password) }
    var password by remember { mutableStateOf("") }
    var hasSavedPassword by remember { mutableStateOf(false) }
    var keyText by remember { mutableStateOf("") }
    var generatedKey by remember { mutableStateOf<ByteArray?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var publicLine by remember { mutableStateOf<String?>(null) }
    var fingerprint by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(initial?.id) {
        val h = initial ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            hasSavedPassword = creds.contains(h.passwordCredId)
            val key = creds.get(h.keyCredId) ?: return@withContext
            runCatching {
                val kp = SshKeys.parsePrivateKey(key, creds.get(h.keyPassphraseCredId)?.let { String(it).toCharArray() })
                publicLine = SshKeys.publicKeyLine(kp, "waypoint")
                fingerprint = SshKeys.fingerprint(kp)
            }
            key.fill(0)
        }
    }

    fun save() {
        val p = port.toIntOrNull()
        if (host.isBlank() || user.isBlank() || p == null || p !in 1..65535) {
            errorText = "主机、用户名、端口（1-65535）必填"
            return
        }
        val profile = (initial ?: HostProfile(name = "", host = "", username = ""))
            .copy(name = name.trim(), host = host.trim(), port = p, username = user.trim(), auth = auth)
        busy = true
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    when (auth) {
                        AuthMethod.Password -> if (password.isNotEmpty()) creds.putString(profile.passwordCredId, password)
                        AuthMethod.PublicKey -> {
                            val newKey = generatedKey ?: keyText.trim().takeIf { it.isNotEmpty() }?.toByteArray()
                            if (newKey != null) {
                                // 先校验能解析（含口令），再落库
                                SshKeys.parsePrivateKey(newKey, passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
                                creds.put(profile.keyCredId, newKey)
                                if (passphrase.isNotEmpty()) creds.putString(profile.keyPassphraseCredId, passphrase)
                                else creds.delete(profile.keyPassphraseCredId)
                            } else if (!creds.contains(profile.keyCredId)) {
                                throw IllegalStateException("请生成或粘贴一把私钥")
                            }
                        }
                    }
                }.exceptionOrNull()?.message
            }
            busy = false
            if (err != null) errorText = err else onSave(profile)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextAction("‹ 返回", onClick = onCancel)
            Spacer(Modifier.weight(1f))
            if (initial != null) TextAction("删除") { onDelete(initial) }
            TextAction(if (busy) "保存中…" else "保存", emphasized = true) { if (!busy) save() }
        }
        Text(if (initial == null) "新建 SSH 主机" else "编辑主机", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)

        OutlinedTextField(name, { name = it }, label = { Text("名称（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                host, { host = it }, label = { Text("主机") }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("端口") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(96.dp),
            )
        }
        OutlinedTextField(user, { user = it }, label = { Text("用户名") }, singleLine = true, modifier = Modifier.fillMaxWidth())

        Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            for ((method, label) in listOf(AuthMethod.Password to "密码", AuthMethod.PublicKey to "公钥")) {
                Row(
                    Modifier
                        .selectable(auth == method, role = Role.RadioButton) { auth = method }
                        .padding(end = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(auth == method, onClick = null, modifier = Modifier.padding(12.dp))
                    Text(label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }

        if (auth == AuthMethod.Password) {
            OutlinedTextField(
                password, { password = it },
                label = { Text(if (hasSavedPassword) "密码（已保存，留空不改）" else "密码（留空则每次连接时询问）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextAction("生成 ed25519 密钥", emphasized = true) {
                    scope.launch {
                        val g = withContext(Dispatchers.Default) { SshKeys.generateEd25519("waypoint@${user.ifBlank { "android" }}") }
                        generatedKey = g.privateKeyOpenSsh
                        keyText = ""
                        passphrase = ""
                        publicLine = g.publicKeyLine
                        fingerprint = g.fingerprint
                    }
                }
                if (generatedKey != null) Text("已生成，保存后生效", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(
                keyText, { keyText = it; generatedKey = null },
                label = { Text("或粘贴私钥（OpenSSH / PEM）") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                minLines = 3, maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                passphrase, { passphrase = it }, label = { Text("私钥口令（没有就留空）") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            publicLine?.let { line ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text("公钥（追加到服务器 ~/.ssh/authorized_keys）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        SelectionContainer {
                            Text(line, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurface)
                        }
                        fingerprint?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextAction("复制公钥", emphasized = true) {
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ssh public key", line))
                        }
                    }
                }
            }
        }
        errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
}
