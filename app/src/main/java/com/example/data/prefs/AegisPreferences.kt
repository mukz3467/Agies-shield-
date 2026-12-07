package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.DnsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.aegisDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "aegis_shield_prefs"
)

data class AegisSettings(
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
    val onDeviceVisualSamplingEnabled: Boolean = true
) {
    val isTimedLockActive: Boolean
        get() = strictLockUntilMs > System.currentTimeMillis()

    val isUninstallCooldownActive: Boolean
        get() = uninstallUnlockAtMs > System.currentTimeMillis()

    val hasPinSet: Boolean
        get() = pinHash.isNotEmpty()

    val isVaultLocked: Boolean
        get() = permanentLockEnabled ||
            isUninstallCooldownActive ||
            (strictLockEnabled && (isTimedLockActive || hasPinSet))
}

class AegisPreferences(private val context: Context) {

    private val syncPrefs by lazy {
        context.applicationContext.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isAntiUninstallArmedSync(): Boolean {
        val permanent = syncPrefs.getBoolean(SYNC_KEY_PERMANENT, false)
        val strict = syncPrefs.getBoolean(SYNC_KEY_STRICT, false)
        val cooldownUntil = syncPrefs.getLong(SYNC_KEY_COOLDOWN_UNTIL, 0L)
        return permanent || strict || cooldownUntil > System.currentTimeMillis()
    }

    fun isPermanentLockArmedSync(): Boolean {
        return syncPrefs.getBoolean(SYNC_KEY_PERMANENT, false)
    }

    private fun mirrorSyncLockState(
        permanent: Boolean? = null,
        strict: Boolean? = null,
        cooldownUntilMs: Long? = null
    ) {
        syncPrefs.edit().apply {
            permanent?.let { putBoolean(SYNC_KEY_PERMANENT, it) }
            strict?.let { putBoolean(SYNC_KEY_STRICT, it) }
            cooldownUntilMs?.let { putLong(SYNC_KEY_COOLDOWN_UNTIL, it) }
        }.apply()
    }

    private object Keys {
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
    }

    val settingsFlow: Flow<AegisSettings> = context.aegisDataStore.data.map { prefs ->
        AegisSettings(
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
            onDeviceVisualSamplingEnabled = prefs[Keys.ON_DEVICE_VISUAL_SAMPLING_ENABLED] ?: true
        )
    }

    suspend fun ensureStreakInitialized() {
        context.aegisDataStore.edit { prefs ->
            if ((prefs[Keys.STREAK_START_MS] ?: 0L) == 0L) {
                prefs[Keys.STREAK_START_MS] = System.currentTimeMillis()
            }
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
     * One-tap Permanent Ironclad Lock: forces every core shield ON and seals the vault
     * so protection cannot be paused, downgraded, or reset.
     */
    suspend fun activatePermanentIroncladLock() {
        mirrorSyncLockState(permanent = true, strict = true, cooldownUntilMs = 0L)
        context.aegisDataStore.edit { prefs ->
            prefs[Keys.PERMANENT_LOCK_ENABLED] = true
            prefs[Keys.STRICT_LOCK_ENABLED] = true
            prefs[Keys.VPN_DESIRED_ACTIVE] = true
            prefs[Keys.BLOCK_ADULT_SITES] = true
            prefs[Keys.BLOCK_ADULT_KEYWORDS] = true
            prefs[Keys.BLOCK_ADULT_TLDS] = true
            prefs[Keys.ENFORCE_SAFE_SEARCH] = true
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

    /**
     * Called ONLY after the user passes the Uninstall Password Gate or completes the 48-hour
     * cooldown timer and turns OFF Anti-Uninstall Protection.
     */
    suspend fun disarmForUninstall() {
        mirrorSyncLockState(permanent = false, strict = false, cooldownUntilMs = 0L)
        context.aegisDataStore.edit { prefs ->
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
}
