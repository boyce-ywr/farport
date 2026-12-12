package com.ywr.farport.ui

import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.R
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
import com.ywr.farport.core.creds.CredentialStore
import com.ywr.farport.core.creds.putString
import com.ywr.farport.core.ssh.HostAddress
import com.ywr.farport.core.ssh.SshKeys
import com.ywr.farport.data.AuthMethod
import com.ywr.farport.data.HostProfile
import com.ywr.farport.data.Protocol
import com.ywr.farport.data.RemoteOptions
import com.ywr.farport.data.WolConfig
import com.ywr.farport.data.jumpCandidates
import com.ywr.farport.data.routeOf
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.ui.shell.openModeLabel
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ywr.farport.core.wol.WakeOnLan
import com.ywr.farport.core.wol.WolTarget
import androidx.compose.material3.Switch
import androidx.compose.foundation.clickable
import com.ywr.farport.data.SshKeyEntry
import com.ywr.farport.session.BiometricGate
import com.ywr.farport.ui.theme.MonoFamily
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
    /** 设置页的「RDP 默认画质」：RDP 连接选「跟随设置」时用它（这里只用来显示当前是哪一档）。 */
    rdpDefaultQuality: String,
    /** 设置里的「打开主机时」：「跟随全局」那一项的副标题显示它。 */
    globalOpenMode: OpenMode,
    gate: BiometricGate,
    /** [connect]：点的是「保存并连接」。 */
    onSave: (HostProfile, connect: Boolean) -> Unit,
    onDelete: (HostProfile) -> Unit,
    onCancel: () -> Unit,
    onManageKeys: () -> Unit,
    /** 新建时预选的类型（从远控页进来就是 VNC / RDP）。 */
    defaultProtocol: Protocol = Protocol.Ssh,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var protocol by remember { mutableStateOf(initial?.protocol ?: defaultProtocol) }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var port by remember { mutableStateOf((initial?.port ?: defaultProtocol.defaultPort).toString()) }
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
    // 「主机」一栏的问题（多行粘贴、夹空格、带端口……），显示在输入框下面；一改输入就清掉
    var hostError by remember { mutableStateOf<HostAddress.Bad?>(null) }
    var busy by remember { mutableStateOf(false) }
    val r0 = initial?.remote ?: RemoteOptions()
    var viaHostId by remember { mutableStateOf(r0.viaHostId) }
    var jumpHostId by remember { mutableStateOf(initial?.jumpHostId) }
    var openMode by remember { mutableStateOf(initial?.openMode ?: OpenMode.FollowGlobal) }
    // 「经由」下拉的候选：已保存的 SSH 主机，排除自己、会成环的、选了会超过 3 台跳板的（规则在 JumpChain）
    val gatewayChoices = jumpCandidates(initial?.id, hosts)
    var quality by remember { mutableStateOf(r0.quality) }
    var domain by remember { mutableStateOf(r0.domain) }
    var resolution by remember { mutableStateOf(r0.width to r0.height) }
    var scale by remember { mutableStateOf(r0.scalePercent) }
    var security by remember { mutableStateOf(r0.security) }
    val w0 = initial?.wol
    // 旧配置（#6）只有 RemoteOptions.mac：作为 MAC 的初值，保存后迁成完整的 wol 配置
    var wolMac by remember { mutableStateOf(w0?.mac ?: r0.mac) }
    var wolBroadcast by remember { mutableStateOf(w0?.broadcast.orEmpty()) }
    var wolPort by remember { mutableStateOf(w0?.port?.takeIf { it != WolTarget.DEFAULT_PORT }?.toString().orEmpty()) }
    var wolViaSsh by remember { mutableStateOf(w0?.viaSsh ?: false) }
    var wolRelay by remember { mutableStateOf(w0?.relayHostId) }
    val badMac = tx(R.string.wol_bad_mac)
    val badBroadcast = tx(R.string.wol_bad_broadcast)
    val badPort = tx(R.string.wol_bad_port)
    val needRelay = tx(R.string.wol_need_relay)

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

    fun save(connect: Boolean = false) {
        val p = port.toIntOrNull()
        val needUser = protocol == Protocol.Ssh
        if (host.isBlank() || (needUser && user.isBlank()) || p == null || p !in 1..65535) {
            errorText = if (needUser) tx(R.string.host_username_and_port_1_65535) else tx(R.string.host_and_port_1_65535_are)
            return
        }
        // 一台主机只存一个规范化后的地址：多行 / 夹空格 / 带端口的值不让存（存进去连接时会被 MINA 拒成看不懂的英文）
        val address = when (val a = HostAddress.parse(host)) {
            is HostAddress.Ok -> a.host
            is HostAddress.Bad -> {
                hostError = a
                errorText = a.message
                return
            }
        }
        // 远程开机：MAC 留空 = 不用；其余字段空着用缺省值（255.255.255.255:9）
        val wol = if (wolMac.isBlank()) null else {
            val wp = wolPort.trim().ifEmpty { WolTarget.DEFAULT_PORT.toString() }.toIntOrNull()
            val macBytes = WakeOnLan.parseMac(wolMac)
            when {
                macBytes == null -> { errorText = badMac; return }
                wolBroadcast.isNotBlank() && !WakeOnLan.isIpv4(wolBroadcast.trim()) -> { errorText = badBroadcast; return }
                wp == null || wp !in 1..65535 -> { errorText = badPort; return }
                wolViaSsh && wolRelay == null && (if (protocol == Protocol.Ssh) jumpHostId else viaHostId) == null -> { errorText = needRelay; return }
            }
            WolConfig(
                mac = WakeOnLan.formatMac(macBytes), broadcast = wolBroadcast.trim(), port = wp,
                viaSsh = wolViaSsh, relayHostId = wolRelay.takeIf { wolViaSsh },
            )
        }
        val profile = (initial ?: HostProfile(name = "", host = "", username = "")).copy(
            name = name.trim(), host = address, port = p, username = user.trim(), auth = auth, protocol = protocol,
            keyId = keyId.takeIf { protocol == Protocol.Ssh && auth == AuthMethod.PublicKey },
            remote = if (protocol == Protocol.Ssh) RemoteOptions() else RemoteOptions(
                viaHostId = viaHostId?.takeIf { id -> hosts.any { it.id == id && it.protocol == Protocol.Ssh } },
                // RDP：没明确选过高 / 低就存空串 = 跟随设置页的默认画质
                quality = if (protocol == Protocol.Rdp) quality.takeIf { it in RemoteOptions.QUALITIES }.orEmpty() else r0.copy(quality = quality).effectiveQuality(protocol),
                domain = domain.trim(), width = resolution.first, height = resolution.second,
                scalePercent = scale, security = security,
                // #6 的 RemoteOptions.mac 与远程开机配置保持一致（旧版本只认它）；完整配置在 [HostProfile.wol]
                mac = wol?.mac.orEmpty(),
            ),
            wol = wol,
            jumpHostId = jumpHostId.takeIf { protocol == Protocol.Ssh },
            openMode = if (protocol == Protocol.Ssh) openMode else OpenMode.FollowGlobal,
        )
        // 跳板链 / 隧道主机的链有问题（被删、成环、超过 3 台）就不让存
        runCatching { routeOf(profile, hosts) }.exceptionOrNull()?.let {
            errorText = it.message
            return
        }
        if (protocol != Protocol.Ssh) {
            if (password.isEmpty()) {
                onSave(profile, connect)
                return
            }
            busy = true
            scope.launch {
                val err = runCatching {
                    gate.unlockingAsync(tx(R.string.save_credentials_to_encrypted_storage)) { creds.putString(profile.passwordCredId, password) }
                }.exceptionOrNull()?.message
                busy = false
                if (err != null) errorText = err else onSave(profile, connect)
            }
            return
        }
        busy = true
        scope.launch {
            val err = runCatching {
                gate.unlockingAsync(tx(R.string.save_credentials_to_encrypted_storage)) {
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
                                throw IllegalStateException(tx(R.string.pick_a_key_from_the_key))
                            }
                        }
                    }
                }
            }.exceptionOrNull()?.message
            busy = false
            if (err != null) errorText = err else onSave(profile, connect)
        }
    }

    Column(Modifier.fillMaxSize()) {
    // 顶栏不随表单滚动：「保存并连接」一直够得着（新建连接 3 步：新建 → 填主机 / 密码 → 保存并连接）
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction(tx(R.string.back), onClick = onCancel)
        Spacer(Modifier.weight(1f))
        if (initial != null) TextAction(tx(R.string.delete)) { onDelete(initial) }
        TextAction(if (busy) tx(R.string.saving) else tx(R.string.save)) { if (!busy) save() }
        TextAction(tx(R.string.save_and_connect), emphasized = true) { if (!busy) save(connect = true) }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(if (initial == null) tx(R.string.title_new_connection) else tx(R.string.edit_connection), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)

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

        OutlinedTextField(name, { name = it }, label = { Text(tx(R.string.name_optional)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                host,
                {
                    host = it
                    if (hostError != null) {
                        hostError = null
                        errorText = null
                    }
                },
                label = { Text(tx(R.string.host)) }, singleLine = true, isError = hostError != null,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                port, { port = it.filter(Char::isDigit).take(5) }, label = { Text(tx(R.string.port)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(96.dp),
            )
        }
        hostError?.let { bad ->
            Text(bad.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            // 多行粘贴：一键只留第一行（其余地址请另建主机）
            if (bad is HostAddress.MultiLine) {
                TextAction(tx(R.string.host_keep_first_line), emphasized = true) {
                    host = bad.lines.first()
                    hostError = null
                    errorText = null
                }
            }
        }
        OutlinedTextField(
            user, { user = it },
            label = {
                Text(
                    when (protocol) {
                        Protocol.Ssh -> tx(R.string.username)
                        Protocol.Vnc -> tx(R.string.macos_username_only_for_screen_sharing)
                        Protocol.Rdp -> tx(R.string.username_optional_asked_when_connecting)
                    },
                )
            },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        if (protocol != Protocol.Ssh) {
            if (protocol == Protocol.Rdp) {
                OutlinedTextField(domain, { domain = it }, label = { Text(tx(R.string.domain_optional)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(
                password, { password = it },
                label = { Text(if (hasSavedPassword) tx(R.string.password_saved_leave_empty_to_keep) else tx(R.string.password_leave_empty_to_be_asked)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            GatewayPicker(
                title = tx(R.string.route), choices = gatewayChoices, hosts = hosts,
                selected = viaHostId, onPick = { viaHostId = it },
            )
            RoutePreview(
                draft = (initial ?: HostProfile(name = "", host = "", username = "")).copy(
                    host = host.trim(), protocol = protocol, remote = r0.copy(viaHostId = viaHostId),
                ),
                hosts = hosts,
            )
            RemoteOptionsEditor(
                protocol = protocol,
                viaHostId = viaHostId,
                quality = if (protocol == Protocol.Rdp) quality.takeIf { it in RemoteOptions.QUALITIES }.orEmpty() else RemoteOptions(quality = quality).effectiveQuality(protocol),
                onQuality = { quality = it },
                rdpDefaultQuality = rdpDefaultQuality,
                resolution = resolution, onResolution = { resolution = it },
                scale = scale, onScale = { scale = it },
                security = security, onSecurity = { security = it },
            )
        }

        if (protocol == Protocol.Ssh) {
            GatewayPicker(
                title = tx(R.string.jump_via_label), choices = gatewayChoices, hosts = hosts,
                selected = jumpHostId, onPick = { jumpHostId = it },
            )
            RoutePreview(
                draft = (initial ?: HostProfile(name = "", host = "", username = "")).copy(
                    host = host.trim(), protocol = Protocol.Ssh, jumpHostId = jumpHostId,
                ),
                hosts = hosts,
            )
            if (jumpHostId != null) {
                Text(tx(R.string.jump_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OpenModePicker(openMode, globalOpenMode) { openMode = it }
            Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                for ((method, label) in listOf(AuthMethod.Password to tx(R.string.password), AuthMethod.PublicKey to tx(R.string.public_key))) {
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
                    label = { Text(if (hasSavedPassword) tx(R.string.password_saved_leave_empty_to_keep) else tx(R.string.password_leave_empty_to_be_asked)) },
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
                    TextAction((if (keyId == null) "● " else "○ ") + tx(R.string.per_host_key), emphasized = keyId == null) { keyId = null }
                    TextAction(tx(R.string.key_store), onClick = onManageKeys)
                }
                val chosen = keys.firstOrNull { it.id == keyId }
                if (chosen != null) {
                    PublicKeyCard(
                        chosen.publicKeyLine,
                        chosen.typeLabel + (if (chosen.encrypted) tx(R.string.suffix_has_passphrase) else "") + " · " + chosen.fingerprint,
                    ) {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ssh public key", chosen.publicKeyLine))
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextAction(tx(R.string.generate_ed25519_key), emphasized = true) {
                            scope.launch {
                                val g = withContext(Dispatchers.Default) { SshKeys.generateEd25519("waypoint@${user.ifBlank { "android" }}") }
                                generatedKey = g.privateKeyOpenSsh
                                keyText = ""
                                passphrase = ""
                                publicLine = g.publicKeyLine
                                fingerprint = g.fingerprint
                            }
                        }
                        if (generatedKey != null) Text(tx(R.string.generated_takes_effect_after_saving), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedTextField(
                        keyText, { keyText = it; generatedKey = null },
                        label = { Text(tx(R.string.or_paste_a_private_key_openssh)) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        minLines = 3, maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        passphrase, { passphrase = it }, label = { Text(tx(R.string.key_passphrase_leave_empty_if_none)) }, singleLine = true,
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
        WolEditor(
            mac = wolMac, onMac = { wolMac = it },
            broadcast = wolBroadcast, onBroadcast = { wolBroadcast = it },
            port = wolPort, onPort = { wolPort = it.filter(Char::isDigit).take(5) },
            viaSsh = wolViaSsh, onViaSsh = { wolViaSsh = it },
            relay = wolRelay, onRelay = { wolRelay = it },
            sshHosts = hosts.filter { it.protocol == Protocol.Ssh && it.id != initial?.id },
            hasTunnel = (if (protocol == Protocol.Ssh) jumpHostId else viaHostId) != null,
        )
        errorText?.let { Selectable { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }
    }
    }
}

/** 远程开机设置（所有协议都有：SSH 主机也常常需要先唤醒）。 */
@Composable
private fun WolEditor(
    mac: String, onMac: (String) -> Unit,
    broadcast: String, onBroadcast: (String) -> Unit,
    port: String, onPort: (String) -> Unit,
    viaSsh: Boolean, onViaSsh: (Boolean) -> Unit,
    relay: String?, onRelay: (String?) -> Unit,
    sshHosts: List<HostProfile>,
    hasTunnel: Boolean,
) {
    Text(tx(R.string.wol_section), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
        mac, { onMac(it.take(17)) }, label = { Text(tx(R.string.wol_mac)) }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
        modifier = Modifier.fillMaxWidth(),
    )
    if (mac.isBlank()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            broadcast, onBroadcast, label = { Text(tx(R.string.wol_broadcast)) }, singleLine = true,
            placeholder = { Text(WolTarget.DEFAULT_BROADCAST) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            port, onPort, label = { Text(tx(R.string.wol_port)) }, singleLine = true,
            placeholder = { Text(WolTarget.DEFAULT_PORT.toString()) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(120.dp),
        )
    }
    Row(Modifier.fillMaxWidth().clickable { onViaSsh(!viaSsh) }, verticalAlignment = Alignment.CenterVertically) {
        Text(tx(R.string.wol_via_ssh), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
        Switch(viaSsh, onViaSsh)
    }
    if (viaSsh) {
        Text(tx(R.string.wol_relay), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            if (hasTunnel) {
                TextAction((if (relay == null) "● " else "○ ") + tx(R.string.wol_relay_tunnel), emphasized = relay == null) { onRelay(null) }
            }
            for (h in sshHosts) {
                TextAction((if (relay == h.id) "● " else "○ ") + h.name.ifBlank { h.host }, emphasized = relay == h.id) { onRelay(h.id) }
            }
        }
    }
    Text(tx(R.string.wol_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RemoteOptionsEditor(
    protocol: Protocol,
    viaHostId: String?,
    quality: String, onQuality: (String) -> Unit,
    rdpDefaultQuality: String,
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
    if (viaHostId != null) {
        Text(
            tx(R.string.enter_the_host_address_as_seen),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (protocol == Protocol.Vnc) {
        Choices(
            tx(R.string.quality_start_vnc),
            listOf("Low" to tx(R.string.quality_low), "Medium" to tx(R.string.quality_medium), "High" to tx(R.string.quality_high_default), "Ultra" to tx(R.string.quality_ultra_lossless)),
            quality, onQuality,
        )
    } else {
        val followed = if (rdpDefaultQuality == "High") tx(R.string.quality_high) else tx(R.string.quality_low)
        Choices(
            tx(R.string.quality_start_rdp),
            listOf(
                "" to tx(R.string.quality_follow_settings, followed),
                "Low" to tx(R.string.low_16_bit_colour_default),
                "Medium" to tx(R.string.quality_rdp_medium),
                "High" to tx(R.string.high_32_bit_colour_graphics_pipeline),
                "Ultra" to tx(R.string.quality_rdp_ultra),
            ),
            quality, onQuality,
        )
        if (quality == "High" || quality == "Ultra" || (quality.isEmpty() && rdpDefaultQuality == "High")) {
            Text(
                tx(R.string.high_quality_gives_a_higher_frame),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
        Choices(
            tx(R.string.resolution),
            listOf(0 to 0 to tx(R.string.resolution_match_screen), 1920 to 1080 to "1920×1080", 2560 to 1440 to "2560×1440", 3840 to 2160 to "3840×2160", 1600 to 900 to "1600×900", 1280 to 720 to "1280×720"),
            resolution, onResolution,
        )
        Choices(tx(R.string.remote_scaling_windows_display_scale), listOf(100 to "100%", 125 to "125%", 150 to "150%", 200 to "200%"), scale, onScale)
        Choices(tx(R.string.security_layer), listOf("Auto" to tx(R.string.auto), "Nla" to "NLA", "Tls" to "TLS", "Rdp" to "RDP"), security, onSecurity)
    }
}

/**
 * 「经由哪台主机」下拉：直连 + [choices]（已保存的 SSH 主机里能选的那些）。当前选中的如果已经不在候选里
 * （被删 / 会成环），照样显示它的名字，由 [RoutePreview] 说明哪里不对。
 */
@Composable
private fun GatewayPicker(
    title: String,
    choices: List<HostProfile>,
    hosts: List<HostProfile>,
    selected: String?,
    onPick: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val current = selected?.let { id -> hosts.firstOrNull { it.id == id }?.displayName ?: tx(R.string.jump_host_missing_short) }
    val shown = current ?: tx(R.string.direct)
    Box {
        OutlinedTextField(
            shown, {}, readOnly = true, singleLine = true,
            label = { Text(title) },
            trailingIcon = { Text("▾", color = scheme.onSurfaceVariant) },
            modifier = Modifier.fillMaxWidth(),
        )
        // 只读输入框自己会吃掉点击：盖一层透明的点击区域来开菜单
        Box(
            Modifier
                .matchParentSize()
                .clickable(onClickLabel = tx(R.string.a11y_pick_gateway)) { open = true }
                .semantics { contentDescription = "$title: $shown" },
        )
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem({ Text(tx(R.string.direct)) }, onClick = { open = false; onPick(null) })
            for (h in choices) {
                DropdownMenuItem(
                    {
                        Column {
                            Text(h.displayName, color = scheme.onSurface)
                            Text(h.address, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurfaceVariant)
                        }
                    },
                    onClick = { open = false; onPick(h.id) },
                )
            }
            if (choices.isEmpty()) {
                DropdownMenuItem({ Text(tx(R.string.jump_no_candidates), color = scheme.onSurfaceVariant) }, onClick = { open = false }, enabled = false)
            }
        }
    }
}

/**
 * 「打开方式」下拉：跟随全局（副标题「跟随全局 = 当前 <值>」）/ 普通 shell / tmux / herdr。
 * 选 tmux / herdr 时点主机先列会话：上次的还在或只有一个直接进，多个让选，没有就问要不要新建。
 */
@Composable
private fun OpenModePicker(selected: OpenMode, global: OpenMode, onPick: (OpenMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val title = tx(R.string.host_open_mode)
    val shown = openModeLabel(selected, global)
    Column {
        Box {
            OutlinedTextField(
                shown, {}, readOnly = true, singleLine = true,
                label = { Text(title) },
                trailingIcon = { Text("▾", color = scheme.onSurfaceVariant) },
                modifier = Modifier.fillMaxWidth(),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .clickable(onClickLabel = tx(R.string.a11y_pick_open_mode)) { open = true }
                    .semantics { contentDescription = "$title: $shown" },
            )
            DropdownMenu(open, onDismissRequest = { open = false }) {
                for (m in OpenMode.entries) {
                    DropdownMenuItem(
                        {
                            Column {
                                Text(openModeLabel(m, global, short = true), color = if (m == selected) scheme.primary else scheme.onSurface)
                                val sub = when (m) {
                                    OpenMode.FollowGlobal -> tx(R.string.open_mode_follow_current, openModeLabel(global, global))
                                    OpenMode.Shell -> tx(R.string.open_mode_shell_detail)
                                    OpenMode.Tmux, OpenMode.Herdr -> tx(R.string.open_mode_mux_detail, m.id)
                                }
                                Text(sub, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                        },
                        onClick = { open = false; onPick(m) },
                    )
                }
            }
        }
        Text(
            tx(R.string.host_open_mode_detail),
            Modifier.padding(start = 4.dp, top = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/** 链路预览：`本机 → A → B → 目标`；直连不显示。链有问题（被删 / 成环 / 超长）就显示原因。 */
@Composable
private fun RoutePreview(draft: HostProfile, hosts: List<HostProfile>) {
    if (draft.gatewayHostId == null) return
    val route = runCatching { routeOf(draft, hosts) }
    val scheme = MaterialTheme.colorScheme
    route.onSuccess { chain ->
        Text(
            routeText(chain, draft.host.ifBlank { tx(R.string.route_target) }),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
            color = scheme.primary,
        )
    }.onFailure {
        Text(it.message ?: tx(R.string.jump_badge_broken), style = MaterialTheme.typography.bodySmall, color = scheme.error)
    }
}

@Composable
private fun PublicKeyCard(line: String, detail: String?, onCopy: () -> Unit) {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(tx(R.string.public_key_append_to_ssh_authorized), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            // 公钥和下面的类型 · 指纹都能长按选中（核对指纹时常要抄）
            Selectable {
                Column {
                    Text(line, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurface)
                    detail?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            TextAction(tx(R.string.copy_public_key), emphasized = true, onClick = onCopy)
        }
    }
}
