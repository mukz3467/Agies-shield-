package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AegisDao {

    // Platform rules
    @Query("SELECT * FROM platform_rules")
    fun observePlatformRules(): Flow<List<PlatformRuleEntity>>

    @Query("SELECT * FROM platform_rules")
    suspend fun getPlatformRulesOnce(): List<PlatformRuleEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlatformRulesIfAbsent(rules: List<PlatformRuleEntity>)

    @Query("UPDATE platform_rules SET enabled = :enabled WHERE platformKey = :platformKey")
    suspend fun setPlatformEnabled(platformKey: String, enabled: Boolean)

    @Query("UPDATE platform_rules SET enabled = 1")
    suspend fun enableAllPlatforms()

    @Query("UPDATE platform_rules SET blocksCount = blocksCount + 1 WHERE platformKey = :platformKey")
    suspend fun incrementPlatformBlockCount(platformKey: String)

    // Custom block rules
    @Query("SELECT * FROM custom_rules ORDER BY createdAt DESC")
    fun observeCustomRules(): Flow<List<CustomRuleEntity>>

    @Query("SELECT * FROM custom_rules")
    suspend fun getCustomRulesOnce(): List<CustomRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomRule(rule: CustomRuleEntity)

    @Query("DELETE FROM custom_rules WHERE id = :id")
    suspend fun deleteCustomRule(id: Long)

    // Block events log
    @Query("SELECT * FROM block_events ORDER BY timestamp DESC LIMIT 120")
    fun observeRecentBlockEvents(): Flow<List<BlockEventEntity>>

    @Query("SELECT COUNT(*) FROM block_events")
    fun observeTotalBlockedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM block_events WHERE timestamp >= :sinceEpochMs")
    fun observeBlockedCountSince(sinceEpochMs: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM block_events WHERE layer = 'AI Content Shield (Blocked)'")
    fun observeAiBlockedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM block_events WHERE layer = 'AI Content Shield (Suspicious)'")
    fun observeAiSuspiciousCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlockEvent(event: BlockEventEntity)

    @Query("DELETE FROM block_events")
    suspend fun clearBlockEvents()
}
