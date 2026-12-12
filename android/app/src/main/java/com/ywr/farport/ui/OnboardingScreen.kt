package com.ywr.farport.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ywr.farport.Permissions
import com.ywr.farport.R
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.feature.files.StorageAccess
import com.ywr.farport.ui.theme.WpTheme

/**
 * 首次启动引导 / 设置里的「权限与后台运行」（M4）。三项系统授权各一张卡：
 * 为什么要、不给会怎样（功能降级，不是不能用）、当前状态、去授权的按钮。
 *
 * 三项都可以跳过；任何一个系统设置页打不开（ROM 没有这一页）只给一句说明，不崩。
 * 从系统设置回来（ON_RESUME）会重新查一遍状态。
 *
 * @param firstRun 首次启动：显示欢迎语和「开始使用」；从设置进来则是普通的二级页面
 */
@Composable
fun OnboardingScreen(firstRun: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    val files = remember(tick) { Permissions.hasAllFiles(context) }
    val notifications = remember(tick) { Permissions.hasNotifications(context) }
    val battery = remember(tick) { Permissions.ignoresBatteryOptimizations(context) }
    var message by remember { mutableStateOf<String?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        tick++
        WpLog.event("permission", "notifications", "granted" to granted)
        if (!granted) message = tx(R.string.perm_denied_note)
    }
    val askLegacyStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    fun open(intents: List<android.content.Intent>) {
        message = if (Permissions.launchFirst(context, intents)) null else tx(R.string.perm_open_failed)
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (firstRun) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Illustration(Art.Welcome)
                    Text(tx(R.string.onboarding_title), style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)
                    Text(
                        tx(R.string.onboarding_intro),
                        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            item { TopBar(tx(R.string.settings_permissions), onDone) }
            item {
                Text(
                    tx(R.string.onboarding_intro),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            }
        }
        message?.let { m ->
            item(key = "message") {
                Selectable { Text(m, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.error) }
            }
        }
        item {
            PermissionCard(
                title = tx(R.string.perm_files_title),
                why = tx(R.string.perm_files_why),
                without = tx(R.string.perm_files_without),
                granted = files,
                action = tx(R.string.perm_files_action),
            ) {
                if (Build.VERSION.SDK_INT >= 30) {
                    open(StorageAccess.allFilesAccessIntents(context))
                } else {
                    askLegacyStorage.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                }
            }
        }
        item {
            PermissionCard(
                title = tx(R.string.perm_notif_title),
                why = tx(R.string.perm_notif_why),
                without = tx(R.string.perm_notif_without),
                granted = notifications,
                action = tx(R.string.perm_notif_action),
            ) {
                if (Build.VERSION.SDK_INT >= 33) {
                    // 系统的授权框拒绝两次后不再弹：那时 launch 会立刻回调「未授予」，下面的说明告诉用户去哪儿开
                    runCatching { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
                        .onFailure { open(Permissions.notificationSettingsIntents(context)) }
                } else {
                    open(Permissions.notificationSettingsIntents(context))
                }
            }
        }
        item {
            PermissionCard(
                title = tx(R.string.perm_battery_title),
                why = tx(R.string.perm_battery_why),
                without = tx(R.string.perm_battery_without),
                granted = battery,
                action = tx(R.string.perm_battery_action),
            ) { open(Permissions.batteryOptimizationIntents(context)) }
        }
        if (firstRun) {
            item {
                Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center) {
                    val all = files && notifications && battery
                    TextAction(if (all) tx(R.string.onboarding_done) else tx(R.string.onboarding_skip), emphasized = true, onClick = onDone)
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun PermissionCard(title: String, why: String, without: String, granted: Boolean, action: String, onAction: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val chrome = WpTheme.extras.chrome
    val state = if (granted) tx(R.string.perm_granted) else tx(R.string.perm_not_granted)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics { stateDescription = state },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
            StatusDot(if (granted) chrome.ok else chrome.busy)
            Text(
                state,
                modifier = Modifier.padding(start = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) chrome.ok else scheme.onSurfaceVariant,
            )
        }
        Text(why, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
        Text(without, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        if (!granted) TextAction(action, emphasized = true, onClick = onAction)
    }
}
