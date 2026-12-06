package com.example.service

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import com.example.data.model.ProtectedPlatform

/**
 * Queries real live Android system statuses (Accessibility Service binding,
 * Device Admin status, battery exemption, and installed platform checks).
 */
object SystemGuardChecker {

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (AegisAccessibilityService.isConnected.value) return true
        val expectedComponent = ComponentName(context, AegisAccessibilityService::class.java)
            .flattenToString()
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':')
            .any { it.equals(expectedComponent, ignoreCase = true) }
    }

    fun isDeviceAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val component = ComponentName(context, AegisDeviceAdminReceiver::class.java)
        return dpm.isAdminActive(component)
    }

    fun getDeviceAdminComponent(context: Context): ComponentName {
        return ComponentName(context, AegisDeviceAdminReceiver::class.java)
    }

    fun isPlatformInstalled(context: Context, platform: ProtectedPlatform): Boolean {
        val pm = context.packageManager
        return platform.packages.any { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }
}
