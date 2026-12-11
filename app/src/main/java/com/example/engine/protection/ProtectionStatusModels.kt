package com.example.engine.protection

import android.os.Build
import com.example.engine.ai.VisionRuntimeState

/**
 * Real-time verified operational state for each independent protection layer.
 */
enum class LayerHealthState(val displayLabel: String) {
    ACTIVE("ACTIVE"),
    NEEDS_PERMISSION("NEEDS PERMISSION"),
    STARTING("STARTING"),
    FAILED("FAILED"),
    UNAVAILABLE("UNAVAILABLE")
}

/**
 * Overall home-screen master status shown above/inside the ONE central control.
 */
enum class MasterProtectionHeadline(val titleText: String) {
    READY_TO_PROTECT("ONE-TAP TOTAL PROTECTION"),
    COMPLETE_PROTECTION_SETUP("COMPLETE PROTECTION SETUP"),
    PROTECTION_NEEDS_ATTENTION("PROTECTION NEEDS ATTENTION"),
    TOTAL_PROTECTION_ACTIVE("TOTAL PROTECTION ACTIVE")
}

/**
 * Ordered sequential permission setup steps requested by the unified wizard.
 */
enum class PermissionStep(
    val stepTitle: String,
    val explanation: String,
    val actionLabel: String
) {
    NOTIFICATIONS(
        stepTitle = "Protection & Repair Alerts",
        explanation = "Allows Aegis Shield to keep the foreground DNS Firewall notification visible and alert you honestly if Android stops a protection service.",
        actionLabel = "ALLOW NOTIFICATIONS"
    ),
    VPN_CONSENT(
        stepTitle = "Local DNS & SafeSearch Firewall",
        explanation = "Routes only DNS queries on-device (zero external VPN servers) to block adult sites, adult TLDs, proxies, and enforce SafeSearch across browsers and apps.",
        actionLabel = "APPROVE LOCAL VPN"
    ),
    ACCESSIBILITY(
        stepTitle = "Social, Search & AI Feed Guard",
        explanation = "Permits on-device inspection of visible search bars, captions, Reels/Shorts/Explore tabs, and Android 11+ frame sampling to block explicit or suggestive feeds.",
        actionLabel = "ENABLE IN ACCESSIBILITY SETTINGS"
    ),
    DEVICE_ADMIN(
        stepTitle = "Anti-Tamper System Guard",
        explanation = "Required by existing Anti-Tamper & System Guard protections to deter impulsive disabling of core shields in system settings.",
        actionLabel = "ACTIVATE DEVICE ADMIN"
    ),
    BATTERY_OPTIMIZATION(
        stepTitle = "Background Survival Exemption",
        explanation = "Asks Android to exempt Aegis Shield from aggressive battery killers so VPN and Accessibility protection do not disconnect silently.",
        actionLabel = "OPEN BATTERY SETTINGS"
    ),
    MEDIA_LIBRARY(
        stepTitle = "Saved Video Library Protection",
        explanation = "Allows Aegis Shield to scan video files on your device locally for explicit or sexually suggestive frames. Video frames are analyzed on-device and are not uploaded.",
        actionLabel = "ALLOW VIDEO LIBRARY ACCESS"
    )
}

enum class RepairAction {
    GRANT_NOTIFICATION,
    GRANT_VPN,
    RESTART_VPN,
    ENABLE_ACCESSIBILITY,
    REBIND_ACCESSIBILITY,
    ENABLE_DEVICE_ADMIN,
    IGNORE_BATTERY_OPTIMIZATION,
    ENABLE_PROTECTION_SETTINGS
}

data class LayerHealthReport(
    val id: String,
    val title: String,
    val state: LayerHealthState,
    val detail: String,
    val repairAction: RepairAction? = null
)

data class ProtectionEnvironmentSnapshot(
    val totalProtectionEnabled: Boolean,
    val setupInitiated: Boolean,
    val sdkInt: Int = Build.VERSION.SDK_INT,
    val notificationGranted: Boolean,
    val vpnConsentGranted: Boolean,
    val vpnStarting: Boolean = false,
    val vpnRunning: Boolean,
    val vpnInterfaceEstablished: Boolean = vpnRunning,
    val dnsOperational: Boolean,
    val lastVpnError: String? = null,
    val accessibilitySettingEnabled: Boolean,
    val accessibilityServiceConnected: Boolean,
    val deviceAdminActive: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val mediaLibraryPermissionGranted: Boolean = true,
    val backgroundRestrictedByOs: Boolean = false,
    val hasAggressiveOemBatteryPolicy: Boolean = false,
    val oemManufacturerName: String = "",
    val blockAdultSites: Boolean,
    val blockAdultKeywords: Boolean,
    val blockAdultTlds: Boolean,
    val enforceSafeSearch: Boolean,
    val vpnDesiredActive: Boolean,
    val aiSocialShieldEnabled: Boolean,
    val strictSocialAiMode: Boolean,
    val onDeviceVisualSamplingEnabled: Boolean,
    val visualSamplingSupported: Boolean = sdkInt >= 30,
    val visualAnalysisState: VisionRuntimeState = if (sdkInt >= 30) {
        VisionRuntimeState.READY
    } else {
        VisionRuntimeState.UNAVAILABLE
    },
    val lastVisualAnalysisError: String? = null,
    val antiBypassActive: Boolean,
    val externalVpnConflictActive: Boolean = false,
    val privateDnsBypassHost: String? = null,
    val httpProxyBypassHost: String? = null,
    val vpnAlwaysOnVerified: Boolean = false,
    val vpnLockdownVerified: Boolean = false
)

data class UnifiedProtectionStatus(
    val headline: MasterProtectionHeadline,
    val primaryCtaLabel: String,
    val layers: List<LayerHealthReport>,
    val missingPermissions: List<PermissionStep>,
    val failedLayers: List<LayerHealthReport>,
    val nextMissingPermission: PermissionStep?,
    val firstRepairAction: RepairAction?,
    val activeLayerCount: Int,
    val totalLayerCount: Int,
    val isTotalProtectionActive: Boolean
)
