package com.ywr.farport.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ywr.farport.MainActivity
import com.ywr.farport.R

/**
 * 有活动会话时常驻的前台服务：只负责「让进程别被杀」和一条常驻通知，会话本身在 [SessionManager] 里。
 * 类型用 specialUse（交互式 SSH 会话不属于任何预定义类型；本应用侧载分发，不受 Play 审核约束）。
 */
class SessionService : Service() {

    override fun attachBaseContext(newBase: Context) {
        // 通知文字跟随应用内语言
        super.attachBaseContext(com.ywr.farport.AppLocale.wrap(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val count = intent?.getIntExtra(EXTRA_COUNT, 1) ?: 1
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(count),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        return START_NOT_STICKY
    }

    private fun notification(count: Int): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_sessions), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_farport)
            .setColor(ContextCompat.getColor(this, notificationAccent()))
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_sessions, count))
            .setOngoing(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /**
     * 通知小图标的品牌绿。通知栏跟的是**系统**深浅色，而应用内选了深 / 浅色会经 setApplicationNightMode
     * 改掉本进程的 uiMode，所以这里看 Resources.getSystem() 而不是自己的资源配置：
     * 浅色通知栏用深绿（白色剪影叠在上面对比度 ≥ 4.5:1），深色通知栏用图标原色。
     */
    private fun notificationAccent(): Int {
        val night = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) R.color.icon_glyph else R.color.notification_accent_light
    }

    companion object {
        private const val CHANNEL = "sessions"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_COUNT = "count"

        fun update(context: Context, count: Int) {
            val intent = Intent(context, SessionService::class.java)
            if (count > 0) {
                context.startForegroundService(intent.putExtra(EXTRA_COUNT, count))
            } else {
                context.stopService(intent)
            }
        }
    }
}
