package com.ywr.farport

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Environment
import com.ywr.farport.data.PrefsStore
import com.ywr.farport.ui.theme.applyMonoFont
import com.ywr.farport.core.creds.AesGcmCredentialStore
import com.ywr.farport.core.creds.androidCredentialStore
import com.ywr.farport.core.ssh.SshEnvironment
import com.ywr.farport.data.HostRepository
import com.ywr.farport.data.HostUsage
import com.ywr.farport.data.KeyRepository
import com.ywr.farport.data.Settings
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.session.BiometricGate
import com.ywr.farport.session.SessionManager
import com.ywr.farport.session.RemoteTrust
import com.ywr.farport.session.UiInteraction
import java.io.File
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.mux.MuxListCache
import com.ywr.farport.core.mux.MuxMemory

class FarportApp : Application() {
    lateinit var creds: AesGcmCredentialStore
        private set
    lateinit var hosts: HostRepository
        private set
    lateinit var usage: HostUsage
        private set

    /** 文件收藏（`favorites.json`）。 */
    lateinit var favorites: com.ywr.farport.data.FavoriteRepository
        private set
    lateinit var keys: KeyRepository
        private set
    lateinit var settings: Settings
        private set
    /** 终端键盘的开关（全应用一份：切会话、转屏、切语言重建界面都不变；偏好存在 [settings] 里）。 */
    lateinit var keyboard: com.ywr.farport.feature.terminal.KeyboardToggle
        private set
    lateinit var gate: BiometricGate
        private set
    lateinit var sessions: SessionManager
        private set
    lateinit var diagnostics: Diagnostics
        private set

    /** 点主机时的会话列表缓存（30 秒，连续点击不重复探测）。 */
    val muxCache = MuxListCache()

    /** 「接着上次」：每台主机上次接入的 tmux / herdr 会话（`mux.tsv`）。 */
    lateinit var mux: MuxMemory
        private set

    /** [mux] 每变一次加一：界面读它，记忆变了（接入、改名、结束）就重绘。 */
    val muxVersion = mutableIntStateOf(0)

    /** 用户导入的等宽字体文件（设置页「导入字体」）。 */
    val customFontFile: File get() = File(filesDir, "fonts/mono.ttf")
    lateinit var wake: com.ywr.farport.session.WakeManager
        private set

    /** [files] 是否已经创建过（界面用它决定要不要去读工作区的状态）。 */
    var filesCreated = false
        private set

    /** 文件管理的工作区：进程级，第一次打开文件管理时才创建（不拖慢冷启动）。 */
    val files: FilesWorkspace by lazy {
        val storage = Environment.getExternalStorageDirectory().path
        filesCreated = true
        FilesWorkspace(
            previewCacheDir = File(cacheDir, "preview"),
            downloadDir = "$storage/${Environment.DIRECTORY_DOWNLOADS}",
            localHome = storage,
        )
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // 最早的时机：之后任何模块取文案（tx）都已经是当前语言
        AppLocale.apply(base, AppLocale.savedLanguage(base))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 系统配置一变（旋转、换系统语言）框架会把默认 Locale 改回系统的：按设置再盖一次
        AppLocale.apply(this, settings.language)
    }

    /** 设置页切换语言后调：进程级的文案 / 格式跟着换（Activity 自己 recreate）。 */
    fun applyLanguage() = AppLocale.apply(this, settings.language)

    fun applyFont() = applyMonoFont(settings.monoFont, customFontFile)

    override fun onCreate() {
        super.onCreate()
        diagnostics = Diagnostics(this).also { it.install() }
        SshEnvironment.init(File(filesDir, "ssh-home"))
        settings = Settings(PrefsStore(getSharedPreferences(AppLocale.PREFS, MODE_PRIVATE)))
        keyboard = com.ywr.farport.feature.terminal.KeyboardToggle(settings.keyboardPrefs)
        applyFont()
        creds = androidCredentialStore(this).also { it.protectNewSecrets = settings.biometricLock }
        hosts = HostRepository(this)
        usage = HostUsage(this)
        favorites = com.ywr.farport.data.FavoriteRepository(this)
        keys = KeyRepository(this)
        gate = BiometricGate(this)
        sessions = SessionManager(this, creds, settings, keys, UiInteraction(RemoteTrust(this)), gate).also { it.hostLookup = hosts::get; it.allHosts = { hosts.hosts.toList() } }
        wake = com.ywr.farport.session.WakeManager(this, sessions, hosts::get)
        val main = Handler(Looper.getMainLooper())
        mux = MuxMemory(File(filesDir, "mux.tsv")).also { it.onChange = { main.post { muxVersion.intValue++ } } }
        // v1.3.0 的「点这台主机时进入 tmux / herdr」迁成主机配置的打开方式（只迁一次）
        mux.takeLegacyEntries().takeIf { it.isNotEmpty() }?.let { legacy ->
            WpLog.event("mux", "migrate.open_mode", "hosts" to hosts.migrateOpenModes(legacy))
        }
    }
}
