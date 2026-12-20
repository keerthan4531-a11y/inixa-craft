package com.skyfall.agent

import android.app.Application
import com.skyfall.agent.data.SettingsStore

class SkyfallApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsStore(this)
    }

    companion object {
        lateinit var instance: SkyfallApp
            private set
        lateinit var settings: SettingsStore
            private set
    }
}
