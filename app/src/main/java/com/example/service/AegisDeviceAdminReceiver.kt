package com.example.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/**
 * Layer 3: Device Administrator receiver used to prevent impulsive
 * uninstallation of Aegis Shield while Strict Vault Lock is armed.
 */
class AegisDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return "Aegis Shield Permanent Lock protects your focus and recovery."
    }
}
