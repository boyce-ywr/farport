package com.ywr.waypoint.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.horizontalScroll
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
import com.ywr.waypoint.data.Protocol
import com.ywr.waypoint.data.RemoteOptions
import com.ywr.waypoint.data.SshKeyEntry
import com.ywr.waypoint.session.BiometricGate
import com.ywr.waypoint.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 新建/编辑连接。秘密（密码、私钥、私钥口令）只经过内存进 CredentialStore，不进 hosts.json。
 * 密码留空 = 不保存，连接时再问。
 *
 * 公钥认证有两种来源：从**密钥库**里选一把（多台主机可以共用），或者给这台主机单独生成/粘贴一把（M1 的做法）。
 * VNC / RDP（M3）：密码同样进 CredentialStore；可以选一台已保存的 SSH 主机做隧道（端口转发进内网）。
 */
@Composable
fun HostEditorScreen(
    initial: HostProfile?,
    creds: CredentialStore,
    keys: List<SshKeyEntry>,
    /** 所有已保存的主机：VNC / RDP 的「经 SSH 隧道」从里面选。 */
    hosts: List<HostProfile>,
    gate: BiometricGate,
    onSave: (HostProfile) -> Unit,
    onDelete: (HostProfile) -> Unit,
    onCancel: () -> Unit,
    onManageKeys: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var protocol by remember { mutableStateOf(initial?.protocol ?: Protocol.Ssh) }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var port by remember { mutableStateOf((initial?.port ?: 22).toString()) }
    var user by remember { mutableStateOf(initial?.username.orEmpty()) }
    var auth by remember { mutableStateOf(initial?.auth ?: AuthMethod.Password) }
    var keyId by remember { mutableStateOf(initial?.keyId?.takeIf { id -> keys.any { it.id == id } }) }
    var password by remember { mutableStateOf("") }
    var hasSavedPassword by remember { mutableStateOf(false) }
    var keyText by remember { mutableStateOf("") }
    var generatedKey by remember { mutableStateOf<ByteArray?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var publicLine by remember { mutableStateOf<String?>(null) }
    var fingerprint by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val r0 = initial?.remote ?: RemoteOptions()
    var viaHostId by remember { mutableStateOf(r0.viaHostId) }
    var quality by remember { mutableStateOf(r0.quality) }
    var domain by remember { mutableStateOf(r0.domain) }
    var resolution by remember { mutableStateOf(r0.width to r0.height) }
    var scale by remember { mutableStateOf(r0.scalePercent) }
    var security by remember { mutableStateOf(r0.security) }

    LaunchedEffect(initial?.id) {
        val h = initial ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            hasSavedPassword = creds.contains(h.passwordCredId)
            if (h.protocol != Protocol.Ssh) return@withContext
            if (h.keyId != null || !creds.contains(h.keyCredId)) return@withContext
            // 这台主机自带的私钥：解出来只为了显示公钥。凭据上着锁就不强行弹验证，留到连接时再说。
            runCatching {
                val key = creds.get(h.keyCredId) ?: return@runCatching
                try {
                    val kp = SshKeys.parsePrivateKey(key, creds.get(h.keyPassphraseCredId)?.let { String(it).toCharArray() })
                    publicLine = SshKeys.publicKeyLine(kp, "waypoint")
                    fingerprint = SshKeys.fingerprint(kp)
                } finally {
                    key.fill(0)
                }
            }
        }
    }

    fun save() {
        val p = port.toIntOrNull()
        val needUser = protocol == Protocol.Ssh
        if (host.isBlank() || (needUser && user.isBlank()) || p == null || p !in 1..65535) {
            errorText = if (needUser) "主机、用户名、端口（1-65535）必填" else "主机、端口（1-65535）必填"
            return
        }
        val profile = (initial ?: HostProfile(name = "", host = "", username = "")).copy(
            name = name.trim(), host = host.trim(), port = p, username = user.trim(), auth = auth, protocol = protocol,
            keyId = keyId.takeIf { protocol == Protocol.Ssh && auth == AuthMethod.PublicKey },
            remote = if (protocol == Protocol.Ssh) RemoteOptions() else RemoteOptions(
                viaHostId = viaHostId?.takeIf { id -> hosts.any { it.id == id && it.protocol == Protocol.Ssh } },
                quality = r0.copy(quality = quality).effectiveQuality(protocol), domain = domain.trim(), width = resolution.first, height = resolution.second,
                scalePercent = scale, security = security,
            ),
        )
        if (protocol != Protocol.Ssh) {
            if (password.isEmpty()) {
                onSave(profile)
                return
            }
            busy = true
            scope.launch {
                val err = runCatching {
                    gate.unlockingAsync("保存凭据到加密存储") { creds.putString(profile.passwordCredId, password) }
                }.exceptionOrNull()?.message
                busy = false
                if (err != null) errorText = err else onSave(profile)
            }
            return
        }
        busy = true
        scope.launch {
            val err = runCatching {
                gate.unlockingAsync("保存凭据到加密存储") {
                    when (auth) {
                        AuthMethod.Password -> if (password.isNotEmpty()) creds.putString(profile.passwordCredId, password)
                        AuthMethod.PublicKey -> if (profile.keyId == null) {
                            val newKey = generatedKey ?: keyText.trim().takeIf { it.isNotEmpty() }?.toByteArray()
                            if (newKey != null) {
                                // 先校验能解析（含口令），再落库
                                SshKeys.parsePrivateKey(newKey, passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
                                creds.put(profile.keyCredId, newKey)
                                if (passphrase.isNotEmpty()) creds.putString(profile.keyPassphraseCredId, passphrase)
                                else creds.delete(profile.keyPassphraseCredId)
                            } else if (!creds.contains(profile.keyCredId)) {
                                throw IllegalStateException("请从密钥库选一把密钥，或者生成/粘贴一把私钥")
                            }
                        }
                    }
                }
            }.exceptionOrNull()?.message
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
        Text(if (initial == null) "新建连接" else "编辑连接", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)

        Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            for (p in Protocol.entries) {
                Row(
                    Modifier
                        .selectable(protocol == p, role = Role.RadioButton) {
                            // 端口还是旧协议的默认值时，跟着换成新协议的默认端口
                            if (port == protocol.defaultPort.toString() || port.isBlank()) port = p.defaultPort.toString()
                            protocol = p
                        }
                        .padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(protocol == p, onClick = null, modifier = Modifier.padding(10.dp))
                    Text(p.label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }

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
        OutlinedTextField(
            user, { user = it },
            label = {
                Text(
                    when (protocol) {
                        Protocol.Ssh -> "用户名"
                        Protocol.Vnc -> "macOS 用户名（屏幕共享 / ARD 才需要，可选）"
                        Protocol.Rdp -> "用户名（可选，连接时再问）"
                    },
                )
            },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        if (protocol != Protocol.Ssh) {
            if (protocol == Protocol.Rdp) {
                OutlinedTextField(domain, { domain = it }, label = { Text("域（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(
                password, { password = it },
                label = { Text(if (hasSavedPassword) "密码（已保存，留空不改）" else "密码（留空则每次连接时询问）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            RemoteOptionsEditor(
                protocol = protocol,
                sshHosts = hosts.filter { it.protocol == Protocol.Ssh && it.id != initial?.id },
                viaHostId = viaHostId, onVia = { viaHostId = it },
                quality = RemoteOptions(quality = quality).effectiveQuality(protocol), onQuality = { quality = it },
                resolution = resolution, onResolution = { resolution = it },
                scale = scale, onScale = { scale = it },
                security = security, onSecurity = { security = it },
            )
        }

        if (protocol == Protocol.Ssh) {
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
                // ── 密钥来源：密钥库里的某一把，或这台主机单独的 ──
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    for (k in keys) {
                        TextAction((if (keyId == k.id) "● " else "○ ") + k.name, emphasized = keyId == k.id) { keyId = k.id }
                    }
                    TextAction((if (keyId == null) "● " else "○ ") + "单独配置", emphasized = keyId == null) { keyId = null }
                    TextAction("密钥库…", onClick = onManageKeys)
                }
                val chosen = keys.firstOrNull { it.id == keyId }
                if (chosen != null) {
                    PublicKeyCard(
                        chosen.publicKeyLine,
                        chosen.typeLabel + (if (chosen.encrypted) " · 有口令" else "") + " · " + chosen.fingerprint,
                    ) {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ssh public key", chosen.publicKeyLine))
                    }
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
                        PublicKeyCard(line, fingerprint) {
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ssh public key", line))
                        }
                    }
                }
            }
        }
        errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun RemoteOptionsEditor(
    protocol: Protocol,
    sshHosts: List<HostProfile>,
    viaHostId: String?, onVia: (String?) -> Unit,
    quality: String, onQuality: (String) -> Unit,
    resolution: Pair<Int, Int>, onResolution: (Pair<Int, Int>) -> Unit,
    scale: Int, onScale: (Int) -> Unit,
    security: String, onSecurity: (String) -> Unit,
) {
    @Composable
    fun <T> Choices(title: String, options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            for ((v, label) in options) TextAction((if (v == selected) "● " else "○ ") + label, emphasized = v == selected) { onPick(v) }
        }
    }
    Choices(
        "连接方式",
        listOf<Pair<String?, String>>(null to "直连") + sshHosts.map { it.id to "经 SSH · " + it.name.ifBlank { it.host } },
        viaHostId, onVia,
    )
    if (viaHostId != null) {
        Text(
            "主机地址按 SSH 主机那一侧来填（例如内网 IP 或 localhost）。隧道与这台 SSH 主机上的终端、文件管理共用一条连接。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (protocol == Protocol.Vnc) {
        Choices("画质", listOf("Lossless" to "无损", "High" to "高", "Medium" to "中", "Low" to "低"), quality, onQuality)
    } else {
        Choices("画质", listOf("Low" to "低（16 位色，默认）", "High" to "高（32 位色 + 图形管线）"), quality, onQuality)
        if (quality == "High") {
            Text(
                "高画质帧率更高，但 1080p 时内存峰值约 330 MB（低画质约 220 MB），流量也大一倍。手机内存紧张时会被系统回收，建议只在需要看清细节时用。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
        Choices(
            "分辨率",
            listOf(0 to 0 to "跟随屏幕", 1920 to 1080 to "1920×1080", 2560 to 1440 to "2560×1440", 1600 to 900 to "1600×900", 1280 to 720 to "1280×720"),
            resolution, onResolution,
        )
        Choices("远端缩放（Windows 显示缩放）", listOf(100 to "100%", 125 to "125%", 150 to "150%", 200 to "200%"), scale, onScale)
        Choices("安全层", listOf("Auto" to "自动", "Nla" to "NLA", "Tls" to "TLS", "Rdp" to "RDP"), security, onSecurity)
    }
}

@Composable
private fun PublicKeyCard(line: String, detail: String?, onCopy: () -> Unit) {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("公钥（追加到服务器 ~/.ssh/authorized_keys）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                Text(line, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurface)
            }
            detail?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextAction("复制公钥", emphasized = true, onClick = onCopy)
        }
    }
}
