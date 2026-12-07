package com.nasdrop.unraid

import android.app.Application
import com.nasdrop.unraid.upload.Notifications

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
    }
}
