package com.example.engine.protection

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates temporary suspension of intrusive accessibility blocking interventions while
 * the user is completing first-time permission onboarding or user-initiated system settings steps.
 *
 * Safety invariant:
 * - Always uses a bounded timeout so monitoring and security protections can NEVER remain
 *   permanently disabled if the user abandons a permission screen mid-flow.
 * - Immediately re-arms normal protection when onboarding finishes or is paused/closed.
 */
object OnboardingSessionGuard {

    const val MAX_ONBOARDING_SUSPEND_MS = 180_000L
    const val DEFAULT_SETTINGS_GRACE_MS = 60_000L
    const val PERMISSION_PROMPT_GRACE_MS = 90_000L

    private val onboardingActive = AtomicBoolean(false)
    private val onboardingExpiresAtMs = AtomicLong(0L)
    private val settingsGraceExpiresAtMs = AtomicLong(0L)

    fun beginOnboardingSession(nowMs: Long = System.currentTimeMillis()) {
        onboardingActive.set(true)
        onboardingExpiresAtMs.set(nowMs + MAX_ONBOARDING_SUSPEND_MS)
        settingsGraceExpiresAtMs.set(
            maxOf(settingsGraceExpiresAtMs.get(), nowMs + MAX_ONBOARDING_SUSPEND_MS)
        )
    }

    fun markPermissionPromptLaunched(
        @Suppress("UNUSED_PARAMETER") step: PermissionStep,
        nowMs: Long = System.currentTimeMillis()
    ) {
        onboardingActive.set(true)
        val newExpiry = nowMs + PERMISSION_PROMPT_GRACE_MS
        onboardingExpiresAtMs.set(maxOf(onboardingExpiresAtMs.get(), newExpiry))
        settingsGraceExpiresAtMs.set(maxOf(settingsGraceExpiresAtMs.get(), newExpiry))
    }

    fun markSettingsNavigationStarted(
        durationMs: Long = DEFAULT_SETTINGS_GRACE_MS,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val safeDuration = durationMs.coerceIn(1_000L, MAX_ONBOARDING_SUSPEND_MS)
        val newExpiry = nowMs + safeDuration
        settingsGraceExpiresAtMs.set(maxOf(settingsGraceExpiresAtMs.get(), newExpiry))
    }

    fun endOnboardingSession() {
        onboardingActive.set(false)
        onboardingExpiresAtMs.set(0L)
    }

    fun clearAllSuspensions() {
        onboardingActive.set(false)
        onboardingExpiresAtMs.set(0L)
        settingsGraceExpiresAtMs.set(0L)
    }

    /**
     * Returns `true` ONLY while permission onboarding is actively in progress and within the
     * bounded safety window. Automatically expires so protection is never permanently disabled.
     */
    fun isInterventionsSuspended(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!onboardingActive.get()) return false
        val expiresAt = onboardingExpiresAtMs.get()
        if (nowMs >= expiresAt) {
            onboardingActive.set(false)
            return false
        }
        return true
    }

    /**
     * Returns `true` when either onboarding is active OR a user-initiated settings jump
     * (e.g., Battery Optimization or Always-On VPN settings) is within its temporary grace window.
     */
    fun isSettingsTamperGraceActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isInterventionsSuspended(nowMs)) return true
        return nowMs < settingsGraceExpiresAtMs.get()
    }

    internal fun resetForTests() {
        clearAllSuspensions()
    }
}
