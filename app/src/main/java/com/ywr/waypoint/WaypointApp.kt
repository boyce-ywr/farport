package com.ywr.waypoint

import android.app.Application
import android.os.Environment
import com.ywr.waypoint.core.creds.AesGcmCredentialStore
import com.ywr.waypoint.core.creds.androidCredentialStore
import com.ywr.waypoint.core.ssh.SshEnvironment
import com.ywr.waypoint.data.HostRepository
import com.ywr.waypoint.data.KeyRepository
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.feature.files.FilesWorkspace
import com.ywr.waypoint.session.BiometricGate
import com.ywr.waypoint.session.SessionManager
import com.ywr.waypoint.session.RemoteTrust
import com.ywr.waypoint.session.UiInteraction
import java.io.File

class WaypointApp : Application() {
    lateinit var creds: AesGcmCredentialStore
        private set
    lateinit var hosts: HostRepository
        private set
    lateinit var keys: KeyRepository
        private set
    lateinit var settings: Settings
        private set
    lateinit var gate: BiometricGate
        private set
    lateinit var sessions: SessionManager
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

    override fun onCreate() {
        super.onCreate()
        SshEnvironment.init(File(filesDir, "ssh-home"))
        settings = Settings(this)
        creds = androidCredentialStore(this).also { it.protectNewSecrets = settings.biometricLock }
        hosts = HostRepository(this)
        keys = KeyRepository(this)
        gate = BiometricGate(this)
        sessions = SessionManager(this, creds, settings, keys, UiInteraction(RemoteTrust(this)), gate).also { it.hostLookup = hosts::get }
    }
}
