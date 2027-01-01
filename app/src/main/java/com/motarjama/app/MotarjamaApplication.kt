package com.motarjama.app

import android.app.Application
import com.motarjama.app.data.AppSettings

class MotarjamaApplication : Application() {
    lateinit var settings: AppSettings
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
    }
}
