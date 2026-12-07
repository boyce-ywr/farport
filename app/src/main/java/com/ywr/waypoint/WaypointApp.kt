package com.ywr.waypoint

import android.app.Application
import com.ywr.waypoint.core.creds.CredentialStore
import com.ywr.waypoint.core.creds.androidCredentialStore
import com.ywr.waypoint.core.ssh.SshEnvironment
import com.ywr.waypoint.data.HostRepository
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.session.SessionManager
import com.ywr.waypoint.session.UiInteraction
import java.io.File

class WaypointApp : Application() {
    lateinit var creds: CredentialStore
        private set
    lateinit var hosts: HostRepository
        private set
    lateinit var settings: Settings
        private set
    lateinit var sessions: SessionManager
        private set

    override fun onCreate() {
        super.onCreate()
        SshEnvironment.init(File(filesDir, "ssh-home"))
        creds = androidCredentialStore(this)
        hosts = HostRepository(this)
        settings = Settings(this)
        sessions = SessionManager(this, creds, settings, UiInteraction())
    }
}
