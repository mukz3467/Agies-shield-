package com.example

import android.app.Application
import com.example.data.repository.AegisRepository
import com.example.engine.protection.NetworkBypassMonitor
import com.example.engine.video.LocalVideoLibraryScanner

class AegisApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Initialize repository early so ContentFilterEngine syncs immediately on boot/service start
        AegisRepository.getInstance(this)
        NetworkBypassMonitor.startMonitoring(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        LocalVideoLibraryScanner.onTrimMemory(level)
    }
}
