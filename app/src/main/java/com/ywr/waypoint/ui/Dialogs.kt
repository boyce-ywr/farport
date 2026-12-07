package com.ywr.waypoint.ui

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.R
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
        title = { Text(if (changed) tx(R.string.host_fingerprint_changed) else tx(R.string.first_connection_confirm_the_host_fingerprin)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.target.knownHostsName, fontFamily = MonoFamily, color = MaterialTheme.colorScheme.onSurface)
                if (changed) {
                    Text(
                        tx(R.string.the_recorded_fingerprint_doesn_t_match),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(tx(R.string.previous_fingerprint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(r.previousFingerprint.orEmpty(), fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
                }
                Text(tx(R.string.fingerprint, r.keyType), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(r.fingerprint, fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({ done(HostKeyDecision.TrustAndSave) }) { Text(if (changed) tx(R.string.replace_and_trust) else tx(R.string.trust_and_remember)) }
        },
        dismissButton = {
            Row {
                TextButton({ done(HostKeyDecision.Reject) }) { Text(tx(R.string.reject)) }
                TextButton({ done(HostKeyDecision.TrustOnce) }) { Text(tx(R.string.this_time_only)) }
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
        confirmButton = { TextButton({ p.result.complete(pw.toCharArray()) }) { Text(tx(R.string.connect)) } },
        dismissButton = { TextButton({ p.result.complete(null) }) { Text(tx(R.string.cancel)) } },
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
                OutlinedTextField(user, { user = it }, label = { Text(tx(R.string.username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(domain, { domain = it }, label = { Text(tx(R.string.domain_optional)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    pw, { pw = it }, label = { Text(tx(R.string.password)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton({ p.result.complete(Triple(user.trim(), domain.trim(), pw.toCharArray())) }) { Text(tx(R.string.sign_in)) } },
        dismissButton = { TextButton({ p.result.complete(null) }) { Text(tx(R.string.cancel)) } },
    )
}

@Composable
private fun CertificateDialog(p: UiInteraction.Prompt.Certificate) {
    val changed = p.previous != null
    AlertDialog(
        onDismissRequest = { p.result.complete(false) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (changed) tx(R.string.cert_changed_title, p.title) else tx(R.string.cert_confirm_title, p.title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (changed) {
                    Text(
                        tx(R.string.this_doesn_t_match_the_certificate),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(tx(R.string.previous_fingerprint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(p.previous.orEmpty(), fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
                }
                Text(p.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                Text(tx(R.string.fingerprint_2), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(p.fingerprint, fontFamily = MonoFamily, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ p.result.complete(true) }) { Text(if (changed) tx(R.string.replace_and_trust) else tx(R.string.trust_and_remember)) } },
        dismissButton = { TextButton({ p.result.complete(false) }) { Text(tx(R.string.reject)) } },
    )
}

@Composable
fun SettingsDialog(settings: Settings, onRdpComponent: () -> Unit, onDismiss: () -> Unit) {
    var rows by remember { mutableIntStateOf(settings.scrollbackRows) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.settings)) },
        text = {
            Column {
                Text(tx(R.string.scrollback_lines_applies_to_new_sessions), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Settings.SCROLLBACK_CHOICES.forEach { n ->
                    Row(
                        Modifier.fillMaxWidth().selectable(rows == n, role = Role.RadioButton) { rows = n },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(rows == n, onClick = null, modifier = Modifier.padding(10.dp))
                        Text(
                            tx(R.string.scrollback_lines_fmt).format(n) + if (n == 50_000) tx(R.string.default_suffix) else "",
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Text(
                    tx(R.string.each_line_takes_about_10_bytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRdpComponent) { Text(tx(R.string.rdp_component_version_import_override_pack)) }
            }
        },
        confirmButton = {
            TextButton({
                settings.scrollbackRows = rows
                onDismiss()
            }) { Text(tx(R.string.save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.cancel)) } },
    )
}
