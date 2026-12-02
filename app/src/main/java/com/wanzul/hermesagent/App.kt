package com.wanzul.hermesagent

import android.app.Application

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        AgentController.init(this)
    }
}