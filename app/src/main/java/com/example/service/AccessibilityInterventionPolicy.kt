package com.example.service

import com.example.data.model.ProtectedPlatform
import java.util.Locale

/**
 * Distinct categories of events evaluated by [AegisAccessibilityService].
 * Keeps video skipping, normal app usage, search/URL filtering, app-launch blocking,
 * and anti-tamper checks strictly separated.
 */
enum class AccessibilityThreatCategory {
    NONE,
    CONFIRMED_AEGIS_UNINSTALL_TAMPER,
    ADULT_APP_LAUNCH,
    BYPASS_VPN_OR_CLONER_LAUNCH,
    BLOCKED_APK_OR_STORE_INSTALL,
    EXPLICIT_SEARCH_OR_URL_INPUT,
    BROWSER_INCOGNITO_BYPASS,
    SOCIAL_NSFW_GATE,
    EXPLICIT_CHAT_LINK,
    CONFIRMED_INAPPROPRIATE_VIDEO
}

/**
 * Safe intervention actions permitted for [AegisAccessibilityService].
 *
 * CRITICAL INVARIANTS:
 * - No intervention action may ever execute `GLOBAL_ACTION_HOME`.
 * - No generic detection event may execute `GLOBAL_ACTION_BACK`.
 * - Normal apps (Instagram, Facebook, YouTube, TikTok, browsers, Settings, etc.) are never
 *   force-closed during launch, permission onboarding, or ordinary usage.
 */
enum class InterventionAction {
    /** Leave the foreground app completely untouched. */
    NO_ACTION,

    /** Clear editable explicit search/URL input and show a non-closing Accessibility overlay. */
    CLEAR_INPUT_AND_SHOW_OVERLAY,

    /** Show a non-closing Accessibility warning overlay inside the current app without HOME/BACK. */
    SHOW_NON_CLOSING_OVERLAY,

    /**
     * Exclusively for positively detected inappropriate videos on a verified social video screen.
     * Delegates to [com.example.engine.social.VideoSkipCoordinator] (node scroll / swipe / overlay).
     */
    VIDEO_SKIP_OR_CONCEAL,

    /**
     * Exclusively for dedicated adult/porn app launches, confirmed bypass VPN/cloner launches,
     * or confirmed Aegis Shield uninstall dialogs: opens BlockedInterventionActivity cleanly
     * WITHOUT sending GLOBAL_ACTION_BACK or GLOBAL_ACTION_HOME.
     */
    LAUNCH_INTERVENTION_ACTIVITY_ONLY
}

data class InterventionDecision(
    val action: InterventionAction,
    val performGlobalBack: Boolean = false,
    val performGlobalHome: Boolean = false,
    val clearEditableSource: Boolean = false
)

/**
 * Pure, deterministic intervention policy engine for [AegisAccessibilityService].
 */
object AccessibilityInterventionPolicy {

    /**
     * Packages that represent normal user apps, system surfaces, browsers, or messaging apps
     * and must NEVER be classified as dedicated adult apps or bypass VPN/cloner launches.
     */
    fun isNormalUserOrSystemApp(packageName: String): Boolean {
        val lower = packageName.lowercase(Locale.US)
        if (lower.isEmpty()) return true
        if (ProtectedPlatform.fromPackageName(lower) != null) return true
        if (lower in PROTECTED_NORMAL_PACKAGES) return true
        return lower.startsWith("com.android.") ||
            lower.startsWith("com.google.android.") ||
            lower.startsWith("android") ||
            lower.contains("settings") ||
            lower.contains("launcher") ||
            lower.contains("permission") ||
            lower.contains("packageinstaller") ||
            lower.contains("securitycenter") ||
            lower.contains("safecenter") ||
            lower.contains("systemui")
    }

    /**
     * Decides the exact, minimal, non-destructive action for a classified accessibility event.
     */
    fun decide(
        category: AccessibilityThreatCategory,
        foregroundPackage: String,
        onboardingSuspended: Boolean,
        isVideoSurfaceVerified: Boolean = false,
        hasEditableSource: Boolean = false
    ): InterventionDecision {
        // Rule 1: Never interfere during permission onboarding
        if (onboardingSuspended) {
            return InterventionDecision(action = InterventionAction.NO_ACTION)
        }

        return when (category) {
            AccessibilityThreatCategory.NONE ->
                InterventionDecision(action = InterventionAction.NO_ACTION)

            AccessibilityThreatCategory.CONFIRMED_INAPPROPRIATE_VIDEO -> {
                if (!isVideoSurfaceVerified || foregroundPackage.isBlank()) {
                    InterventionDecision(action = InterventionAction.NO_ACTION)
                } else {
                    InterventionDecision(
                        action = InterventionAction.VIDEO_SKIP_OR_CONCEAL,
                        performGlobalBack = false,
                        performGlobalHome = false
                    )
                }
            }

            AccessibilityThreatCategory.EXPLICIT_SEARCH_OR_URL_INPUT ->
                InterventionDecision(
                    action = InterventionAction.CLEAR_INPUT_AND_SHOW_OVERLAY,
                    performGlobalBack = false,
                    performGlobalHome = false,
                    clearEditableSource = hasEditableSource
                )

            AccessibilityThreatCategory.BROWSER_INCOGNITO_BYPASS,
            AccessibilityThreatCategory.SOCIAL_NSFW_GATE,
            AccessibilityThreatCategory.EXPLICIT_CHAT_LINK,
            AccessibilityThreatCategory.BLOCKED_APK_OR_STORE_INSTALL ->
                InterventionDecision(
                    action = InterventionAction.SHOW_NON_CLOSING_OVERLAY,
                    performGlobalBack = false,
                    performGlobalHome = false,
                    clearEditableSource = hasEditableSource
                )

            AccessibilityThreatCategory.ADULT_APP_LAUNCH,
            AccessibilityThreatCategory.BYPASS_VPN_OR_CLONER_LAUNCH -> {
                // Hard safety net: normal apps can never be closed as adult/bypass app launches
                if (isNormalUserOrSystemApp(foregroundPackage)) {
                    InterventionDecision(action = InterventionAction.NO_ACTION)
                } else {
                    InterventionDecision(
                        action = InterventionAction.LAUNCH_INTERVENTION_ACTIVITY_ONLY,
                        performGlobalBack = false,
                        performGlobalHome = false
                    )
                }
            }

            AccessibilityThreatCategory.CONFIRMED_AEGIS_UNINSTALL_TAMPER ->
                InterventionDecision(
                    action = InterventionAction.LAUNCH_INTERVENTION_ACTIVITY_ONLY,
                    performGlobalBack = false,
                    performGlobalHome = false
                )
        }
    }

    /**
     * Verifies that a video skip/conceal action is still targeting the exact active foreground
     * social video screen and is not running during permission onboarding.
     */
    fun canExecuteVideoSkipOrConceal(
        targetPackage: String,
        currentForegroundPackage: String,
        onboardingSuspended: Boolean,
        isVideoSurfaceVerified: Boolean
    ): Boolean {
        if (onboardingSuspended) return false
        if (!isVideoSurfaceVerified) return false
        if (targetPackage.isBlank() || currentForegroundPackage.isBlank()) return false
        return targetPackage == currentForegroundPackage
    }

    private val PROTECTED_NORMAL_PACKAGES = setOf(
        "com.instagram.android",
        "com.instagram.lite",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.facebook.orca",
        "com.facebook.mlite",
        "com.google.android.youtube",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.snapchat.android",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.discord",
        "com.reddit.frontpage",
        "com.twitter.android",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "org.mozilla.firefox",
        "com.brave.browser",
        "com.opera.browser",
        "com.microsoft.emmx",
        "com.sec.android.app.sbrowser",
        "com.duckduckgo.mobile.android",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "com.yandex.browser",
        "com.UCMobile.intl",
        "com.android.vending"
    )
}
