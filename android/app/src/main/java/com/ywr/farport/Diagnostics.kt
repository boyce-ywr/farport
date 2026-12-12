package com.ywr.farport

import android.content.Context
import android.os.Build
import android.util.Log
import com.ywr.farport.core.base.ClipText
import com.ywr.farport.core.base.CrashReporter
import com.ywr.farport.core.base.LogExport
import com.ywr.farport.core.base.RollingFileLog
import com.ywr.farport.core.base.Texts
import com.ywr.farport.core.base.WpLog
import java.io.File
import java.io.OutputStream
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 日志与崩溃（M4）：进程一起来就装好。日志滚动存在 `filesDir/logs`（4 × 512 KB 封顶），
 * 未捕获异常落 `filesDir/crashes`（最多 10 份）。都只在本机，设置页「导出日志」时才打包给用户自己。
 */
class Diagnostics(private val app: Context) {
    val log = RollingFileLog(File(app.filesDir, "logs"))
    val crashes = CrashReporter(
        dir = File(app.filesDir, "crashes"),
        header = ::environment,
        beforeExit = { log.flush(1500) },
    )

    fun install() {
        WpLog.sink = log
        if (BuildConfig.DEBUG) {
            WpLog.mirror = WpLog.Sink { level, tag, message, error ->
                val priority = when (level) {
                    WpLog.Level.Debug -> Log.DEBUG
                    WpLog.Level.Info -> Log.INFO
                    WpLog.Level.Warn -> Log.WARN
                    WpLog.Level.Error -> Log.ERROR
                }
                Log.println(priority, "Wp/$tag", if (error == null) message else message + "\n" + Log.getStackTraceString(error))
            }
        }
        crashes.install()
        // 「复制报错」「复制最近日志」带上的版本 / 机型信息
        ClipText.environment = ::environment
        WpLog.event("app", "start", "version" to BuildConfig.VERSION_NAME, "code" to BuildConfig.VERSION_CODE, "sdk" to Build.VERSION.SDK_INT, "pid" to android.os.Process.myPid())
    }

    /** 环境信息：崩溃报告的头部、导出包里的 info.txt。不含任何账号、主机或凭据。 */
    fun environment(): String = buildString {
        append("app: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(") ")
            .append(if (BuildConfig.DEBUG) "debug" else "release").append('\n')
        append("android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        append("abi: ").append(Build.SUPPORTED_ABIS.joinToString(",")).append('\n')
        append("locale: ").append(Texts.locale.toLanguageTag())
            .append(" (system ").append(AppLocale.systemLocale().toLanguageTag()).append(")\n")
        append("timezone: ").append(ZoneId.systemDefault().id).append('\n')
    }

    /** 日志 + 崩溃报告现在占多少字节。 */
    fun sizeBytes(): Long = (log.files() + crashes.reports()).sumOf { it.length() }

    fun crashCount(): Int = crashes.reports().size

    /** 把所有日志打成 zip 写进 [out]（调用方给的是 SAF 文档的输出流）；返回条目数。阻塞，放 IO 线程。 */
    fun export(out: OutputStream): Int {
        log.flush()
        val info = environment() + "exported: " + DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(ZonedDateTime.now()) + "\n"
        return LogExport.writeZip(out, info, log.files(), crashes.reports())
    }

    /**
     * 「复制最近日志」的全文：环境信息 + 最新一份崩溃报告 + 日志的最后一段（[ClipText.LOG_CHARS] 封顶，已脱敏）。
     * 贴进聊天 / 工单就能看；要完整的还是用 [export]。阻塞，放 IO 线程。
     */
    fun recentText(): String {
        log.flush()
        return ClipText.recentLogs(environment(), log.files(), crashes.reports().firstOrNull())
    }

    fun clear() {
        log.clear()
        crashes.clear()
    }

    companion object {
        /** 导出文件的默认名：`waypoint-logs-20261208-0715.zip`。 */
        fun exportFileName(now: ZonedDateTime = ZonedDateTime.now()): String =
            "waypoint-logs-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT).format(now) + ".zip"
    }
}
