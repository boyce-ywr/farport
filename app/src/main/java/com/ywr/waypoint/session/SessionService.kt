package com.ywr.waypoint.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ywr.waypoint.MainActivity
import com.ywr.waypoint.R

/**
 * 有活动会话时常驻的前台服务：只负责「让进程别被杀」和一条常驻通知，会话本身在 [SessionManager] 里。
 * 类型用 specialUse（交互式 SSH 会话不属于任何预定义类型；本应用侧载分发，不受 Play 审核约束）。
 */
class SessionService : Service() {

    override fun attachBaseContext(newBase: Context) {
        // 通知文字跟随应用内语言
        super.attachBaseContext(com.ywr.waypoint.AppLocale.wrap(newBase))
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
            .setSmallIcon(R.drawable.ic_stat_waypoint)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_sessions, count))
            .setOngoing(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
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
