package com.nesoi.seerr.android

import android.app.Application
import com.nesoi.seerr.android.push.PushNotifications

class SeerrApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        PushNotifications.createChannel(this)
    }
}
