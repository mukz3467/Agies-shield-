package com.example.ui.viewmodel

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.BlockEventEntity
import com.example.data.local.CustomRuleEntity
import com.example.data.local.PlatformRuleEntity
import com.example.data.model.DnsProvider
import com.example.data.model.ProtectedPlatform
import com.example.data.prefs.AegisSettings
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.engine.FilterMatchResult
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.ai.VisionRuntimeState
import com.example.engine.protection.MasterProtectionHeadline
import com.example.engine.protection.NetworkBypassMonitor
import com.example.engine.protection.NetworkBypassState
import com.example.engine.protection.OnboardingSessionGuard
import com.example.engine.protection.PermissionStep
import com.example.engine.protection.ProtectionCooldownEvaluation
import com.example.engine.protection.ProtectionCooldownManager
import com.example.engine.protection.ProtectionEnvironmentSnapshot
import com.example.engine.protection.ProtectionStatusManager
import com.example.engine.protection.RepairAction
import com.example.engine.protection.UnifiedProtectionStatus
import com.example.engine.video.LocalVideoLibraryScanner
import com.example.service.AegisAccessibilityService
import com.example.service.AegisVpnService
import com.example.service.BatterySurvivalStatus
import com.example.service.SystemGuardChecker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PlatformUiItem(
    val platform: ProtectedPlatform,
    val enabled: Boolean,
    val blocksCount: Int,
    val installed: Boolean
)

sealed interface ProtectionUiCommand {
    data class LaunchPermissionStep(val step: PermissionStep) : ProtectionUiCommand
    data object OpenBatterySettings : ProtectionUiCommand
    data object OpenAlwaysOnVpnSettings : ProtectionUiCommand
    data object ConfirmDeactivateAfterCooldown : ProtectionUiCommand
}

data class AegisUiState(
    val settings: AegisSettings = AegisSettings(),
    val isNotificationGranted: Boolean = true,
    val isVpnConsentGranted: Boolean = false,
    val isVpnStarting: Boolean = false,
    val isVpnRunning: Boolean = false,
    val isVpnInterfaceEstablished: Boolean = false,
    val isDnsOperational: Boolean = true,
    val lastVpnError: String? = null,
    val dnsRequestsReceived: Long = 0L,
    val dnsRequestsBlocked: Long = 0L,
    val dnsRequestsForwarded: Long = 0L,
    val dnsErrorsCount: Long = 0L,
    val isAccessibilitySettingEnabled: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val isDeviceAdminActive: Boolean = false,
    val isBatteryOptimizationIgnored: Boolean = false,
    val visualAnalysisState: VisionRuntimeState = if (Build.VERSION.SDK_INT >= 30) {
        VisionRuntimeState.READY
    } else {
        VisionRuntimeState.UNAVAILABLE
    },
    val lastVisualAnalysisError: String? = null,
    val visualFramesAnalyzed: Long = 0L,
    val protectionStatus: UnifiedProtectionStatus = ProtectionStatusManager.evaluate(
        ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = false,
            setupInitiated = false,
            notificationGranted = true,
            vpnConsentGranted = false,
            vpnStarting = false,
            vpnRunning = false,
            vpnInterfaceEstablished = false,
            dnsOperational = true,
            accessibilitySettingEnabled = false,
            accessibilityServiceConnected = false,
            deviceAdminActive = false,
            batteryOptimizationIgnored = false,
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            vpnDesiredActive = false,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true,
            antiBypassActive = false
        )
    ),
    val cooldownEvaluation: ProtectionCooldownEvaluation = ProtectionCooldownManager.evaluate(
        record = com.example.engine.protection.ProtectionOffCooldownRecord(),
        nowWallMs = 0L,
        nowElapsedMs = 0L
    ),
    val setupWizardVisible: Boolean = false,
    val setupPaused: Boolean = false,
    val platforms: List<PlatformUiItem> = emptyList(),
    val customRules: List<CustomRuleEntity> = emptyList(),
    val recentBlocks: List<BlockEventEntity> = emptyList(),
    val totalBlockedCount: Int = 0,
    val aiBlockedCount: Int = 0,
    val aiSuspiciousCount: Int = 0,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val testQueryInput: String = "",
    val testQueryResult: FilterMatchResult? = null,
    val statusBannerMessage: String? = null
) {
    val isAccessibilityEnabled: Boolean
        get() = isAccessibilityConnected || isAccessibilitySettingEnabled

    val activePlatformsCount: Int
        get() = platforms.count { it.enabled }

    val activeDefenseLayers: Int
        get() = protectionStatus.activeLayerCount

    val isTotalProtectionActive: Boolean
        get() = protectionStatus.isTotalProtectionActive

    val isAiSocialShieldActive: Boolean
        get() = isAccessibilityConnected && settings.aiSocialShieldEnabled

    val cleanStreakDurationMs: Long
        get() = if (settings.streakStartMs > 0L) {
            (nowEpochMs - settings.streakStartMs).coerceAtLeast(0L)
        } else {
            0L
        }

    val cleanStreakFormatted: String
        get() {
            val totalMinutes = cleanStreakDurationMs / 60_000L
            val days = totalMinutes / (60 * 24)
            val hours = (totalMinutes % (60 * 24)) / 60
            val mins = totalMinutes % 60
            return when {
                days > 0 -> "${days}d ${hours}h"
                hours > 0 -> "${hours}h ${mins}m"
                else -> "${mins}m"
            }
        }
}

class AegisViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = AegisRepository.getInstance(application)

    private val _uiCommands = MutableSharedFlow<ProtectionUiCommand>(extraBufferCapacity = 8)
    val uiCommands: SharedFlow<ProtectionUiCommand> = _uiCommands.asSharedFlow()

    private val wallClockTick = MutableStateFlow(System.currentTimeMillis())
    private val elapsedClockTick = MutableStateFlow(SystemClock.elapsedRealtime())

    private val notificationGrantedFlow = MutableStateFlow(
        SystemGuardChecker.isNotificationPermissionGranted(application)
    )
    private val vpnConsentGrantedFlow = MutableStateFlow(
        SystemGuardChecker.isVpnConsentGranted(application)
    )
    private val accessibilitySettingFlow = MutableStateFlow(
        SystemGuardChecker.isAccessibilitySettingEnabledOnly(application)
    )
    private val deviceAdminActiveFlow = MutableStateFlow(
        SystemGuardChecker.isDeviceAdminActive(application)
    )
    private val batteryStatusFlow = MutableStateFlow(
        SystemGuardChecker.inspectBatterySurvivalStatus(application)
    )
    private val mediaLibraryPermissionFlow = MutableStateFlow(
        LocalVideoLibraryScanner.hasVideoLibraryPermission(application)
    )
    private val setupWizardVisibleFlow = MutableStateFlow(false)
    private val setupPausedFlow = MutableStateFlow(false)

    private val installedMapFlow = MutableStateFlow(scanInstalledPlatforms())
    private val testQueryFlow = MutableStateFlow("")
    private val bannerFlow = MutableStateFlow<String?>(null)

    private var lastCheckpointElapsedMs: Long = 0L

    private val aiMetricsFlow = combine(
        repository.aiBlockedCountFlow,
        repository.aiSuspiciousCountFlow
    ) { blocked, suspicious -> blocked to suspicious }

    private val coreDataFlow = combine(
        repository.settingsFlow,
        repository.platformRulesFlow,
        repository.customRulesFlow,
        repository.recentBlockEventsFlow,
        repository.totalBlockedCountFlow
    ) { settings, platformRules, customRules, recentBlocks, totalBlocked ->
        CoreDataBundle(settings, platformRules, customRules, recentBlocks, totalBlocked)
    }

    private val vpnCountersFlow = combine(
        AegisVpnService.dnsRequestsReceived,
        AegisVpnService.dnsRequestsBlocked,
        AegisVpnService.dnsRequestsForwarded,
        AegisVpnService.dnsErrorsCount
    ) { recv, blocked, forwarded, errors ->
        DnsCountersBundle(recv, blocked, forwarded, errors)
    }

    private val vpnStatusFlow = combine(
        AegisVpnService.isStarting,
        AegisVpnService.isRunning,
        AegisVpnService.isInterfaceEstablished,
        AegisVpnService.dnsOperational,
        AegisVpnService.lastVpnError
    ) { starting, running, established, dnsOp, error ->
        VpnStatusBundle(starting, running, established, dnsOp, error)
    }

    private val visionTelemetryFlow = combine(
        OnDeviceVisionAnalyzer.runtimeState,
        OnDeviceVisionAnalyzer.lastError,
        OnDeviceVisionAnalyzer.framesAnalyzedCount
    ) { state, err, frames ->
        VisionTelemetryBundle(state, err, frames)
    }

    private val vpnTelemetryFlow = combine(
        vpnStatusFlow,
        vpnCountersFlow,
        vpnConsentGrantedFlow,
        visionTelemetryFlow,
        NetworkBypassMonitor.state
    ) { status, counters, consent, vision, netBypass ->
        VpnTelemetryBundle(
            vpnStarting = status.vpnStarting,
            vpnRunning = status.vpnRunning,
            vpnInterfaceEstablished = status.vpnInterfaceEstablished,
            dnsOperational = status.dnsOperational,
            lastVpnError = status.lastVpnError,
            vpnConsentGranted = consent,
            dnsRequestsReceived = counters.received,
            dnsRequestsBlocked = counters.blocked,
            dnsRequestsForwarded = counters.forwarded,
            dnsErrorsCount = counters.errors,
            visualAnalysisState = vision.runtimeState,
            lastVisualAnalysisError = vision.lastError,
            visualFramesAnalyzed = vision.framesAnalyzed,
            networkBypassState = netBypass
        )
    }

    private val batteryAndMediaPermissionFlow = combine(
        batteryStatusFlow,
        mediaLibraryPermissionFlow
    ) { batteryStatus, mediaLibraryGranted ->
        batteryStatus to mediaLibraryGranted
    }

    private val permissionStateFlow = combine(
        notificationGrantedFlow,
        accessibilitySettingFlow,
        AegisAccessibilityService.isConnected,
        deviceAdminActiveFlow,
        batteryAndMediaPermissionFlow
    ) { notif, accSetting, accConn, admin, batteryAndMedia ->
        PermissionStateBundle(
            notificationGranted = notif,
            accessibilitySettingEnabled = accSetting || accConn,
            accessibilityConnected = accConn,
            deviceAdminActive = admin,
            batteryStatus = batteryAndMedia.first,
            mediaLibraryPermissionGranted = batteryAndMedia.second
        )
    }

    private val uiExtrasFlow = combine(
        wallClockTick,
        elapsedClockTick,
        testQueryFlow,
        bannerFlow,
        aiMetricsFlow
    ) { nowWallMs, nowElapsedMs, testQuery, banner, aiMetrics ->
        UiExtrasBundle(
            nowEpochMs = nowWallMs,
            nowElapsedMs = nowElapsedMs,
            testQuery = testQuery,
            banner = banner,
            aiBlockedCount = aiMetrics.first,
            aiSuspiciousCount = aiMetrics.second
        )
    }

    private val wizardStateFlow = combine(
        setupWizardVisibleFlow,
        setupPausedFlow,
        installedMapFlow
    ) { visible, paused, installed ->
        WizardBundle(visible, paused, installed)
    }

    val uiState: StateFlow<AegisUiState> = combine(
        coreDataFlow,
        vpnTelemetryFlow,
        permissionStateFlow,
        uiExtrasFlow,
        wizardStateFlow
    ) { core, vpn, perms, extras, wizard ->
        val settings = core.settings
        val env = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = settings.totalProtectionEnabled,
            setupInitiated = settings.setupInitiated,
            sdkInt = Build.VERSION.SDK_INT,
            notificationGranted = perms.notificationGranted,
            vpnConsentGranted = vpn.vpnConsentGranted,
            vpnStarting = vpn.vpnStarting,
            vpnRunning = vpn.vpnRunning,
            vpnInterfaceEstablished = vpn.vpnInterfaceEstablished,
            dnsOperational = vpn.dnsOperational,
            lastVpnError = vpn.lastVpnError,
            accessibilitySettingEnabled = perms.accessibilitySettingEnabled,
            accessibilityServiceConnected = perms.accessibilityConnected,
            deviceAdminActive = perms.deviceAdminActive,
            batteryOptimizationIgnored = perms.batteryStatus.isIgnoringBatteryOptimizations,
            mediaLibraryPermissionGranted = perms.mediaLibraryPermissionGranted,
            backgroundRestrictedByOs = perms.batteryStatus.isBackgroundRestricted,
            hasAggressiveOemBatteryPolicy = perms.batteryStatus.hasAggressiveOemBatteryPolicy,
            oemManufacturerName = perms.batteryStatus.manufacturerName,
            blockAdultSites = settings.blockAdultSites,
            blockAdultKeywords = settings.blockAdultKeywords,
            blockAdultTlds = settings.blockAdultTlds,
            enforceSafeSearch = settings.enforceSafeSearch,
            vpnDesiredActive = settings.vpnDesiredActive,
            aiSocialShieldEnabled = settings.aiSocialShieldEnabled,
            strictSocialAiMode = settings.strictSocialAiMode,
            onDeviceVisualSamplingEnabled = settings.onDeviceVisualSamplingEnabled,
            visualSamplingSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            visualAnalysisState = vpn.visualAnalysisState,
            lastVisualAnalysisError = vpn.lastVisualAnalysisError,
            antiBypassActive = settings.isVaultLocked || settings.totalProtectionEnabled,
            externalVpnConflictActive = vpn.networkBypassState.externalVpnConflictActive,
            privateDnsBypassHost = vpn.networkBypassState.privateDnsBypassHost,
            httpProxyBypassHost = vpn.networkBypassState.httpProxyBypassHost,
            vpnAlwaysOnVerified = vpn.networkBypassState.vpnAlwaysOnVerified,
            vpnLockdownVerified = vpn.networkBypassState.vpnLockdownVerified
        )

        val protectionStatus = ProtectionStatusManager.evaluate(env)
        val cooldownEval = ProtectionCooldownManager.evaluate(
            record = settings.protectionOffCooldown,
            nowWallMs = extras.nowEpochMs,
            nowElapsedMs = extras.nowElapsedMs
        )

        val ruleByKey = core.platformRules.associateBy { it.platformKey }
        val platformItems = ProtectedPlatform.entries.map { platform ->
            val entity = ruleByKey[platform.key]
            PlatformUiItem(
                platform = platform,
                enabled = if (settings.totalProtectionEnabled || settings.permanentLockEnabled) {
                    true
                } else {
                    entity?.enabled ?: true
                },
                blocksCount = entity?.blocksCount ?: 0,
                installed = wizard.installedMap[platform.key] ?: false
            )
        }

        val testResult = if (extras.testQuery.trim().length >= 2) {
            ContentFilterEngine.evaluateSearchOrUrl(extras.testQuery)
        } else {
            null
        }

        AegisUiState(
            settings = settings,
            isNotificationGranted = perms.notificationGranted,
            isVpnConsentGranted = vpn.vpnConsentGranted,
            isVpnStarting = vpn.vpnStarting,
            isVpnRunning = vpn.vpnRunning,
            isVpnInterfaceEstablished = vpn.vpnInterfaceEstablished,
            isDnsOperational = vpn.dnsOperational,
            lastVpnError = vpn.lastVpnError,
            dnsRequestsReceived = vpn.dnsRequestsReceived,
            dnsRequestsBlocked = vpn.dnsRequestsBlocked,
            dnsRequestsForwarded = vpn.dnsRequestsForwarded,
            dnsErrorsCount = vpn.dnsErrorsCount,
            isAccessibilitySettingEnabled = perms.accessibilitySettingEnabled,
            isAccessibilityConnected = perms.accessibilityConnected,
            isDeviceAdminActive = perms.deviceAdminActive,
            isBatteryOptimizationIgnored = perms.batteryStatus.isUnrestrictedInAndroid,
            visualAnalysisState = vpn.visualAnalysisState,
            lastVisualAnalysisError = vpn.lastVisualAnalysisError,
            visualFramesAnalyzed = vpn.visualFramesAnalyzed,
            protectionStatus = protectionStatus,
            cooldownEvaluation = cooldownEval,
            setupWizardVisible = wizard.wizardVisible,
            setupPaused = wizard.setupPaused,
            platforms = platformItems,
            customRules = core.customRules,
            recentBlocks = core.recentBlocks,
            totalBlockedCount = core.totalBlocked,
            aiBlockedCount = extras.aiBlockedCount,
            aiSuspiciousCount = extras.aiSuspiciousCount,
            nowEpochMs = extras.nowEpochMs,
            testQueryInput = extras.testQuery,
            testQueryResult = testResult,
            statusBannerMessage = extras.banner
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AegisUiState()
    )

    init {
        // Reconcile persisted cooldown & start foreground-only UI ticker (1s when 96h countdown runs, else 30s)
        viewModelScope.launch {
            val initialSettings = repository.settingsFlow.first()
            if (initialSettings.protectionOffCooldown.hasActiveRecord) {
                repository.reconcileProtectionOffCooldownCheckpoint()
            }
            while (true) {
                val hasCountdown = uiState.value.settings.protectionOffCooldown.hasActiveRecord
                delay(if (hasCountdown) 1000L else 30_000L)
                val nowWall = System.currentTimeMillis()
                val nowElapsed = SystemClock.elapsedRealtime()
                wallClockTick.value = nowWall
                elapsedClockTick.value = nowElapsed
                if (hasCountdown && nowElapsed - lastCheckpointElapsedMs >= 60_000L) {
                    lastCheckpointElapsedMs = nowElapsed
                    repository.reconcileProtectionOffCooldownCheckpoint()
                }
            }
        }
    }

    /**
     * Re-evaluates every Android permission and service state honestly from OS APIs,
     * activates permission-ready protection settings, restarts VPN if permitted & armed,
     * and advances or closes the sequential permission wizard.
     */
    fun refreshSystemGuardStatuses() {
        val ctx = getApplication<Application>()
        val notifGranted = SystemGuardChecker.isNotificationPermissionGranted(ctx)
        val vpnConsent = SystemGuardChecker.isVpnConsentGranted(ctx)
        val accSetting = SystemGuardChecker.isAccessibilitySettingEnabledOnly(ctx)
        val accConnected = AegisAccessibilityService.isConnected.value
        val adminActive = SystemGuardChecker.isDeviceAdminActive(ctx)
        val batteryStatus = SystemGuardChecker.inspectBatterySurvivalStatus(ctx)
        val mediaLibraryGranted = LocalVideoLibraryScanner.hasVideoLibraryPermission(ctx)

        notificationGrantedFlow.value = notifGranted
        vpnConsentGrantedFlow.value = vpnConsent
        accessibilitySettingFlow.value = accSetting || accConnected
        deviceAdminActiveFlow.value = adminActive
        batteryStatusFlow.value = batteryStatus
        mediaLibraryPermissionFlow.value = mediaLibraryGranted
        installedMapFlow.value = scanInstalledPlatforms()

        // If user returned to Aegis Shield outside an active setup wizard, lift temporary onboarding suspension
        if (!setupWizardVisibleFlow.value) {
            OnboardingSessionGuard.endOnboardingSession()
        }

        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        wallClockTick.value = nowWall
        elapsedClockTick.value = nowElapsed

        viewModelScope.launch {
            val settings = repository.settingsFlow.first()
            if (settings.protectionOffCooldown.hasActiveRecord) {
                repository.reconcileProtectionOffCooldownCheckpoint()
                lastCheckpointElapsedMs = nowElapsed
            }

            val wizardActive = setupWizardVisibleFlow.value && !setupPausedFlow.value
            val shouldCoordinateProtection = settings.totalProtectionEnabled ||
                settings.setupInitiated ||
                wizardActive

            if (shouldCoordinateProtection) {
                val netState = NetworkBypassMonitor.refreshNow(ctx)
                if (vpnConsent && !AegisVpnService.isRunning.value && !netState.externalVpnConflictActive) {
                    AegisVpnService.start(ctx)
                }
                if (settings.totalProtectionEnabled) {
                    LocalVideoLibraryScanner.scheduleIncrementalScanIfPermitted(ctx)
                }

                val env = buildLiveEnvSnapshot(
                    settings = settings,
                    notifGranted = notifGranted,
                    vpnConsent = vpnConsent,
                    accSetting = accSetting || accConnected,
                    accConnected = accConnected,
                    adminActive = adminActive,
                    batteryStatus = batteryStatus,
                    mediaLibraryGranted = mediaLibraryGranted
                )
                val plan = ProtectionStatusManager.buildValidatedActivationPlan(env)
                val missing = ProtectionStatusManager.computeMissingPermissions(env)
                val allPermissionsGranted = missing.isEmpty()

                repository.activateTotalProtectionWithValidatedPlan(
                    plan = plan,
                    allPermissionsGranted = allPermissionsGranted
                )

                val postStatus = ProtectionStatusManager.evaluate(
                    env.copy(
                        totalProtectionEnabled = allPermissionsGranted ||
                            plan.canEnableAiAndFeedShields ||
                            plan.canEnableVpnDesiredActive,
                        vpnDesiredActive = plan.canEnableVpnDesiredActive,
                        aiSocialShieldEnabled = if (plan.canEnableAiAndFeedShields) true else settings.aiSocialShieldEnabled,
                        strictSocialAiMode = if (plan.canEnableAiAndFeedShields) true else settings.strictSocialAiMode,
                        onDeviceVisualSamplingEnabled = if (plan.canEnableVisualSamplingSetting) true else settings.onDeviceVisualSamplingEnabled,
                        antiBypassActive = plan.canEnableAntiBypassLock || settings.totalProtectionEnabled
                    )
                )

                if (postStatus.isTotalProtectionActive) {
                    SystemGuardChecker.clearAttentionNotification(ctx)
                }

                if (allPermissionsGranted) {
                    OnboardingSessionGuard.endOnboardingSession()
                }

                if (wizardActive && allPermissionsGranted) {
                    setupWizardVisibleFlow.value = false
                    setupPausedFlow.value = false
                    showBanner(
                        if (postStatus.isTotalProtectionActive) {
                            "TOTAL PROTECTION ACTIVE — ALL LAYERS VERIFIED"
                        } else {
                            "PERMISSIONS GRANTED — CHECKING SERVICES"
                        }
                    )
                }
            }
        }
    }

    /**
     * Primary ONE-TAP TOTAL PROTECTION home button click handler.
     */
    fun onCentralProtectionPrimaryClick() {
        val current = uiState.value
        if (current.cooldownEvaluation.isExpiredReadyToDeactivate) {
            viewModelScope.launch {
                _uiCommands.emit(ProtectionUiCommand.ConfirmDeactivateAfterCooldown)
            }
            return
        }

        val status = current.protectionStatus
        when {
            status.missingPermissions.isNotEmpty() -> beginOrResumeUnifiedSetup()
            status.failedLayers.isNotEmpty() -> {
                val repair = status.firstRepairAction
                if (repair != null) {
                    requestRepairAction(repair)
                } else {
                    reconcileAndActivateAvailableSettings()
                }
            }
            !current.settings.totalProtectionEnabled -> beginOrResumeUnifiedSetup()
            else -> {
                reconcileAndActivateAvailableSettings()
                showBanner("TOTAL PROTECTION ACTIVE — ALL LAYERS VERIFIED")
            }
        }
    }

    fun beginOrResumeUnifiedSetup() {
        setupPausedFlow.value = false
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            repository.setSetupInitiated(true)
            reconcileAndActivateAvailableSettingsInternal()
            val env = buildLiveEnvSnapshot(repository.settingsFlow.first())
            val missing = ProtectionStatusManager.computeMissingPermissions(env)
            if (missing.isEmpty()) {
                OnboardingSessionGuard.endOnboardingSession()
                setupWizardVisibleFlow.value = false
                if (env.vpnConsentGranted && !AegisVpnService.isRunning.value) {
                    AegisVpnService.start(ctx)
                }
                showBanner("All required permissions granted")
            } else {
                OnboardingSessionGuard.beginOnboardingSession()
                setupWizardVisibleFlow.value = true
            }
        }
    }

    fun continueCurrentWizardStep() {
        val step = uiState.value.protectionStatus.nextMissingPermission
        if (step == null) {
            OnboardingSessionGuard.endOnboardingSession()
            setupWizardVisibleFlow.value = false
            refreshSystemGuardStatuses()
            return
        }
        OnboardingSessionGuard.markPermissionPromptLaunched(step)
        viewModelScope.launch {
            if (step == PermissionStep.ACCESSIBILITY) {
                repository.setAccessibilityDisclosureAccepted(true)
            }
            _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(step))
        }
    }

    fun pauseUnifiedSetup() {
        setupPausedFlow.value = true
        setupWizardVisibleFlow.value = false
        OnboardingSessionGuard.endOnboardingSession()
        reconcileAndActivateAvailableSettings()
        showBanner("Setup paused — tap COMPLETE PROTECTION SETUP anytime")
    }

    fun requestRepairAction(action: RepairAction) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            when (action) {
                RepairAction.GRANT_NOTIFICATION -> {
                    OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.NOTIFICATIONS)
                    _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(PermissionStep.NOTIFICATIONS))
                }
                RepairAction.GRANT_VPN -> {
                    OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.VPN_CONSENT)
                    _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(PermissionStep.VPN_CONSENT))
                }
                RepairAction.RESTART_VPN -> {
                    if (SystemGuardChecker.isVpnConsentGranted(ctx)) {
                        AegisVpnService.start(ctx)
                        showBanner("Restarting Local DNS Firewall VPN...")
                    } else {
                        OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.VPN_CONSENT)
                        _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(PermissionStep.VPN_CONSENT))
                    }
                }
                RepairAction.ENABLE_ACCESSIBILITY, RepairAction.REBIND_ACCESSIBILITY -> {
                    OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.ACCESSIBILITY)
                    repository.setAccessibilityDisclosureAccepted(true)
                    _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(PermissionStep.ACCESSIBILITY))
                }
                RepairAction.ENABLE_DEVICE_ADMIN -> {
                    OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.DEVICE_ADMIN)
                    _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(PermissionStep.DEVICE_ADMIN))
                }
                RepairAction.IGNORE_BATTERY_OPTIMIZATION -> {
                    OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.BATTERY_OPTIMIZATION)
                    _uiCommands.emit(ProtectionUiCommand.LaunchPermissionStep(PermissionStep.BATTERY_OPTIMIZATION))
                }
                RepairAction.ENABLE_PROTECTION_SETTINGS -> {
                    reconcileAndActivateAvailableSettingsInternal()
                    showBanner("Protection settings verified and re-enabled")
                }
            }
        }
    }

    fun onPermissionStepCallback(step: PermissionStep, grantedHint: Boolean? = null) {
        val ctx = getApplication<Application>()
        when (step) {
            PermissionStep.VPN_CONSENT -> {
                if (grantedHint == true && SystemGuardChecker.isVpnConsentGranted(ctx)) {
                    AegisVpnService.start(ctx)
                }
            }
            PermissionStep.MEDIA_LIBRARY -> {
                val mediaGranted = LocalVideoLibraryScanner.hasVideoLibraryPermission(ctx)
                mediaLibraryPermissionFlow.value = mediaGranted
                if (mediaGranted) {
                    LocalVideoLibraryScanner.scheduleIncrementalScanIfPermitted(ctx, force = true)
                    showBanner("Saved-video protection enabled — local scan queued")
                } else {
                    showBanner("Video library access not granted — saved-video scanning is unavailable")
                }
            }
            PermissionStep.BATTERY_OPTIMIZATION -> {
                val realBattery = SystemGuardChecker.inspectBatterySurvivalStatus(ctx)
                if (!realBattery.isUnrestrictedInAndroid) {
                    val explanation = when {
                        realBattery.isBackgroundRestricted ->
                            "Background execution is still restricted by ${realBattery.displayManufacturerLabel}. Set Battery to Unrestricted in App Settings."
                        realBattery.hasAggressiveOemBatteryPolicy ->
                            "Battery exemption not granted yet. On ${realBattery.displayManufacturerLabel} devices, allow Unrestricted battery / Auto-start in system settings."
                        else ->
                            "Battery optimization is still enabled — allow Unrestricted battery for reliable background protection."
                    }
                    showBanner(explanation)
                }
            }
            else -> Unit
        }
        refreshSystemGuardStatuses()
    }

    fun openBatterySettingsFromAdvanced() {
        viewModelScope.launch {
            _uiCommands.emit(ProtectionUiCommand.OpenBatterySettings)
        }
    }

    fun openAlwaysOnVpnSettingsFromAdvanced() {
        viewModelScope.launch {
            _uiCommands.emit(ProtectionUiCommand.OpenAlwaysOnVpnSettings)
        }
    }

    fun requestProtectionOff96h() {
        viewModelScope.launch {
            val current = uiState.value.cooldownEvaluation
            if (current.isActive) {
                showBanner("96-hour protection countdown already running: ${current.formattedRemaining}")
                return@launch
            }
            if (current.isExpiredReadyToDeactivate) {
                showBanner("96-hour wait complete — you may now deactivate protection")
                return@launch
            }
            repository.startProtectionOffCooldown96h()
            wallClockTick.value = System.currentTimeMillis()
            elapsedClockTick.value = SystemClock.elapsedRealtime()
            showBanner("4-day (96h) Protection Off countdown started — protection stays active")
        }
    }

    fun cancelProtectionOff96h() {
        viewModelScope.launch {
            repository.cancelProtectionOffCooldown()
            showBanner("Protection Off countdown cancelled — Total Protection remains active")
        }
    }

    fun deactivateTotalProtectionImmediatelyForTesting() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            repository.disarmForUninstall()
            repository.deactivateTotalProtectionAfterCooldown()
            AegisVpnService.forceDeactivate(ctx)
            SystemGuardChecker.clearAttentionNotification(ctx)
            setupWizardVisibleFlow.value = false
            setupPausedFlow.value = false
            showBanner("Protection OFF (Test Mode) — you can uninstall anytime")
            delay(300L)
            refreshSystemGuardStatuses()
        }
    }

    fun deactivateTotalProtectionNow() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            if (!ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                val eval = ProtectionCooldownManager.evaluate(
                    record = repository.settingsFlow.first().protectionOffCooldown,
                    nowWallMs = System.currentTimeMillis(),
                    nowElapsedMs = SystemClock.elapsedRealtime()
                )
                if (!eval.isExpiredReadyToDeactivate) {
                    showBanner("Wait until the 96-hour countdown completes (${eval.formattedRemaining} left)")
                    return@launch
                }
            }
            repository.deactivateTotalProtectionAfterCooldown()
            AegisVpnService.forceDeactivate(ctx)
            SystemGuardChecker.clearAttentionNotification(ctx)
            setupWizardVisibleFlow.value = false
            setupPausedFlow.value = false
            showBanner("Total Protection deactivated — tap ONE-TAP TOTAL PROTECTION anytime")
            delay(350L)
            refreshSystemGuardStatuses()
        }
    }

    private fun reconcileAndActivateAvailableSettings() {
        viewModelScope.launch {
            reconcileAndActivateAvailableSettingsInternal()
        }
    }

    private suspend fun reconcileAndActivateAvailableSettingsInternal() {
        val settings = repository.settingsFlow.first()
        val env = buildLiveEnvSnapshot(settings)
        val plan = ProtectionStatusManager.buildValidatedActivationPlan(env)
        val missing = ProtectionStatusManager.computeMissingPermissions(env)
        repository.activateTotalProtectionWithValidatedPlan(
            plan = plan,
            allPermissionsGranted = missing.isEmpty()
        )
    }

    private fun buildLiveEnvSnapshot(
        settings: AegisSettings,
        notifGranted: Boolean = notificationGrantedFlow.value,
        vpnConsent: Boolean = vpnConsentGrantedFlow.value,
        accSetting: Boolean = accessibilitySettingFlow.value,
        accConnected: Boolean = AegisAccessibilityService.isConnected.value,
        adminActive: Boolean = deviceAdminActiveFlow.value,
        batteryStatus: BatterySurvivalStatus = batteryStatusFlow.value,
        mediaLibraryGranted: Boolean = mediaLibraryPermissionFlow.value
    ): ProtectionEnvironmentSnapshot {
        return ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = settings.totalProtectionEnabled,
            setupInitiated = settings.setupInitiated,
            sdkInt = Build.VERSION.SDK_INT,
            notificationGranted = notifGranted,
            vpnConsentGranted = vpnConsent,
            vpnStarting = AegisVpnService.isStarting.value,
            vpnRunning = AegisVpnService.isRunning.value,
            vpnInterfaceEstablished = AegisVpnService.isInterfaceEstablished.value,
            dnsOperational = AegisVpnService.dnsOperational.value,
            lastVpnError = AegisVpnService.lastVpnError.value,
            accessibilitySettingEnabled = accSetting || accConnected,
            accessibilityServiceConnected = accConnected,
            deviceAdminActive = adminActive,
            batteryOptimizationIgnored = batteryStatus.isIgnoringBatteryOptimizations,
            mediaLibraryPermissionGranted = mediaLibraryGranted,
            backgroundRestrictedByOs = batteryStatus.isBackgroundRestricted,
            hasAggressiveOemBatteryPolicy = batteryStatus.hasAggressiveOemBatteryPolicy,
            oemManufacturerName = batteryStatus.manufacturerName,
            blockAdultSites = settings.blockAdultSites,
            blockAdultKeywords = settings.blockAdultKeywords,
            blockAdultTlds = settings.blockAdultTlds,
            enforceSafeSearch = settings.enforceSafeSearch,
            vpnDesiredActive = settings.vpnDesiredActive,
            aiSocialShieldEnabled = settings.aiSocialShieldEnabled,
            strictSocialAiMode = settings.strictSocialAiMode,
            onDeviceVisualSamplingEnabled = settings.onDeviceVisualSamplingEnabled,
            visualSamplingSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            visualAnalysisState = OnDeviceVisionAnalyzer.runtimeState.value,
            lastVisualAnalysisError = OnDeviceVisionAnalyzer.lastError.value,
            antiBypassActive = settings.isVaultLocked || settings.totalProtectionEnabled,
            externalVpnConflictActive = NetworkBypassMonitor.state.value.externalVpnConflictActive,
            privateDnsBypassHost = NetworkBypassMonitor.state.value.privateDnsBypassHost,
            httpProxyBypassHost = NetworkBypassMonitor.state.value.httpProxyBypassHost,
            vpnAlwaysOnVerified = NetworkBypassMonitor.state.value.vpnAlwaysOnVerified,
            vpnLockdownVerified = NetworkBypassMonitor.state.value.vpnLockdownVerified
        )
    }

    private fun scanInstalledPlatforms(): Map<String, Boolean> {
        val ctx = getApplication<Application>()
        return ProtectedPlatform.entries.associate { platform ->
            platform.key to SystemGuardChecker.isPlatformInstalled(ctx, platform)
        }
    }

    fun selectDnsProvider(provider: DnsProvider) {
        viewModelScope.launch {
            repository.setDnsProvider(provider)
            if (AegisVpnService.isRunning.value) {
                AegisVpnService.start(getApplication())
            }
            showBanner("DNS Filter switched to ${provider.displayName}")
        }
    }

    fun addCustomRule(pattern: String, type: String) {
        viewModelScope.launch {
            val ok = repository.addCustomRule(pattern, type)
            if (ok) {
                showBanner("Rule armed immediately across all platforms")
            } else {
                showBanner("Enter a valid domain (e.g. site.com) or keyword (2+ chars)")
            }
        }
    }

    fun deleteCustomRule(id: Long) {
        if (uiState.value.settings.totalProtectionEnabled || uiState.value.settings.permanentLockEnabled) {
            showBanner("Total Protection active — request 96h cooldown to remove rules")
            return
        }
        viewModelScope.launch {
            repository.deleteCustomRule(id)
        }
    }

    fun updateCategoryFlags(
        adultSites: Boolean? = null,
        adultKeywords: Boolean? = null,
        adultTlds: Boolean? = null,
        safeSearch: Boolean? = null
    ) {
        val weakening = adultSites == false || adultKeywords == false ||
            adultTlds == false || safeSearch == false
        if (weakening && (uiState.value.settings.totalProtectionEnabled || uiState.value.settings.permanentLockEnabled)) {
            showBanner("Total Protection active — filters stay locked on")
            return
        }
        viewModelScope.launch {
            repository.updateCategoryFlags(adultSites, adultKeywords, adultTlds, safeSearch)
        }
    }

    fun updateTestQuery(query: String) {
        testQueryFlow.value = query
    }

    fun clearBlockHistory() {
        if (uiState.value.settings.totalProtectionEnabled || uiState.value.settings.permanentLockEnabled) {
            showBanner("Total Protection active — activity history stays protected")
            return
        }
        viewModelScope.launch {
            repository.clearBlockHistory()
            showBanner("Activity log cleared")
        }
    }

    fun setPinLock(pin: String) {
        viewModelScope.launch {
            repository.setPinLock(pin)
            showBanner("Security PIN Saved")
        }
    }

    fun verifyPin(pin: String): Boolean {
        return repository.verifyPin(pin, uiState.value.settings.pinHash)
    }

    fun resetStreak() {
        if (uiState.value.settings.totalProtectionEnabled || uiState.value.settings.permanentLockEnabled) {
            showBanner("Total Protection active — clean streak stays preserved")
            return
        }
        viewModelScope.launch {
            repository.resetStreak()
            wallClockTick.value = System.currentTimeMillis()
            showBanner("Clean streak reset — fresh start begins right now")
        }
    }

    fun setStrictSocialAiMode(enabled: Boolean) {
        viewModelScope.launch {
            repository.setStrictSocialAiMode(enabled)
            showBanner(
                if (enabled) {
                    "Strict AI Social Filter ON — uncertain recommendations prioritized for blocking"
                } else {
                    "Balanced AI Social Filter active"
                }
            )
        }
    }

    fun setOnDeviceVisualSampling(enabled: Boolean) {
        viewModelScope.launch {
            repository.setOnDeviceVisualSamplingEnabled(enabled)
            showBanner(
                if (enabled) {
                    "On-Device ML Kit Vision & OCR frame sampling enabled"
                } else {
                    "Text & metadata-only AI filtering active (Vision paused)"
                }
            )
        }
    }

    fun setBlockShortFormFeeds(enabled: Boolean) {
        viewModelScope.launch {
            repository.setBlockShortFormFeeds(enabled)
            showBanner(
                if (enabled) {
                    "Reels, Shorts & Explore Blocker ON — DMs & normal videos stay open"
                } else {
                    "Reels, Shorts & Explore Blocker paused"
                }
            )
        }
    }

    fun clearLiveDiagnostics() {
        com.example.engine.diagnostics.AegisLiveDiagnostics.clear()
        showBanner("Live diagnostic log cleared")
    }

    fun setUninstallPassword(password: String) {
        viewModelScope.launch {
            repository.setUninstallPassword(password)
            showBanner("Uninstall Gate password saved")
        }
    }

    fun startUninstallCooldown48h() {
        viewModelScope.launch {
            repository.startUninstallCooldown48h()
            wallClockTick.value = System.currentTimeMillis()
            showBanner("48-hour Uninstall Wait started (separate from 96h Protection Off)")
        }
    }

    fun cancelUninstallCooldown() {
        viewModelScope.launch {
            repository.cancelUninstallCooldown()
            wallClockTick.value = System.currentTimeMillis()
            showBanner("48-hour Uninstall Wait cancelled")
        }
    }

    fun disarmAntiUninstallForRemoval() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            if (!ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                val unlockAt = repository.settingsFlow.first().uninstallUnlockAtMs
                if (unlockAt <= 0L || unlockAt > System.currentTimeMillis()) {
                    showBanner("Complete the 48-hour Uninstall Wait before disarming")
                    return@launch
                }
            }
            repository.disarmForUninstall()
            repository.deactivateTotalProtectionAfterCooldown()
            AegisVpnService.forceDeactivate(ctx)
            SystemGuardChecker.clearAttentionNotification(ctx)
            showBanner("Ready to uninstall — turn off Device Admin (if active) and uninstall normally")
            delay(300L)
            refreshSystemGuardStatuses()
        }
    }

    fun showBanner(message: String) {
        bannerFlow.value = message
        viewModelScope.launch {
            delay(3200L)
            if (bannerFlow.value == message) {
                bannerFlow.value = null
            }
        }
    }

    private data class CoreDataBundle(
        val settings: AegisSettings,
        val platformRules: List<PlatformRuleEntity>,
        val customRules: List<CustomRuleEntity>,
        val recentBlocks: List<BlockEventEntity>,
        val totalBlocked: Int
    )

    private data class VpnStatusBundle(
        val vpnStarting: Boolean,
        val vpnRunning: Boolean,
        val vpnInterfaceEstablished: Boolean,
        val dnsOperational: Boolean,
        val lastVpnError: String?
    )

    private data class DnsCountersBundle(
        val received: Long,
        val blocked: Long,
        val forwarded: Long,
        val errors: Long
    )

    private data class VisionTelemetryBundle(
        val runtimeState: VisionRuntimeState,
        val lastError: String?,
        val framesAnalyzed: Long
    )

    private data class VpnTelemetryBundle(
        val vpnStarting: Boolean,
        val vpnRunning: Boolean,
        val vpnInterfaceEstablished: Boolean,
        val dnsOperational: Boolean,
        val lastVpnError: String?,
        val vpnConsentGranted: Boolean,
        val dnsRequestsReceived: Long,
        val dnsRequestsBlocked: Long,
        val dnsRequestsForwarded: Long,
        val dnsErrorsCount: Long,
        val visualAnalysisState: VisionRuntimeState,
        val lastVisualAnalysisError: String?,
        val visualFramesAnalyzed: Long,
        val networkBypassState: NetworkBypassState
    )

    private data class PermissionStateBundle(
        val notificationGranted: Boolean,
        val accessibilitySettingEnabled: Boolean,
        val accessibilityConnected: Boolean,
        val deviceAdminActive: Boolean,
        val batteryStatus: BatterySurvivalStatus,
        val mediaLibraryPermissionGranted: Boolean
    )

    private data class UiExtrasBundle(
        val nowEpochMs: Long,
        val nowElapsedMs: Long,
        val testQuery: String,
        val banner: String?,
        val aiBlockedCount: Int,
        val aiSuspiciousCount: Int
    )

    private data class WizardBundle(
        val wizardVisible: Boolean,
        val setupPaused: Boolean,
        val installedMap: Map<String, Boolean>
    )
}
