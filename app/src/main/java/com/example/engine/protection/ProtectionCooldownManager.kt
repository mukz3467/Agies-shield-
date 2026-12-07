package com.example.engine.protection

import java.util.Locale

/**
 * Pure, reboot-safe & clock-tamper-resistant 96-Hour (4-Day) Protection Off Countdown engine.
 *
 * Notice:
 * - Strictly for turning OFF protection ONLY (no uninstall countdown logic here).
 * - Uses persisted wall-clock deadlines plus same-boot monotonic elapsed anchors so manual
 *   forward/backward system clock tampering cannot shorten or bypass the 96-hour wait.
 * - Survives process kill and device reboots via persisted checkpoints reconciled on boot and clock events.
 */
data class ProtectionOffCooldownRecord(
    val initiatedWallMs: Long = 0L,
    val deadlineWallMs: Long = 0L,
    val accumulatedBeforeBootMs: Long = 0L,
    val lastObservedWallMs: Long = 0L,
    val bootSessionAnchorElapsedMs: Long = 0L,
    val lastObservedElapsedMs: Long = 0L
) {
    val hasActiveRecord: Boolean
        get() = deadlineWallMs > 0L && initiatedWallMs > 0L
}

data class ProtectionCooldownEvaluation(
    val isActive: Boolean,
    val isExpiredReadyToDeactivate: Boolean,
    val remainingMs: Long,
    val days: Long,
    val hours: Long,
    val minutes: Long,
    val seconds: Long,
    val formattedRemaining: String,
    val wallClockTamperDetected: Boolean
)

object ProtectionCooldownManager {

    const val COOLDOWN_DURATION_MS = 96L * 60L * 60L * 1000L // 4 days (96 hours)
    private const val CLOCK_SKEW_TOLERANCE_MS = 120_000L // 2 min tolerance for NTP sync

    fun createNewRecord(
        nowWallMs: Long,
        nowElapsedMs: Long
    ): ProtectionOffCooldownRecord {
        return ProtectionOffCooldownRecord(
            initiatedWallMs = nowWallMs,
            deadlineWallMs = nowWallMs + COOLDOWN_DURATION_MS,
            accumulatedBeforeBootMs = 0L,
            lastObservedWallMs = nowWallMs,
            bootSessionAnchorElapsedMs = nowElapsedMs,
            lastObservedElapsedMs = nowElapsedMs
        )
    }

    /**
     * Reconciles persisted state after app cold start, reboot (`BOOT_COMPLETED`), or clock change
     * (`TIME_CHANGED` / `TIMEZONE_CHANGED`). Never shortens or resets an active countdown.
     */
    fun reconcileRecord(
        existing: ProtectionOffCooldownRecord,
        nowWallMs: Long,
        nowElapsedMs: Long
    ): ProtectionOffCooldownRecord {
        if (!existing.hasActiveRecord) return existing

        val isSameBootSession = existing.lastObservedElapsedMs > 0L &&
            nowElapsedMs >= existing.lastObservedElapsedMs &&
            nowElapsedMs >= existing.bootSessionAnchorElapsedMs

        return if (isSameBootSession) {
            val sessionElapsedMs = (nowElapsedMs - existing.bootSessionAnchorElapsedMs).coerceAtLeast(0L)
            val totalElapsed = (existing.accumulatedBeforeBootMs + sessionElapsedMs)
                .coerceAtMost(COOLDOWN_DURATION_MS)
            val expectedWall = (existing.lastObservedWallMs + sessionElapsedMs).coerceAtLeast(nowWallMs.coerceAtMost(existing.lastObservedWallMs + sessionElapsedMs))
            existing.copy(
                accumulatedBeforeBootMs = totalElapsed,
                bootSessionAnchorElapsedMs = nowElapsedMs,
                lastObservedElapsedMs = nowElapsedMs,
                lastObservedWallMs = expectedWall
            )
        } else {
            // New boot session after device reboot (elapsedRealtime reset)
            val wallDelta = if (existing.lastObservedWallMs > 0L && nowWallMs >= existing.lastObservedWallMs) {
                (nowWallMs - existing.lastObservedWallMs).coerceIn(0L, COOLDOWN_DURATION_MS)
            } else {
                // Backward clock change across reboot: do not subtract elapsed time or let negative delta corrupt state
                0L
            }
            val updatedAccumulated = (existing.accumulatedBeforeBootMs + wallDelta)
                .coerceAtMost(COOLDOWN_DURATION_MS)
            existing.copy(
                accumulatedBeforeBootMs = updatedAccumulated,
                lastObservedWallMs = maxOf(existing.lastObservedWallMs, nowWallMs),
                bootSessionAnchorElapsedMs = nowElapsedMs,
                lastObservedElapsedMs = nowElapsedMs
            )
        }
    }

    /**
     * Evaluates remaining 96-hour wait duration deterministically from the persisted record
     * and live `(nowWallMs, nowElapsedMs)`.
     */
    fun evaluate(
        record: ProtectionOffCooldownRecord,
        nowWallMs: Long,
        nowElapsedMs: Long
    ): ProtectionCooldownEvaluation {
        if (!record.hasActiveRecord) {
            return ProtectionCooldownEvaluation(
                isActive = false,
                isExpiredReadyToDeactivate = false,
                remainingMs = 0L,
                days = 0L,
                hours = 0L,
                minutes = 0L,
                seconds = 0L,
                formattedRemaining = "00d 00h 00m 00s",
                wallClockTamperDetected = false
            )
        }

        val isSameBootSession = record.lastObservedElapsedMs > 0L &&
            nowElapsedMs >= record.lastObservedElapsedMs &&
            nowElapsedMs >= record.bootSessionAnchorElapsedMs

        val effectiveElapsedMs: Long
        var tamperDetected = false

        if (isSameBootSession) {
            val monotonicDelta = (nowElapsedMs - record.bootSessionAnchorElapsedMs).coerceAtLeast(0L)
            effectiveElapsedMs = (record.accumulatedBeforeBootMs + monotonicDelta)
                .coerceAtMost(COOLDOWN_DURATION_MS)

            val expectedWallNow = record.lastObservedWallMs + monotonicDelta
            if (record.lastObservedWallMs > 0L &&
                kotlin.math.abs(nowWallMs - expectedWallNow) > CLOCK_SKEW_TOLERANCE_MS
            ) {
                tamperDetected = true
            }
        } else {
            val positiveWallDelta = if (record.lastObservedWallMs > 0L && nowWallMs >= record.lastObservedWallMs) {
                (nowWallMs - record.lastObservedWallMs).coerceIn(0L, COOLDOWN_DURATION_MS)
            } else {
                if (record.lastObservedWallMs > 0L && nowWallMs < record.lastObservedWallMs - CLOCK_SKEW_TOLERANCE_MS) {
                    tamperDetected = true
                }
                0L
            }
            effectiveElapsedMs = (record.accumulatedBeforeBootMs + positiveWallDelta)
                .coerceAtMost(COOLDOWN_DURATION_MS)
        }

        val remainingMs = (COOLDOWN_DURATION_MS - effectiveElapsedMs).coerceAtLeast(0L)
        val totalSeconds = remainingMs / 1000L
        val days = totalSeconds / 86_400L
        val hours = (totalSeconds % 86_400L) / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L

        val formatted = String.format(
            Locale.US,
            "%dd %02dh %02dm %02ds",
            days,
            hours,
            minutes,
            seconds
        )

        val expired = remainingMs <= 0L
        return ProtectionCooldownEvaluation(
            isActive = !expired,
            isExpiredReadyToDeactivate = expired,
            remainingMs = remainingMs,
            days = days,
            hours = hours,
            minutes = minutes,
            seconds = seconds,
            formattedRemaining = formatted,
            wallClockTamperDetected = tamperDetected
        )
    }
}
