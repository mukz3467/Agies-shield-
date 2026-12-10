package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

object RuleTypes {
    const val KEYWORD = "KEYWORD"
    const val DOMAIN = "DOMAIN"
}

object ShieldLayers {
    const val DNS_FIREWALL = "DNS Firewall"
    const val APP_SEARCH_GUARD = "In-App Search Guard"
    const val SHORT_VIDEO_GUARD = "Reels / Shorts Feed Guard"
    const val TAMPER_GUARD = "Vault Tamper Guard"
    const val AI_FEED_BLOCKED = "AI Content Shield (Blocked)"
    const val AI_FEED_SUSPICIOUS = "AI Content Shield (Suspicious)"
    const val APP_INSTALL_GUARD = "Adult App Install Guard"
    const val DEVICE_VIDEO_GUARD = "Device-Wide Video Shield"
    const val NETWORK_BYPASS_GUARD = "Network & VPN Bypass Guard"
}

@Entity(tableName = "custom_rules")
data class CustomRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val type: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "block_events")
data class BlockEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val platformKey: String,
    val platformName: String,
    val layer: String,
    val matchedRule: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "platform_rules")
data class PlatformRuleEntity(
    @PrimaryKey val platformKey: String,
    val displayName: String,
    val enabled: Boolean = true,
    val blocksCount: Int = 0
)

/**
 * Incremental metadata cache for locally scanned saved videos (zero screenshots/frames stored).
 * Allows skipping unchanged files on subsequent runs via (mediaId, sizeBytes, dateModifiedSec).
 */
@Entity(tableName = "scanned_videos")
data class ScannedVideoEntity(
    @PrimaryKey val mediaId: Long,
    val displayName: String,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val durationMs: Long,
    val verdict: String,
    val maxPornScore: Float,
    val maxSexyScore: Float,
    val flaggedFrameCount: Int,
    val scannedAtMs: Long = System.currentTimeMillis()
)

/**
 * Persisted registry of installed adult/XXX applications detected via package events or labels,
 * ensuring immediate launch blocking persists across process restarts and device reboots.
 */
@Entity(tableName = "detected_adult_apps")
data class DetectedAdultAppEntity(
    @PrimaryKey val packageName: String,
    val appLabel: String,
    val matchedRule: String,
    val source: String,
    val hiddenViaDeviceOwner: Boolean = false,
    val detectedAtMs: Long = System.currentTimeMillis()
)
