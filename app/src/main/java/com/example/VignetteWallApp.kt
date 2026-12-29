package com.example

import android.app.Application
import com.example.diagnostics.CrashReporter

class VignetteWallApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
    }
}
