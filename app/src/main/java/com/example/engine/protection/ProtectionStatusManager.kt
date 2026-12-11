package com.example.engine.protection

import com.example.engine.ai.VisionRuntimeState

/**
 * Pure deterministic Unified Protection Status Manager & Verification Engine.
 *
 * Independently verifies each protection layer across 5 honest states:
 * `ACTIVE`, `NEEDS_PERMISSION`, `STARTING`, `FAILED`, and `UNAVAILABLE`.
 * NEVER reports `TOTAL PROTECTION ACTIVE` unless every required layer is genuinely `ACTIVE`.
 */
object ProtectionStatusManager {

    const val LAYER_DNS_VPN = "dns_vpn"
    const val LAYER_ACCESSIBILITY = "accessibility_guard"
    const val LAYER_AI_SOCIAL = "ai_social_shield"
    const val LAYER_ANTI_BYPASS_ADMIN = "anti_bypass_admin"
    const val LAYER_BACKGROUND_ALERTS = "background_alerts"

    fun computeMissingPermissions(env: ProtectionEnvironmentSnapshot): List<PermissionStep> {
        val missing = mutableListOf<PermissionStep>()
        if (env.sdkInt >= 33 && !env.notificationGranted) {
            missing.add(PermissionStep.NOTIFICATIONS)
        }
        if (!env.vpnConsentGranted) {
            missing.add(PermissionStep.VPN_CONSENT)
        }
        if (!env.accessibilitySettingEnabled) {
            missing.add(PermissionStep.ACCESSIBILITY)
        }
        if (!env.deviceAdminActive) {
            missing.add(PermissionStep.DEVICE_ADMIN)
        }
        if (!env.batteryOptimizationIgnored || env.backgroundRestrictedByOs) {
            missing.add(PermissionStep.BATTERY_OPTIMIZATION)
        }
        if (!env.mediaLibraryPermissionGranted) {
            missing.add(PermissionStep.MEDIA_LIBRARY)
        }
        return missing
    }

    /**
     * Computes which persistent protection settings may be activated given currently granted
     * Android permissions & OS capabilities. Never enables a setting if its permission is missing.
     */
    data class ValidatedActivationPlan(
        val canEnableDnsAndSafeSearch: Boolean,
        val canEnableVpnDesiredActive: Boolean,
        val canEnableAiAndFeedShields: Boolean,
        val canEnableVisualSamplingSetting: Boolean,
        val canEnableAntiBypassLock: Boolean
    )

    fun buildValidatedActivationPlan(env: ProtectionEnvironmentSnapshot): ValidatedActivationPlan {
        val hasAccessibility = env.accessibilitySettingEnabled
        val hasAdminOrAccessibility = env.deviceAdminActive || hasAccessibility
        return ValidatedActivationPlan(
            canEnableDnsAndSafeSearch = env.vpnConsentGranted,
            canEnableVpnDesiredActive = env.vpnConsentGranted,
            canEnableAiAndFeedShields = hasAccessibility,
            canEnableVisualSamplingSetting = hasAccessibility && env.visualSamplingSupported,
            canEnableAntiBypassLock = hasAdminOrAccessibility
        )
    }

    fun evaluate(env: ProtectionEnvironmentSnapshot): UnifiedProtectionStatus {
        val missingPermissions = computeMissingPermissions(env)

        // 1. DNS Firewall, Adult Sites/Keywords/TLDs & SafeSearch
        val dnsReport = when {
            env.externalVpnConflictActive -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.FAILED,
                detail = "Another VPN is active and replaced Aegis DNS Firewall — disconnect the external VPN to restore protection.",
                repairAction = RepairAction.RESTART_VPN
            )
            !env.vpnConsentGranted -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = "Android VPN permission is required before local DNS filtering can run.",
                repairAction = RepairAction.GRANT_VPN
            )
            env.vpnStarting && !env.vpnInterfaceEstablished -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.STARTING,
                detail = "Establishing local IPv4/IPv6 TUN interface for on-device DNS filtering..."
            )
            !env.vpnRunning || !env.vpnInterfaceEstablished -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.FAILED,
                detail = env.lastVpnError ?: "Local DNS Firewall VPN interface is not established.",
                repairAction = RepairAction.RESTART_VPN
            )
            env.privateDnsBypassHost != null -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.FAILED,
                detail = "Android Private DNS (${env.privateDnsBypassHost}) is bypassing local DNS filtering — set Private DNS to Off or Automatic.",
                repairAction = RepairAction.RESTART_VPN
            )
            env.httpProxyBypassHost != null -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.FAILED,
                detail = "Network HTTP proxy (${env.httpProxyBypassHost}) detected — remove proxy so DNS traffic cannot bypass Aegis.",
                repairAction = RepairAction.RESTART_VPN
            )
            !env.dnsOperational -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.FAILED,
                detail = env.lastVpnError ?: "Upstream DNS resolution failing — check network or switch DNS provider.",
                repairAction = RepairAction.RESTART_VPN
            )
            !env.vpnDesiredActive || !env.blockAdultSites || !env.blockAdultKeywords ||
                !env.blockAdultTlds || !env.enforceSafeSearch -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.FAILED,
                detail = "One or more DNS/keyword/SafeSearch filter switches are disabled.",
                repairAction = RepairAction.ENABLE_PROTECTION_SETTINGS
            )
            else -> LayerHealthReport(
                id = LAYER_DNS_VPN,
                title = "DNS Firewall, Adult Sites & SafeSearch",
                state = LayerHealthState.ACTIVE,
                detail = buildString {
                    append("Local IPv4/IPv6 DNS interface established — adult domains, TLDs, and SafeSearch operational")
                    if (env.vpnLockdownVerified) {
                        append(" (Always-on + Lockdown verified).")
                    } else if (env.vpnAlwaysOnVerified) {
                        append(" (Always-on VPN verified).")
                    } else {
                        append(".")
                    }
                }
            )
        }

        // 2. Accessibility Service, Search Guard & Reels/Shorts/Explore Guard
        val accReport = when {
            !env.accessibilitySettingEnabled -> LayerHealthReport(
                id = LAYER_ACCESSIBILITY,
                title = "Accessibility, Search & Reels/Shorts Guard",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = "Accessibility Service permission is turned off in Android Settings.",
                repairAction = RepairAction.ENABLE_ACCESSIBILITY
            )
            !env.accessibilityServiceConnected -> LayerHealthReport(
                id = LAYER_ACCESSIBILITY,
                title = "Accessibility, Search & Reels/Shorts Guard",
                state = LayerHealthState.FAILED,
                detail = "Accessibility permission is enabled in Settings, but Android unbound or stopped the service.",
                repairAction = RepairAction.REBIND_ACCESSIBILITY
            )
            else -> LayerHealthReport(
                id = LAYER_ACCESSIBILITY,
                title = "Accessibility, Search & Reels/Shorts Guard",
                state = LayerHealthState.ACTIVE,
                detail = "Connected — search, URL, NSFW toggle & Reels/Shorts/Explore guards running."
            )
        }

        // 3. AI Social Shield + Strict AI Mode + On-Device Visual Sampling
        val aiReport = when {
            !env.accessibilitySettingEnabled -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = "Requires Accessibility Service permission to inspect visible feeds.",
                repairAction = RepairAction.ENABLE_ACCESSIBILITY
            )
            !env.accessibilityServiceConnected -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.FAILED,
                detail = "Accessibility service disconnected — AI feed filtering cannot inspect cards.",
                repairAction = RepairAction.REBIND_ACCESSIBILITY
            )
            !env.aiSocialShieldEnabled || !env.strictSocialAiMode -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.FAILED,
                detail = if (!env.aiSocialShieldEnabled) {
                    "AI Social Media Content Shield setting is disabled."
                } else {
                    "Strict AI Content Filtering mode is disabled."
                },
                repairAction = RepairAction.ENABLE_PROTECTION_SETTINGS
            )
            !env.visualSamplingSupported || env.visualAnalysisState == VisionRuntimeState.UNAVAILABLE -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.UNAVAILABLE,
                detail = env.lastVisualAnalysisError
                    ?: "Caption & metadata AI is running, but on-device visual frame sampling requires Android 11+ with Accessibility screenshot access."
            )
            env.visualAnalysisState == VisionRuntimeState.FAILED -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.FAILED,
                detail = env.lastVisualAnalysisError
                    ?: "On-device visual analyzer encountered repeated runtime failures.",
                repairAction = RepairAction.REBIND_ACCESSIBILITY
            )
            !env.onDeviceVisualSamplingEnabled -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.FAILED,
                detail = "On-Device Visual Sampling setting is disabled.",
                repairAction = RepairAction.ENABLE_PROTECTION_SETTINGS
            )
            else -> LayerHealthReport(
                id = LAYER_AI_SOCIAL,
                title = "AI Social Shield & Visual Sampling",
                state = LayerHealthState.ACTIVE,
                detail = "Strict AI classifier, ML Kit OCR/image labeling & visual frame sampling active on-device."
            )
        }

        // 4. Anti-Bypass & Device Admin System Guard
        val adminReport = when {
            !env.deviceAdminActive -> LayerHealthReport(
                id = LAYER_ANTI_BYPASS_ADMIN,
                title = "Anti-Bypass & System Guard",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = "Device Admin permission is inactive — Anti-Tamper & System Guard incomplete.",
                repairAction = RepairAction.ENABLE_DEVICE_ADMIN
            )
            !env.antiBypassActive -> LayerHealthReport(
                id = LAYER_ANTI_BYPASS_ADMIN,
                title = "Anti-Bypass & System Guard",
                state = LayerHealthState.FAILED,
                detail = "Strict anti-bypass guard state is disarmed.",
                repairAction = RepairAction.ENABLE_PROTECTION_SETTINGS
            )
            else -> LayerHealthReport(
                id = LAYER_ANTI_BYPASS_ADMIN,
                title = "Anti-Bypass & System Guard",
                state = LayerHealthState.ACTIVE,
                detail = "Device Admin, Incognito/DoH/VPN/Cloner anti-bypass & tamper checks active."
            )
        }

        // 5. Notification & Background Survival Readiness
        val oemLabel = env.oemManufacturerName.trim()
            .takeIf { it.isNotEmpty() }
            ?.replaceFirstChar { it.uppercase() }
            ?: "this device"
        val bgReport = when {
            env.sdkInt >= 33 && !env.notificationGranted -> LayerHealthReport(
                id = LAYER_BACKGROUND_ALERTS,
                title = "Background Survival & Alerts",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = "Notification permission is denied — background repair alerts cannot be shown.",
                repairAction = RepairAction.GRANT_NOTIFICATION
            )
            env.backgroundRestrictedByOs -> LayerHealthReport(
                id = LAYER_BACKGROUND_ALERTS,
                title = "Background Survival & Alerts",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = "Android or $oemLabel background restriction is blocking Aegis Shield. Set Battery to Unrestricted in App Info.",
                repairAction = RepairAction.IGNORE_BATTERY_OPTIMIZATION
            )
            !env.batteryOptimizationIgnored -> LayerHealthReport(
                id = LAYER_BACKGROUND_ALERTS,
                title = "Background Survival & Alerts",
                state = LayerHealthState.NEEDS_PERMISSION,
                detail = if (env.hasAggressiveOemBatteryPolicy) {
                    "Battery optimization is still restricting Aegis Shield. On $oemLabel devices, also allow Unrestricted battery / Auto-start in system settings."
                } else {
                    "Battery optimization is still restricting Aegis Shield in the background."
                },
                repairAction = RepairAction.IGNORE_BATTERY_OPTIMIZATION
            )
            else -> LayerHealthReport(
                id = LAYER_BACKGROUND_ALERTS,
                title = "Background Survival & Alerts",
                state = LayerHealthState.ACTIVE,
                detail = if (env.hasAggressiveOemBatteryPolicy) {
                    "Android battery exemption granted. If $oemLabel pauses background services, also allow Auto-start / Unrestricted battery in device settings."
                } else {
                    "Unrestricted battery & status alert permissions granted."
                }
            )
        }

        val layers = listOf(dnsReport, accReport, aiReport, adminReport, bgReport)
        val failedLayers = layers.filter {
            it.state == LayerHealthState.FAILED || it.state == LayerHealthState.UNAVAILABLE
        }
        val startingLayers = layers.filter { it.state == LayerHealthState.STARTING }
        val permissionLayers = layers.filter { it.state == LayerHealthState.NEEDS_PERMISSION }
        val activeCount = layers.count { it.state == LayerHealthState.ACTIVE }
        val allLayersActive = activeCount == layers.size && env.totalProtectionEnabled

        val headline = when {
            allLayersActive -> MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE
            failedLayers.isNotEmpty() -> MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION
            startingLayers.isNotEmpty() -> MasterProtectionHeadline.COMPLETE_PROTECTION_SETUP
            !env.totalProtectionEnabled && !env.setupInitiated && permissionLayers.isNotEmpty() ->
                MasterProtectionHeadline.READY_TO_PROTECT
            permissionLayers.isNotEmpty() -> MasterProtectionHeadline.COMPLETE_PROTECTION_SETUP
            !env.totalProtectionEnabled -> MasterProtectionHeadline.READY_TO_PROTECT
            else -> MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE
        }

        val primaryCta = when {
            headline == MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE -> "TOTAL PROTECTION ACTIVE"
            startingLayers.isNotEmpty() && failedLayers.isEmpty() -> "STARTING PROTECTION..."
            headline == MasterProtectionHeadline.COMPLETE_PROTECTION_SETUP -> "COMPLETE PROTECTION SETUP"
            headline == MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION -> "REPAIR PROTECTION"
            else -> "ONE-TAP TOTAL PROTECTION"
        }

        val firstRepair = failedLayers.firstOrNull { it.repairAction != null }?.repairAction
            ?: permissionLayers.firstOrNull()?.repairAction

        return UnifiedProtectionStatus(
            headline = headline,
            primaryCtaLabel = primaryCta,
            layers = layers,
            missingPermissions = missingPermissions,
            failedLayers = failedLayers,
            nextMissingPermission = missingPermissions.firstOrNull(),
            firstRepairAction = firstRepair,
            activeLayerCount = activeCount,
            totalLayerCount = layers.size,
            isTotalProtectionActive = allLayersActive
        )
    }
}
