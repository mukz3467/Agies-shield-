package com.example.data.repository

import android.content.Context
import com.example.data.local.AegisDao
import com.example.data.local.AegisDatabase
import com.example.data.local.BlockEventEntity
import com.example.data.local.CustomRuleEntity
import com.example.data.local.DetectedAdultAppEntity
import com.example.data.local.PlatformRuleEntity
import com.example.data.local.RuleTypes
import com.example.data.local.ScannedVideoEntity
import com.example.data.model.DnsProvider
import com.example.data.model.ProtectedPlatform
import com.example.data.prefs.AegisPreferences
import com.example.data.prefs.AegisSettings
import com.example.engine.ContentFilterEngine
import com.example.engine.protection.AdultAppInstallGuard
import com.example.engine.protection.ProtectionStatusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.security.MessageDigest

class AegisRepository(
    private val dao: AegisDao,
    private val prefs: AegisPreferences
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsFlow: Flow<AegisSettings> = prefs.settingsFlow
    val platformRulesFlow: Flow<List<PlatformRuleEntity>> = dao.observePlatformRules()
    val customRulesFlow: Flow<List<CustomRuleEntity>> = dao.observeCustomRules()
    val recentBlockEventsFlow: Flow<List<BlockEventEntity>> = dao.observeRecentBlockEvents()
    val totalBlockedCountFlow: Flow<Int> = dao.observeTotalBlockedCount()
    val aiBlockedCountFlow: Flow<Int> = dao.observeAiBlockedCount()
    val aiSuspiciousCountFlow: Flow<Int> = dao.observeAiSuspiciousCount()

    init {
        // Synchronously prime strict/permanent/total flags on cold start before DataStore emits
        ContentFilterEngine.bootstrapLockStateSync(
            strictArmed = prefs.isAntiUninstallArmedSync(),
            permanentArmed = prefs.isPermanentLockArmedSync(),
            totalProtectionArmed = prefs.isTotalProtectionArmedSync()
        )
        scope.launch {
            seedPlatformsIfNeeded()
            hydrateDetectedAdultApps()
            prefs.ensureStreakInitialized()
            combine(
                prefs.settingsFlow,
                dao.observeCustomRules(),
                dao.observePlatformRules()
            ) { settings, customRules, platforms ->
                val enabledSet = platforms.filter { it.enabled }.map { it.platformKey }.toSet()
                ContentFilterEngine.updateSnapshot(
                    blockAdultSites = settings.blockAdultSites,
                    blockAdultKeywords = settings.blockAdultKeywords,
                    blockAdultTlds = settings.blockAdultTlds,
                    enforceSafeSearch = settings.enforceSafeSearch,
                    customRules = customRules,
                    enabledPlatforms = enabledSet,
                    strictLockArmed = settings.isVaultLocked,
                    permanentLockArmed = settings.permanentLockEnabled,
                    totalProtectionArmed = settings.totalProtectionEnabled,
                    aiSocialShieldEnabled = settings.aiSocialShieldEnabled,
                    strictSocialAiMode = settings.strictSocialAiMode,
                    onDeviceVisualSamplingEnabled = settings.onDeviceVisualSamplingEnabled,
                    blockShortFormFeeds = settings.blockShortFormFeeds
                )
            }.collect { }
        }
    }

    private suspend fun seedPlatformsIfNeeded() {
        val defaults = ProtectedPlatform.entries.map { platform ->
            PlatformRuleEntity(
                platformKey = platform.key,
                displayName = platform.displayName,
                enabled = true,
                blocksCount = 0
            )
        }
        dao.insertPlatformRulesIfAbsent(defaults)
    }

    suspend fun setSetupInitiated(initiated: Boolean) {
        prefs.setSetupInitiated(initiated)
    }

    suspend fun activateTotalProtectionWithValidatedPlan(
        plan: ProtectionStatusManager.ValidatedActivationPlan,
        allPermissionsGranted: Boolean
    ) {
        dao.enableAllPlatforms()
        prefs.applyTotalProtectionPlan(
            plan = plan,
            allPermissionsGranted = allPermissionsGranted
        )
    }

    suspend fun startProtectionOffCooldown96h() {
        prefs.startProtectionOffCooldown96h()
    }

    suspend fun reconcileProtectionOffCooldownCheckpoint() {
        prefs.reconcileProtectionOffCooldownCheckpoint()
    }

    suspend fun cancelProtectionOffCooldown() {
        prefs.cancelProtectionOffCooldown()
    }

    suspend fun deactivateTotalProtectionAfterCooldown() {
        ContentFilterEngine.disarmForUninstall()
        prefs.deactivateTotalProtectionAfterCooldown()
    }

    suspend fun activatePermanentIroncladLock() {
        dao.enableAllPlatforms()
        prefs.activatePermanentIroncladLock()
    }

    suspend fun setVpnDesiredActive(active: Boolean) = prefs.setVpnDesiredActive(active)

    suspend fun setDnsProvider(provider: DnsProvider) = prefs.setDnsProvider(provider)

    suspend fun setPlatformEnabled(platformKey: String, enabled: Boolean) {
        if (!enabled && ContentFilterEngine.isPermanentLockArmed()) return
        dao.setPlatformEnabled(platformKey, enabled)
    }

    suspend fun enableAllPlatforms() {
        dao.enableAllPlatforms()
    }

    suspend fun addCustomRule(rawPattern: String, type: String): Boolean {
        val cleaned = if (type == RuleTypes.DOMAIN) {
            ContentFilterEngine.normalizeDomain(rawPattern) ?: return false
        } else {
            rawPattern.trim().lowercase().takeIf { it.length >= 2 } ?: return false
        }
        dao.insertCustomRule(CustomRuleEntity(pattern = cleaned, type = type))
        return true
    }

    suspend fun deleteCustomRule(id: Long) {
        if (ContentFilterEngine.isPermanentLockArmed()) return
        dao.deleteCustomRule(id)
    }

    suspend fun updateCategoryFlags(
        adultSites: Boolean? = null,
        adultKeywords: Boolean? = null,
        adultTlds: Boolean? = null,
        safeSearch: Boolean? = null
    ) {
        if (ContentFilterEngine.isPermanentLockArmed() &&
            (adultSites == false || adultKeywords == false || adultTlds == false || safeSearch == false)
        ) {
            return
        }
        prefs.setCategoryFlags(adultSites, adultKeywords, adultTlds, safeSearch)
    }

    suspend fun recordBlockedEvent(
        platformKey: String,
        platformName: String,
        layer: String,
        matchedRule: String
    ) {
        dao.insertBlockEvent(
            BlockEventEntity(
                platformKey = platformKey,
                platformName = platformName,
                layer = layer,
                matchedRule = matchedRule
            )
        )
        if (ProtectedPlatform.fromKey(platformKey) != null) {
            dao.incrementPlatformBlockCount(platformKey)
        }
    }

    suspend fun clearBlockHistory() {
        if (ContentFilterEngine.isPermanentLockArmed()) return
        dao.clearBlockEvents()
    }

    suspend fun setPinLock(pin: String) {
        val hashed = hashPin(pin)
        prefs.enableStrictPinLock(hashed)
    }

    suspend fun setUninstallPassword(password: String) {
        val cleaned = password.trim()
        if (cleaned.length < 4) return
        prefs.setUninstallPasswordHash(hashPin(cleaned))
    }

    fun verifyPin(pin: String, storedHash: String): Boolean {
        if (storedHash.isEmpty()) return false
        return hashPin(pin.trim()) == storedHash
    }

    suspend fun enableTimedLock(hours: Int) {
        val durationMs = hours * 3_600_000L
        prefs.enableTimedLock(durationMs)
    }

    suspend fun disableStrictLock() {
        if (ContentFilterEngine.isPermanentLockArmed()) return
        prefs.disableStrictLock()
    }

    suspend fun disarmForUninstall() {
        ContentFilterEngine.disarmForUninstall()
        prefs.disarmForUninstall()
    }

    suspend fun startUninstallCooldown48h() {
        prefs.startUninstallCooldown48h()
    }

    suspend fun cancelUninstallCooldown() {
        prefs.cancelUninstallCooldown()
    }

    suspend fun resetStreak() {
        if (ContentFilterEngine.isPermanentLockArmed()) return
        prefs.resetStreak()
    }

    suspend fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        prefs.setAccessibilityDisclosureAccepted(accepted)
    }

    suspend fun setAiSocialShieldEnabled(enabled: Boolean) {
        if (!enabled && ContentFilterEngine.isPermanentLockArmed()) return
        prefs.setAiSocialShieldEnabled(enabled)
    }

    suspend fun setStrictSocialAiMode(enabled: Boolean) {
        prefs.setStrictSocialAiMode(enabled)
    }

    suspend fun setOnDeviceVisualSamplingEnabled(enabled: Boolean) {
        prefs.setOnDeviceVisualSamplingEnabled(enabled)
    }

    suspend fun setBlockShortFormFeeds(enabled: Boolean) {
        prefs.setBlockShortFormFeeds(enabled)
    }

    private suspend fun hydrateDetectedAdultApps() {
        runCatching {
            val saved = dao.getDetectedAdultAppsOnce()
            if (saved.isNotEmpty()) {
                AdultAppInstallGuard.seedDetectedAdultPackages(
                    saved.associate { it.packageName to it.matchedRule }
                )
            }
        }
    }

    suspend fun recordDetectedAdultApp(entity: DetectedAdultAppEntity) {
        dao.upsertDetectedAdultApp(entity)
    }

    suspend fun getDetectedAdultAppsOnce(): List<DetectedAdultAppEntity> {
        return dao.getDetectedAdultAppsOnce()
    }

    suspend fun getScannedVideoById(mediaId: Long): ScannedVideoEntity? {
        return dao.getScannedVideoById(mediaId)
    }

    suspend fun upsertScannedVideo(entity: ScannedVideoEntity) {
        dao.upsertScannedVideo(entity)
    }

    suspend fun getFlaggedScannedVideosOnce(): List<ScannedVideoEntity> {
        return dao.getFlaggedScannedVideosOnce()
    }

    fun close() {
        val job = scope.coroutineContext[kotlinx.coroutines.Job] ?: return
        kotlinx.coroutines.runBlocking {
            job.cancel()
            job.join()
        }
    }

    private fun hashPin(pin: String): String {
        val salted = "aegis_vault_salt_v1:$pin"
        val bytes = MessageDigest.getInstance("SHA-256").digest(salted.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        @Volatile
        private var INSTANCE: AegisRepository? = null

        fun getInstance(context: Context): AegisRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AegisRepository(
                    dao = AegisDatabase.getInstance(context).aegisDao(),
                    prefs = AegisPreferences(context)
                ).also { INSTANCE = it }
            }
        }
    }
}
