package com.vertex.siren

import android.app.Application
import com.vertex.siren.alarm.Channels

class SirenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Channels.ensure(this)
    }
}
