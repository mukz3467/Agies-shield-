package com.example.ui.viewmodel

import android.app.Application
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
import com.example.service.AegisAccessibilityService
import com.example.service.AegisVpnService
import com.example.service.SystemGuardChecker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PlatformUiItem(
    val platform: ProtectedPlatform,
    val enabled: Boolean,
    val blocksCount: Int,
    val installed: Boolean
)

data class AegisUiState(
    val settings: AegisSettings = AegisSettings(),
    val isVpnRunning: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val isDeviceAdminActive: Boolean = false,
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
    val activePlatformsCount: Int
        get() = platforms.count { it.enabled }

    val activeDefenseLayers: Int
        get() {
            var layers = 0
            if (isVpnRunning) layers++
            if (isAccessibilityEnabled) layers++
            if (isDeviceAdminActive) layers++
            return layers
        }

    val isFullyIronclad: Boolean
        get() = settings.permanentLockEnabled && isVpnRunning && isAccessibilityEnabled && isDeviceAdminActive

    val isAiSocialShieldActive: Boolean
        get() = isAccessibilityEnabled && settings.aiSocialShieldEnabled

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

    private val systemStatusTick = MutableStateFlow(System.currentTimeMillis())
    private val accessibilityEnabledFlow = MutableStateFlow(
        SystemGuardChecker.isAccessibilityEnabled(application)
    )
    private val deviceAdminActiveFlow = MutableStateFlow(
        SystemGuardChecker.isDeviceAdminActive(application)
    )
    private val installedMapFlow = MutableStateFlow(scanInstalledPlatforms())
    private val testQueryFlow = MutableStateFlow("")
    private val bannerFlow = MutableStateFlow<String?>(null)

    private val aiMetricsFlow = combine(
        repository.aiBlockedCountFlow,
        repository.aiSuspiciousCountFlow
    ) { blocked, suspicious ->
        blocked to suspicious
    }

    private val coreDataFlow = combine(
        repository.settingsFlow,
        repository.platformRulesFlow,
        repository.customRulesFlow,
        repository.recentBlockEventsFlow,
        repository.totalBlockedCountFlow
    ) { settings, platformRules, customRules, recentBlocks, totalBlocked ->
        CoreDataBundle(settings, platformRules, customRules, recentBlocks, totalBlocked)
    }

    private val liveSystemFlow = combine(
        AegisVpnService.isRunning,
        AegisAccessibilityService.isConnected,
        accessibilityEnabledFlow,
        deviceAdminActiveFlow,
        installedMapFlow
    ) { vpnRunning, accConnected, accSetting, adminActive, installedMap ->
        LiveSystemBundle(
            vpnRunning = vpnRunning,
            accessibilityEnabled = accConnected || accSetting,
            deviceAdminActive = adminActive,
            installedMap = installedMap
        )
    }

    private val uiExtrasFlow = combine(
        systemStatusTick,
        testQueryFlow,
        bannerFlow,
        aiMetricsFlow
    ) { nowMs, testQuery, banner, aiMetrics ->
        UiExtrasBundle(nowMs, testQuery, banner, aiMetrics.first, aiMetrics.second)
    }

    val uiState: StateFlow<AegisUiState> = combine(
        coreDataFlow,
        liveSystemFlow,
        uiExtrasFlow
    ) { core, sys, extras ->
        val ruleByKey = core.platformRules.associateBy { it.platformKey }
        val platformItems = ProtectedPlatform.entries.map { platform ->
            val entity = ruleByKey[platform.key]
            PlatformUiItem(
                platform = platform,
                enabled = if (core.settings.permanentLockEnabled) true else (entity?.enabled ?: true),
                blocksCount = entity?.blocksCount ?: 0,
                installed = sys.installedMap[platform.key] ?: false
            )
        }

        val testResult = if (extras.testQuery.trim().length >= 2) {
            ContentFilterEngine.evaluateSearchOrUrl(extras.testQuery)
        } else {
            null
        }

        AegisUiState(
            settings = core.settings,
            isVpnRunning = sys.vpnRunning,
            isAccessibilityEnabled = sys.accessibilityEnabled,
            isDeviceAdminActive = sys.deviceAdminActive,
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
        viewModelScope.launch {
            while (true) {
                delay(30_000L)
                systemStatusTick.value = System.currentTimeMillis()
            }
        }
    }

    fun refreshSystemGuardStatuses() {
        val ctx = getApplication<Application>()
        accessibilityEnabledFlow.value = SystemGuardChecker.isAccessibilityEnabled(ctx)
        deviceAdminActiveFlow.value = SystemGuardChecker.isDeviceAdminActive(ctx)
        installedMapFlow.value = scanInstalledPlatforms()
        systemStatusTick.value = System.currentTimeMillis()
    }

    private fun scanInstalledPlatforms(): Map<String, Boolean> {
        val ctx = getApplication<Application>()
        return ProtectedPlatform.entries.associate { platform ->
            platform.key to SystemGuardChecker.isPlatformInstalled(ctx, platform)
        }
    }

    fun activatePermanentIroncladLock() {
        viewModelScope.launch {
            repository.activatePermanentIroncladLock()
            showBanner("PERMANENT 100% LOCK SEALED — ALL 11 PLATFORMS GUARDED")
        }
    }

    fun togglePlatform(platformKey: String, enabled: Boolean) {
        if (!enabled && uiState.value.settings.permanentLockEnabled) {
            showBanner("Permanently locked — platforms cannot be disabled")
            return
        }
        viewModelScope.launch {
            repository.setPlatformEnabled(platformKey, enabled)
        }
    }

    fun enableAllPlatforms() {
        viewModelScope.launch {
            repository.enableAllPlatforms()
            showBanner("All 11 platforms locked under Aegis Shield")
        }
    }

    fun selectDnsProvider(provider: DnsProvider) {
        viewModelScope.launch {
            repository.setDnsProvider(provider)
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
        if (uiState.value.settings.permanentLockEnabled) {
            showBanner("Permanent Lock active — rules cannot be deleted")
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
        if (weakening && uiState.value.settings.permanentLockEnabled) {
            showBanner("Permanent Lock active — core filters cannot be weakened")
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
        if (uiState.value.settings.permanentLockEnabled) {
            showBanner("Permanent Lock active — logs are sealed")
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
            showBanner("Strict Vault PIN Lock armed")
        }
    }

    fun setUninstallPassword(password: String) {
        viewModelScope.launch {
            repository.setUninstallPassword(password)
            showBanner("Uninstall Password Saved")
        }
    }

    fun verifyPin(pin: String): Boolean {
        return repository.verifyPin(pin, uiState.value.settings.pinHash)
    }

    fun enableTimedLock(hours: Int) {
        viewModelScope.launch {
            repository.enableTimedLock(hours)
            showBanner("Strict Timed Lock armed for ${hours}h")
        }
    }

    fun disableStrictLock() {
        if (uiState.value.settings.permanentLockEnabled) {
            showBanner("Permanent Lock cannot be unlocked or reset")
            return
        }
        viewModelScope.launch {
            repository.disableStrictLock()
            showBanner("Strict Vault Lock disarmed")
        }
    }

    fun disarmAntiUninstallForRemoval() {
        val ctx = getApplication<Application>()
        ContentFilterEngine.disarmForUninstall()
        // Programmatically remove Device Admin so Android allows uninstalling Aegis Shield cleanly
        val removedAdmin = runCatching {
            val dpm = ctx.getSystemService(android.content.Context.DEVICE_POLICY_SERVICE)
                as android.app.admin.DevicePolicyManager
            val comp = SystemGuardChecker.getDeviceAdminComponent(ctx)
            if (dpm.isAdminActive(comp)) {
                dpm.removeActiveAdmin(comp)
            }
            true
        }.getOrDefault(false)
        if (removedAdmin) {
            deviceAdminActiveFlow.value = false
        }
        AegisVpnService.stop(ctx)
        viewModelScope.launch {
            repository.disarmForUninstall()
            showBanner("Anti-Uninstall OFF — You can uninstall now")
            // DevicePolicyManager.removeActiveAdmin is asynchronous on Android; re-sync after OS completes
            delay(450L)
            refreshSystemGuardStatuses()
        }
    }

    fun startUninstallCooldown48h() {
        viewModelScope.launch {
            repository.startUninstallCooldown48h()
            showBanner("48-Hour Wait Timer Started")
        }
    }

    fun cancelUninstallCooldown() {
        viewModelScope.launch {
            repository.cancelUninstallCooldown()
            showBanner("48-Hour Timer Cancelled — Stay Strong")
        }
    }

    fun resetStreak() {
        if (uiState.value.settings.permanentLockEnabled) {
            showBanner("Permanent Lock active — reset is sealed")
            return
        }
        viewModelScope.launch {
            repository.resetStreak()
            systemStatusTick.value = System.currentTimeMillis()
            showBanner("Clean streak reset — fresh start begins right now")
        }
    }

    fun markAccessibilityDisclosureAccepted() {
        viewModelScope.launch {
            repository.setAccessibilityDisclosureAccepted(true)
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

    private data class LiveSystemBundle(
        val vpnRunning: Boolean,
        val accessibilityEnabled: Boolean,
        val deviceAdminActive: Boolean,
        val installedMap: Map<String, Boolean>
    )

    private data class UiExtrasBundle(
        val nowEpochMs: Long,
        val testQuery: String,
        val banner: String?,
        val aiBlockedCount: Int,
        val aiSuspiciousCount: Int
    )
}
