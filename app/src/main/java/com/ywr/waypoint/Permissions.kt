package com.ywr.waypoint

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.ywr.waypoint.feature.files.StorageAccess

/**
 * 首次启动引导和设置页要查的三项系统授权（M4）。三项都是「可选」的：没给只是功能降级，不会崩。
 */
object Permissions {
    fun hasAllFiles(context: Context): Boolean = StorageAccess.hasAllFilesAccess(context)

    /** Android 13 以前通知不用申请。 */
    fun hasNotifications(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun ignoresBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /**
     * 「忽略电池优化」的系统确认框；有的 ROM 没有这一页，退到电池优化的总列表，再不行退到本应用的详情页。
     * 依次尝试，调用方 `startActivity` 失败就试下一个。
     */
    @SuppressLint("BatteryLife")   // 侧载分发（D2）：前台会话要在熄屏后保活，属于政策允许直接申请的那一类
    fun batteryOptimizationIntents(context: Context): List<Intent> = listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        appDetailsIntent(context),
    )

    /** 通知权限被永久拒绝后只能去系统设置里开。 */
    fun notificationSettingsIntents(context: Context): List<Intent> = listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        appDetailsIntent(context),
    )

    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /** 依次试 [intents]，第一个能打开的为止；全都打不开返回 false（调用方给一句说明，不崩）。 */
    fun launchFirst(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            val ok = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) return true
        }
        return false
    }
}
