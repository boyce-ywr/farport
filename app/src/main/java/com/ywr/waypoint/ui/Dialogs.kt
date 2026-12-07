package com.ywr.waypoint.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.ywr.waypoint.core.ssh.HostKeyDecision
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.session.UiInteraction
import com.ywr.waypoint.ui.theme.MonoFamily

/** 弹出 SSH 后台线程排队等待的决定（主机指纹、密码）。一次只显示队首。 */
@Composable
fun InteractionPrompts(interaction: UiInteraction) {
    when (val p = interaction.prompts.firstOrNull()) {
        is UiInteraction.Prompt.HostKey -> HostKeyDialog(p)
        is UiInteraction.Prompt.Password -> PasswordDialog(p)
        is UiInteraction.Prompt.Credentials -> CredentialsDialog(p)
        is UiInteraction.Prompt.Certificate -> CertificateDialog(p)
        null -> {}
    }
}

@Composable
private fun HostKeyDialog(p: UiInteraction.Prompt.HostKey) {
    val r = p.request
    val changed = r.previousFingerprint != null
    fun done(d: HostKeyDecision) {
        p.result.complete(d)
    }
    AlertDialog(
        onDismissRequest = { done(HostKeyDecision.Reject) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (changed) "⚠ 主机指纹变了" else "首次连接，确认主机指纹") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.target.knownHostsName, fontFamily = MonoFamily, color = MaterialTheme.colorScheme.onSurface)
                if (changed) {
                    Text(
                        "记录里的指纹和这次不一致。可能是服务器重装或换了密钥，也可能有人在中间截获连接。不确定就拒绝。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("原指纹", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(r.previousFingerprint.orEmpty(), fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
                }
                Text("${r.keyType} 指纹", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(r.fingerprint, fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({ done(HostKeyDecision.TrustAndSave) }) { Text(if (changed) "替换并信任" else "信任并记住") }
        },
        dismissButton = {
            Row {
                TextButton({ done(HostKeyDecision.Reject) }) { Text("拒绝") }
                TextButton({ done(HostKeyDecision.TrustOnce) }) { Text("仅本次") }
            }
        },
    )
}

@Composable
private fun PasswordDialog(p: UiInteraction.Prompt.Password) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { p.result.complete(null) },
        title = { Text(p.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.prompt, fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    pw, { pw = it }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton({ p.result.complete(pw.toCharArray()) }) { Text("连接") } },
        dismissButton = { TextButton({ p.result.complete(null) }) { Text("取消") } },
    )
}

@Composable
private fun CredentialsDialog(p: UiInteraction.Prompt.Credentials) {
    var user by remember { mutableStateOf(p.user.orEmpty()) }
    var domain by remember { mutableStateOf(p.domain.orEmpty()) }
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { p.result.complete(null) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(p.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(user, { user = it }, label = { Text("用户名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(domain, { domain = it }, label = { Text("域（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    pw, { pw = it }, label = { Text("密码") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton({ p.result.complete(Triple(user.trim(), domain.trim(), pw.toCharArray())) }) { Text("登录") } },
        dismissButton = { TextButton({ p.result.complete(null) }) { Text("取消") } },
    )
}

@Composable
private fun CertificateDialog(p: UiInteraction.Prompt.Certificate) {
    val changed = p.previous != null
    AlertDialog(
        onDismissRequest = { p.result.complete(false) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (changed) "⚠ ${p.title}变了" else "确认${p.title}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (changed) {
                    Text(
                        "和上次记住的证书不一致。可能是服务器重装或换了证书，也可能有人在中间截获连接。不确定就拒绝。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("原指纹", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(p.previous.orEmpty(), fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
                }
                Text(p.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                Text("指纹", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(p.fingerprint, fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ p.result.complete(true) }) { Text(if (changed) "替换并信任" else "信任并记住") } },
        dismissButton = { TextButton({ p.result.complete(false) }) { Text("拒绝") } },
    )
}

@Composable
fun SettingsDialog(settings: Settings, onRdpComponent: () -> Unit, onDismiss: () -> Unit) {
    var rows by remember { mutableIntStateOf(settings.scrollbackRows) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置") },
        text = {
            Column {
                Text("回滚行数（scrollback，新会话生效）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Settings.SCROLLBACK_CHOICES.forEach { n ->
                    Row(
                        Modifier.fillMaxWidth().selectable(rows == n, role = Role.RadioButton) { rows = n },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(rows == n, onClick = null, modifier = Modifier.padding(10.dp))
                        Text(
                            "%,d 行".format(n) + if (n == 50_000) "（默认）" else "",
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Text(
                    "每行约占 10 字节 × 列数；20 万行在 80 列下约 160 MB 内存。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRdpComponent) { Text("RDP 组件（版本 / 导入覆盖包）…") }
            }
        },
        confirmButton = {
            TextButton({
                settings.scrollbackRows = rows
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}
