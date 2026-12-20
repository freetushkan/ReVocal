package com.freetushkan.revocal

import android.app.Application
import com.freetushkan.revocal.util.AppLogger
import com.freetushkan.revocal.util.ProcessExitDiagnostics

class ReVocalApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLogger.initialize(this)
        ProcessExitDiagnostics.persistRecentSystemTraces(this)
    }
}
