package com.example

import android.app.Application
import com.example.data.repository.AegisRepository

class AegisApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Initialize repository early so ContentFilterEngine syncs immediately on boot/service start
        AegisRepository.getInstance(this)
    }
}
