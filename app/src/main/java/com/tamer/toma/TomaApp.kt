package com.tamer.toma

import android.app.Application
import com.tamer.toma.core.TomaLog

class TomaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        TomaLog.init(this)
        TomaLog.line("APP", "start")
    }
}
