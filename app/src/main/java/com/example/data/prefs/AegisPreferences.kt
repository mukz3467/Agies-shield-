package com.example.data.prefs

import android.content.Context
import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.DnsProvider
import com.example.engine.protection.ProtectionCooldownManager
import com.example.engine.protection.ProtectionOffCooldownRecord
import com.example.engine.protection.ProtectionStatusManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.aegisDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "aegis_shield_prefs"
)

data class AegisSettings(
    val totalProtectionEnabled: Boolean = false,
    val setupInitiated: Boolean = false,
    val vpnDesiredActive: Boolean = false,
    val dnsProvider: DnsProvider = DnsProvider.CLEANBROWSING_ADULT,
    val blockAdultSites: Boolean = true,
    val blockAdultKeywords: Boolean = true,
    val blockAdultTlds: Boolean = true,
    val enforceSafeSearch: Boolean = true,
    val strictLockEnabled: Boolean = false,
    val strictLockUntilMs: Long = 0L,
    val pinHash: String = "",
    val permanentLockEnabled: Boolean = false,
    val streakStartMs: Long = 0L,
    val accessibilityDisclosureAccepted: Boolean = false,
    val uninstallUnlockAtMs: Long = 0L,
    val aiSocialShieldEnabled: Boolean = true,
    val strictSocialAiMode: Boolean = true,
    val onDeviceVisualSamplingEnabled: Boolean = true,
    val blockShortFormFeeds: Boolean = true,
    val protectionOffCooldown: ProtectionOffCooldownRecord = ProtectionOffCooldownRecord()
) {
    val isTimedLockActive: Boolean
        get() = strictLockUntilMs > System.currentTimeMillis()

    val isUninstallCooldownActive: Boolean
        get() = uninstallUnlockAtMs > System.currentTimeMillis()

    val hasPinSet: Boolean
        get() = pinHash.isNotEmpty()

    val isVaultLocked: Boolean
        get() = totalProtectionEnabled ||
            permanentLockEnabled ||
            isUninstallCooldownActive ||
            (strictLockEnabled && (isTimedLockActive || hasPinSet))
}

class AegisPreferences(private val context: Context) {

    private val syncPrefs by lazy {
        context.applicationContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isTotalProtectionArmedSync(): Boolean {
        return syncPrefs.getBoolean(SYNC_KEY_TOTAL_PROTECTION, false) ||
            syncPrefs.getBoolean(SYNC_KEY_PERMANENT, false)
    }

    fun isAntiUninstallArmedSync(): Boolean {
        val permanent = syncPrefs.getBoolean(SYNC_KEY_PERMANENT, false)
        val total = syncPrefs.getBoolean(SYNC_KEY_TOTAL_PROTECTION, false)
        val strict = syncPrefs.getBoolean(SYNC_KEY_STRICT, false)
        val cooldownUntil = syncPrefs.getLong(SYNC_KEY_COOLDOWN_UNTIL, 0L)
        return permanent || total || strict || cooldownUntil > System.currentTimeMillis()
    }

    fun isPermanentLockArmedSync(): Boolean {
        return syncPrefs.getBoolean(SYNC_KEY_PERMANENT, false)
    }

    private fun mirrorSyncLockState(
        totalProtection: Boolean? = null,
        permanent: Boolean? = null,
        strict: Boolean? = null,
        cooldownUntilMs: Long? = null
    ) {
        syncPrefs.edit().apply {
            totalProtection?.let { putBoolean(SYNC_KEY_TOTAL_PROTECTION, it) }
            permanent?.let { putBoolean(SYNC_KEY_PERMANENT, it) }
            strict?.let { putBoolean(SYNC_KEY_STRICT, it) }
            cooldownUntilMs?.let { putLong(SYNC_KEY_COOLDOWN_UNTIL, it) }
        }.apply()
    }

    private object Keys {
        val TOTAL_PROTECTION_ENABLED = booleanPreferencesKey("total_protection_enabled")
        val SETUP_INITIATED = booleanPreferencesKey("setup_initiated")
        val VPN_DESIRED_ACTIVE = booleanPreferencesKey("vpn_desired_active")
        val DNS_PROVIDER_ID = stringPreferencesKey("dns_provider_id")
        val BLOCK_ADULT_SITES = booleanPreferencesKey("block_adult_sites")
        val BLOCK_ADULT_KEYWORDS = booleanPreferencesKey("block_adult_keywords")
        val BLOCK_ADULT_TLDS = booleanPreferencesKey("block_adult_tlds")
        val ENFORCE_SAFE_SEARCH = booleanPreferencesKey("enforce_safe_search")
        val STRICT_LOCK_ENABLED = booleanPreferencesKey("strict_lock_enabled")
        val STRICT_LOCK_UNTIL_MS = longPreferencesKey("strict_lock_until_ms")
        val PIN_HASH = stringPreferencesKey("pin_hash")
        val PERMANENT_LOCK_ENABLED = booleanPreferencesKey("permanent_lock_enabled")
        val STREAK_START_MS = longPreferencesKey("streak_start_ms")
        val ACCESSIBILITY_DISCLOSURE = booleanPreferencesKey("accessibility_disclosure")
        val UNINSTALL_UNLOCK_AT_MS = longPreferencesKey("uninstall_unlock_at_ms")
        val AI_SOCIAL_SHIELD_ENABLED = booleanPreferencesKey("ai_social_shield_enabled")
        val STRICT_SOCIAL_AI_MODE = booleanPreferencesKey("strict_social_ai_mode")
        val ON_DEVICE_VISUAL_SAMPLING_ENABLED = booleanPreferencesKey("on_device_visual_sampling_enabled")
        val BLOCK_SHORT_FORM_FEEDS = booleanPreferencesKey("block_short_form_feeds")

        // Separate 4-Day (96-Hour) Protection Deactivation Cooldown Keys
        val OFF_INITIATED_WALL_MS = longPreferencesKey("protection_off_initiated_wall_ms")
        val OFF_DEADLINE_WALL_MS = longPreferencesKey("protection_off_deadline_wall_ms")
        val OFF_ACCUMULATED_MS = longPreferencesKey("protection_off_accumulated_ms")
        val OFF_LAST_WALL_MS = longPreferencesKey("protection_off_last_wall_ms")
        val OFF_BOOT_ELAPSED_ANCHOR_MS = longPreferencesKey("protection_off_boot_elapsed_anchor_ms")
        val OFF_LAST_ELAPSED_MS = longPreferencesKey("protection_off_last_elapsed_ms")
    }

    val settingsFlow: Flow<AegisSettings> = context.aegisDataStore.data.map { prefs ->
        AegisSettings(
            totalProtectionEnabled = prefs[Keys.TOTAL_PROTECTION_ENABLED] ?: false,
            setupInitiated = prefs[Keys.SETUP_INITIATED] ?: false,
            vpnDesiredActive = prefs[Keys.VPN_DESIRED_ACTIVE] ?: false,
            dnsProvider = DnsProvider.fromId(
                prefs[Keys.DNS_PROVIDER_ID] ?: DnsProvider.CLEANBROWSING_ADULT.id
            ),
            blockAdultSites = prefs[Keys.BLOCK_ADULT_SITES] ?: true,
            blockAdultKeywords = prefs[Keys.BLOCK_ADULT_KEYWORDS] ?: true,
            blockAdultTlds = prefs[Keys.BLOCK_ADULT_TLDS] ?: true,
            enforceSafeSearch = prefs[Keys.ENFORCE_SAFE_SEARCH] ?: true,
            strictLockEnabled = prefs[Keys.STRICT_LOCK_ENABLED] ?: false,
            strictLockUntilMs = prefs[Keys.STRICT_LOCK_UNTIL_MS] ?: 0L,
            pinHash = prefs[Keys.PIN_HASH] ?: "",
            permanentLockEnabled = prefs[Keys.PERMANENT_LOCK_ENABLED] ?: false,
            streakStartMs = prefs[Keys.STREAK_START_MS] ?: 0L,
            accessibilityDisclosureAccepted = prefs[Keys.ACCESSIBILITY_DISCLOSURE] ?: false,
            uninstallUnlockAtMs = prefs[Keys.UNINSTALL_UNLOCK_AT_MS] ?: 0L,
            aiSocialShieldEnabled = prefs[Keys.AI_SOCIAL_SHIELD_ENABLED] ?: true,
            strictSocialAiMode = prefs[Keys.STRICT_SOCIAL_AI_MODE] ?: true,
            onDeviceVisualSamplingEnabled = prefs[Keys.ON_DEVICE_VISUAL_SAMPLING_ENABLED] ?: true,
            blockShortFormFeeds = prefs[Keys.BLOCK_SHORT_FORM_FEEDS] ?: true,
            protectionOffCooldown = ProtectionOffCooldownRecord(
                initiatedWallMs = prefs[Keys.OFF_INITIATED_WALL_MS] ?: 0L,
                deadlineWallMs = prefs[Keys.OFF_DEADLINE_WALL_MS] ?: 0L,
                accumulatedBeforeBootMs = prefs[Keys.OFF_ACCUMULATED_MS] ?: 0L,
                lastObservedWallMs = prefs[Keys.OFF_LAST_WALL_MS] ?: 0L,
                bootSessionAnchorElapsedMs = prefs[Keys.OFF_BOOT_ELAPSED_ANCHOR_MS] ?: 0L,
                lastObservedElapsedMs = prefs[Keys.OFF_LAST_ELAPSED_MS] ?: 0L
            )
        )
    }

    suspend fun ensureStreakInitialized() {
        context.aegisDataStore.edit { prefs ->
            if ((prefs[Keys.STREAK_START_MS] ?: 0L) == 0L) {
                prefs[Keys.STREAK_START_MS] = System.currentTimeMillis()
            }
        }
    }

    suspend fun setSetupInitiated(initiated: Boolean) {
        context.aegisDataStore.edit { it[Keys.SETUP_INITIATED] = initiated }
    }

    /**
     * Activates only those persistent protection settings whose required OS permissions or
     * technical dependencies have actually been granted.
     */
    suspend fun applyTotalProtectionPlan(
        plan: ProtectionStatusManager.ValidatedActivationPlan,
        allPermissionsGranted: Boolean
    ) {
        mirrorSyncLockState(
            totalProtection = allPermissionsGranted || plan.canEnableAiAndFeedShields || plan.canEnableVpnDesiredActive,
            strict = plan.canEnableAntiBypassLock
        )
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.SETUP_INITIATED] = true
            prefs[Keys.TOTAL_PROTECTION_ENABLED] = allPermissionsGranted ||
                plan.canEnableAiAndFeedShields ||
                plan.canEnableVpnDesiredActive

            if (plan.canEnableDnsAndSafeSearch) {
                prefs[Keys.BLOCK_ADULT_SITES] = true
                prefs[Keys.BLOCK_ADULT_KEYWORDS] = true
                prefs[Keys.BLOCK_ADULT_TLDS] = true
                prefs[Keys.ENFORCE_SAFE_SEARCH] = true
            }
            if (plan.canEnableVpnDesiredActive) {
                prefs[Keys.VPN_DESIRED_ACTIVE] = true
            } else {
                prefs[Keys.VPN_DESIRED_ACTIVE] = false
            }
            if (plan.canEnableAiAndFeedShields) {
                prefs[Keys.AI_SOCIAL_SHIELD_ENABLED] = true
                prefs[Keys.STRICT_SOCIAL_AI_MODE] = true
            }
            if (plan.canEnableVisualSamplingSetting) {
                prefs[Keys.ON_DEVICE_VISUAL_SAMPLING_ENABLED] = true
            }
            if (plan.canEnableAntiBypassLock) {
                prefs[Keys.STRICT_LOCK_ENABLED] = true
            }
            if ((prefs[Keys.STREAK_START_MS] ?: 0L) == 0L) {
                prefs[Keys.STREAK_START_MS] = System.currentTimeMillis()
            }
        }
    }

    /**
     * Starts a persistent 96-hour (4-day) Protection Deactivation Cooldown if one is not
     * already running. Never resets, shortens, or overwrites an existing countdown.
     */
    suspend fun startProtectionOffCooldown96h(
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        context.aegisDataStore.edit { prefs ->
            val existingDeadline = prefs[Keys.OFF_DEADLINE_WALL_MS] ?: 0L
            val existingInitiated = prefs[Keys.OFF_INITIATED_WALL_MS] ?: 0L
            if (existingDeadline > 0L && existingInitiated > 0L) {
                // Countdown already active — never reset or shorten it!
                return@edit
            }
            val record = ProtectionCooldownManager.createNewRecord(
                nowWallMs = nowWallMs,
                nowElapsedMs = nowElapsedMs
            )
            prefs[Keys.OFF_INITIATED_WALL_MS] = record.initiatedWallMs
            prefs[Keys.OFF_DEADLINE_WALL_MS] = record.deadlineWallMs
            prefs[Keys.OFF_ACCUMULATED_MS] = record.accumulatedBeforeBootMs
            prefs[Keys.OFF_LAST_WALL_MS] = record.lastObservedWallMs
            prefs[Keys.OFF_BOOT_ELAPSED_ANCHOR_MS] = record.bootSessionAnchorElapsedMs
            prefs[Keys.OFF_LAST_ELAPSED_MS] = record.lastObservedElapsedMs
        }
    }

    /**
     * Persists updated monotonic/wall checkpoint across boot, clock changes, or foreground checkpoints.
     */
    suspend fun reconcileProtectionOffCooldownCheckpoint(
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        context.aegisDataStore.edit { prefs ->
            val current = ProtectionOffCooldownRecord(
                initiatedWallMs = prefs[Keys.OFF_INITIATED_WALL_MS] ?: 0L,
                deadlineWallMs = prefs[Keys.OFF_DEADLINE_WALL_MS] ?: 0L,
                accumulatedBeforeBootMs = prefs[Keys.OFF_ACCUMULATED_MS] ?: 0L,
                lastObservedWallMs = prefs[Keys.OFF_LAST_WALL_MS] ?: 0L,
                bootSessionAnchorElapsedMs = prefs[Keys.OFF_BOOT_ELAPSED_ANCHOR_MS] ?: 0L,
                lastObservedElapsedMs = prefs[Keys.OFF_LAST_ELAPSED_MS] ?: 0L
            )
            if (!current.hasActiveRecord) return@edit
            val updated = ProtectionCooldownManager.reconcileRecord(
                existing = current,
                nowWallMs = nowWallMs,
                nowElapsedMs = nowElapsedMs
            )
            prefs[Keys.OFF_ACCUMULATED_MS] = updated.accumulatedBeforeBootMs
            prefs[Keys.OFF_LAST_WALL_MS] = updated.lastObservedWallMs
            prefs[Keys.OFF_BOOT_ELAPSED_ANCHOR_MS] = updated.bootSessionAnchorElapsedMs
            prefs[Keys.OFF_LAST_ELAPSED_MS] = updated.lastObservedElapsedMs
        }
    }

    suspend fun cancelProtectionOffCooldown() {
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.OFF_INITIATED_WALL_MS] = 0L
            prefs[Keys.OFF_DEADLINE_WALL_MS] = 0L
            prefs[Keys.OFF_ACCUMULATED_MS] = 0L
            prefs[Keys.OFF_LAST_WALL_MS] = 0L
            prefs[Keys.OFF_BOOT_ELAPSED_ANCHOR_MS] = 0L
            prefs[Keys.OFF_LAST_ELAPSED_MS] = 0L
        }
    }

    suspend fun deactivateTotalProtectionAfterCooldown() {
        mirrorSyncLockState(totalProtection = false, permanent = false, strict = false)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.TOTAL_PROTECTION_ENABLED] = false
            prefs[Keys.SETUP_INITIATED] = false
            prefs[Keys.VPN_DESIRED_ACTIVE] = false
            prefs[Keys.PERMANENT_LOCK_ENABLED] = false
            prefs[Keys.STRICT_LOCK_ENABLED] = false
            prefs[Keys.STRICT_LOCK_UNTIL_MS] = 0L
            prefs[Keys.OFF_INITIATED_WALL_MS] = 0L
            prefs[Keys.OFF_DEADLINE_WALL_MS] = 0L
            prefs[Keys.OFF_ACCUMULATED_MS] = 0L
            prefs[Keys.OFF_LAST_WALL_MS] = 0L
            prefs[Keys.OFF_BOOT_ELAPSED_ANCHOR_MS] = 0L
            prefs[Keys.OFF_LAST_ELAPSED_MS] = 0L
        }
    }

    suspend fun setVpnDesiredActive(active: Boolean) {
        context.aegisDataStore.edit { it[Keys.VPN_DESIRED_ACTIVE] = active }
    }

    suspend fun setDnsProvider(provider: DnsProvider) {
        context.aegisDataStore.edit { it[Keys.DNS_PROVIDER_ID] = provider.id }
    }

    suspend fun setCategoryFlags(
        adultSites: Boolean? = null,
        adultKeywords: Boolean? = null,
        adultTlds: Boolean? = null,
        safeSearch: Boolean? = null
    ) {
        context.aegisDataStore.edit { prefs ->
            adultSites?.let { prefs[Keys.BLOCK_ADULT_SITES] = it }
            adultKeywords?.let { prefs[Keys.BLOCK_ADULT_KEYWORDS] = it }
            adultTlds?.let { prefs[Keys.BLOCK_ADULT_TLDS] = it }
            safeSearch?.let { prefs[Keys.ENFORCE_SAFE_SEARCH] = it }
        }
    }

    /**
     * Legacy helper preserved for compatibility; routes through full vault activation.
     */
    suspend fun activatePermanentIroncladLock() {
        mirrorSyncLockState(totalProtection = true, permanent = true, strict = true, cooldownUntilMs = 0L)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.TOTAL_PROTECTION_ENABLED] = true
            prefs[Keys.SETUP_INITIATED] = true
            prefs[Keys.PERMANENT_LOCK_ENABLED] = true
            prefs[Keys.STRICT_LOCK_ENABLED] = true
            prefs[Keys.VPN_DESIRED_ACTIVE] = true
            prefs[Keys.BLOCK_ADULT_SITES] = true
            prefs[Keys.BLOCK_ADULT_KEYWORDS] = true
            prefs[Keys.BLOCK_ADULT_TLDS] = true
            prefs[Keys.ENFORCE_SAFE_SEARCH] = true
            prefs[Keys.AI_SOCIAL_SHIELD_ENABLED] = true
            prefs[Keys.STRICT_SOCIAL_AI_MODE] = true
            prefs[Keys.ON_DEVICE_VISUAL_SAMPLING_ENABLED] = true
            prefs[Keys.UNINSTALL_UNLOCK_AT_MS] = 0L
            if ((prefs[Keys.STREAK_START_MS] ?: 0L) == 0L) {
                prefs[Keys.STREAK_START_MS] = System.currentTimeMillis()
            }
        }
    }

    suspend fun setUninstallPasswordHash(passwordHash: String) {
        mirrorSyncLockState(strict = true)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.PIN_HASH] = passwordHash
            prefs[Keys.STRICT_LOCK_ENABLED] = true
        }
    }

    suspend fun startUninstallCooldown48h() {
        val candidateUnlockAt = System.currentTimeMillis() + UNINSTALL_COOLDOWN_48H_MS
        var effectiveUnlockAt = candidateUnlockAt
        context.aegisDataStore.edit { prefs ->
            val currentUnlock = prefs[Keys.UNINSTALL_UNLOCK_AT_MS] ?: 0L
            prefs[Keys.STRICT_LOCK_ENABLED] = true
            if (currentUnlock <= 0L) {
                prefs[Keys.UNINSTALL_UNLOCK_AT_MS] = candidateUnlockAt
                effectiveUnlockAt = candidateUnlockAt
            } else {
                effectiveUnlockAt = currentUnlock
            }
        }
        mirrorSyncLockState(strict = true, cooldownUntilMs = effectiveUnlockAt)
    }

    suspend fun cancelUninstallCooldown() {
        mirrorSyncLockState(cooldownUntilMs = 0L)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.UNINSTALL_UNLOCK_AT_MS] = 0L
        }
    }

    suspend fun enableStrictPinLock(pinHash: String) {
        mirrorSyncLockState(strict = true)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.PIN_HASH] = pinHash
            prefs[Keys.STRICT_LOCK_ENABLED] = true
        }
    }

    suspend fun enableTimedLock(durationMs: Long) {
        mirrorSyncLockState(strict = true)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.STRICT_LOCK_UNTIL_MS] = System.currentTimeMillis() + durationMs
            prefs[Keys.STRICT_LOCK_ENABLED] = true
        }
    }

    suspend fun disableStrictLock() {
        context.aegisDataStore.edit { prefs ->
            if (prefs[Keys.PERMANENT_LOCK_ENABLED] == true) return@edit
            mirrorSyncLockState(strict = false)
            prefs[Keys.STRICT_LOCK_ENABLED] = false
            prefs[Keys.STRICT_LOCK_UNTIL_MS] = 0L
            prefs[Keys.PIN_HASH] = ""
        }
    }

    suspend fun disarmForUninstall() {
        mirrorSyncLockState(totalProtection = false, permanent = false, strict = false, cooldownUntilMs = 0L)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.TOTAL_PROTECTION_ENABLED] = false
            prefs[Keys.PERMANENT_LOCK_ENABLED] = false
            prefs[Keys.STRICT_LOCK_ENABLED] = false
            prefs[Keys.STRICT_LOCK_UNTIL_MS] = 0L
            prefs[Keys.VPN_DESIRED_ACTIVE] = false
            prefs[Keys.UNINSTALL_UNLOCK_AT_MS] = 0L
        }
    }

    companion object {
        const val UNINSTALL_COOLDOWN_48H_MS = 48L * 60L * 60L * 1000L
        private const val SYNC_PREFS_NAME = "aegis_lock_sync_prefs"
        private const val SYNC_KEY_TOTAL_PROTECTION = "total_protection_armed"
        private const val SYNC_KEY_PERMANENT = "permanent_lock_armed"
        private const val SYNC_KEY_STRICT = "strict_lock_armed"
        private const val SYNC_KEY_COOLDOWN_UNTIL = "uninstall_cooldown_until_ms"
    }

    suspend fun resetStreak() {
        context.aegisDataStore.edit { prefs ->
            if (prefs[Keys.PERMANENT_LOCK_ENABLED] == true) return@edit
            prefs[Keys.STREAK_START_MS] = System.currentTimeMillis()
        }
    }

    suspend fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.ACCESSIBILITY_DISCLOSURE] = accepted
        }
    }

    suspend fun setAiSocialShieldEnabled(enabled: Boolean) {
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.AI_SOCIAL_SHIELD_ENABLED] = enabled
        }
    }

    suspend fun setStrictSocialAiMode(enabled: Boolean) {
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.STRICT_SOCIAL_AI_MODE] = enabled
        }
    }

    suspend fun setOnDeviceVisualSamplingEnabled(enabled: Boolean) {
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.ON_DEVICE_VISUAL_SAMPLING_ENABLED] = enabled
        }
    }

    suspend fun setBlockShortFormFeeds(enabled: Boolean) {
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.BLOCK_SHORT_FORM_FEEDS] = enabled
        }
    }
}
