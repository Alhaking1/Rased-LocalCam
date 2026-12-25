package com.localcam.viewer

import android.app.Application
import com.localcam.viewer.data.AppDatabase
import com.localcam.viewer.data.CameraRepository
import com.localcam.viewer.data.EventLog
import com.localcam.viewer.net.WifiNetworkBinder
import com.localcam.viewer.security.CredentialVault

class App : Application() {
    lateinit var db: AppDatabase; private set
    lateinit var vault: CredentialVault; private set
    lateinit var repo: CameraRepository; private set
    lateinit var events: EventLog; private set
    lateinit var netBinder: WifiNetworkBinder; private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        db = AppDatabase(this)
        vault = CredentialVault()
        repo = CameraRepository(db, vault)
        events = EventLog(db)
        // Route all app traffic over Wi-Fi even if that Wi-Fi has no Internet (isolated camera LAN).
        netBinder = WifiNetworkBinder(this).also { it.start() }
        events.log(null, "INFO", "APP", "بدء التطبيق — وضع الشبكة المحلية فقط")
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
