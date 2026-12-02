package com.inkspire.app

import android.app.Application

class InkspireApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Sentinel.initialize(this)
    }
}
