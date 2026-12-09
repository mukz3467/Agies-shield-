package com.example.service

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.data.model.ProtectedPlatform
import java.util.Locale

data class BatterySurvivalStatus(
    val isIgnoringBatteryOptimizations: Boolean,
    val isBackgroundRestricted: Boolean,
    val hasAggressiveOemBatteryPolicy: Boolean,
    val manufacturerName: String
) {
    /**
     * True ONLY when Android actually reports the app is exempt from Doze/App Standby
     * AND not background-restricted by the OS/OEM.
     */
    val isUnrestrictedInAndroid: Boolean
        get() = isIgnoringBatteryOptimizations && !isBackgroundRestricted

    val displayManufacturerLabel: String
        get() = manufacturerName.trim()
            .takeIf { it.isNotEmpty() }
            ?.replaceFirstChar { it.uppercase(Locale.US) }
            ?: "this device"
}

/**
 * Queries real live Android system statuses (Accessibility Service binding,
 * Device Admin status, Notification permission, VPN consent, battery exemption,
 * background restriction, installed platform checks) and posts legitimate user-facing repair alerts.
 */
object SystemGuardChecker {

    private const val ALERT_CHANNEL_ID = "aegis_protection_alerts_channel"
    private const val ALERT_NOTIFICATION_ID = 4112

    private val AGGRESSIVE_OEM_MANUFACTURERS = setOf(
        "xiaomi", "redmi", "poco",
        "oppo", "realme", "oneplus",
        "vivo", "iqoo",
        "huawei", "honor",
        "samsung",
        "tecno", "infinix", "itel",
        "meizu", "asus", "lenovo"
    )

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    fun isBackgroundRestricted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return runCatching { am.isBackgroundRestricted }.getOrDefault(false)
    }

    fun hasAggressiveOemBatteryPolicy(manufacturer: String = Build.MANUFACTURER.orEmpty()): Boolean {
        val lower = manufacturer.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return false
        return AGGRESSIVE_OEM_MANUFACTURERS.any { lower.contains(it) }
    }

    fun inspectBatterySurvivalStatus(context: Context): BatterySurvivalStatus {
        return evaluateBatterySurvivalStatus(
            ignoringBatteryOptimizations = isBatteryOptimizationIgnored(context),
            backgroundRestricted = isBackgroundRestricted(context),
            manufacturer = Build.MANUFACTURER.orEmpty()
        )
    }

    fun evaluateBatterySurvivalStatus(
        ignoringBatteryOptimizations: Boolean,
        backgroundRestricted: Boolean,
        manufacturer: String
    ): BatterySurvivalStatus {
        return BatterySurvivalStatus(
            isIgnoringBatteryOptimizations = ignoringBatteryOptimizations,
            isBackgroundRestricted = backgroundRestricted,
            hasAggressiveOemBatteryPolicy = hasAggressiveOemBatteryPolicy(manufacturer),
            manufacturerName = manufacturer.trim()
        )
    }

    fun buildDirectBatteryOptimizationRequestIntent(packageName: String): Intent {
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
    }

    fun buildAppDetailsSettingsIntent(packageName: String): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
    }

    /**
     * Resolves the most appropriate official Android battery optimization intent for a
     * user-initiated action:
     * 1) If not yet exempt and `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is resolvable,
     *    returns the official direct exemption request intent.
     * 2) Otherwise falls back to `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` or App Details
     *    Settings without attempting to bypass any OEM security restrictions.
     */
    fun resolveBatteryOptimizationIntent(context: Context): Intent {
        val pm = context.packageManager
        val status = inspectBatterySurvivalStatus(context)

        if (!status.isIgnoringBatteryOptimizations) {
            val directIntent = buildDirectBatteryOptimizationRequestIntent(context.packageName)
            if (directIntent.resolveActivity(pm) != null) {
                return directIntent
            }
        }

        if (status.isBackgroundRestricted) {
            val appDetails = buildAppDetailsSettingsIntent(context.packageName)
            if (appDetails.resolveActivity(pm) != null) {
                return appDetails
            }
        }

        val batteryListIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (batteryListIntent.resolveActivity(pm) != null) {
            return batteryListIntent
        }

        return buildAppDetailsSettingsIntent(context.packageName)
    }

    fun isNotificationPermissionGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isVpnConsentGranted(context: Context): Boolean {
        return runCatching { VpnService.prepare(context) == null }.getOrDefault(false)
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

    fun isAccessibilitySettingEnabledOnly(context: Context): Boolean {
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

    fun notifyProtectionNeedsAttention(context: Context, reason: String) {
        if (!isNotificationPermissionGranted(context)) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "Aegis Protection Repair Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts you when a core protection layer disconnects or needs attention."
            }
            nm.createNotificationChannel(channel)
        }
        val openIntent = PendingIntent.getActivity(
            context,
            4112,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Protection Needs Attention")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(ALERT_NOTIFICATION_ID, notification) }
    }

    fun clearAttentionNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(ALERT_NOTIFICATION_ID) }
    }
}
