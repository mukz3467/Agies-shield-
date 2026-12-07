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
