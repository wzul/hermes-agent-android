package com.wanzul.hermesagent

import android.app.Application

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        // Installed first: everything after this point is covered by the crash log.
        CrashLog.install(this)
        Prefs.init(this)
        AgentController.init(this)
    }
}
