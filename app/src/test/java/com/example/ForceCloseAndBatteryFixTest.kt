package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.engine.ContentFilterEngine
import com.example.engine.ai.VisionRuntimeState
import com.example.engine.protection.LayerHealthState
import com.example.engine.protection.OnboardingSessionGuard
import com.example.engine.protection.PermissionStep
import com.example.engine.protection.ProtectionEnvironmentSnapshot
import com.example.engine.protection.ProtectionStatusManager
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.VideoSkipCoordinator
import com.example.engine.social.VideoSkipHost
import com.example.engine.social.VideoSkipOutcome
import com.example.service.AccessibilityInterventionPolicy
import com.example.service.AccessibilityThreatCategory
import com.example.service.InterventionAction
import com.example.service.SystemGuardChecker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForceCloseAndBatteryFixTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        OnboardingSessionGuard.resetForTests()
        ContentFilterEngine.updateSnapshot(
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            customRules = emptyList(),
            enabledPlatforms = setOf("instagram", "facebook", "youtube", "tiktok", "chrome", "reddit", "x"),
            strictLockArmed = true,
            permanentLockArmed = false,
            totalProtectionArmed = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true
        )
    }

    @After
    fun tearDown() {
        OnboardingSessionGuard.resetForTests()
    }

    // -------------------------------------------------------------------------
    // 1. Opening normal apps NEVER triggers HOME or BACK actions or false blocks
    // -------------------------------------------------------------------------

    @Test
    fun openingNormalAppsNeverTriggersHomeOrBackOrFalseAdultAppBlocks() {
        val normalApps = listOf(
            "com.instagram.android",
            "com.facebook.katana",
            "com.google.android.youtube",
            "com.zhiliaoapp.musically",
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.whatsapp",
            "com.android.vending",
            "com.android.settings",
            "com.google.android.apps.nexuslauncher"
        )

        for (pkg in normalApps) {
            assertTrue("Expected $pkg to be recognized as a normal/system app", AccessibilityInterventionPolicy.isNormalUserOrSystemApp(pkg))
            assertFalse("Normal app $pkg must never match adult app package", ContentFilterEngine.isAdultOrPornAppPackage(pkg))
            assertFalse("Normal app $pkg must never match cloner package", ContentFilterEngine.isClonerOrParallelSpacePackage(pkg))

            // Even if misclassified as ADULT_APP_LAUNCH or BYPASS_VPN_OR_CLONER_LAUNCH, policy enforces NO_ACTION
            val launchDecision = AccessibilityInterventionPolicy.decide(
                category = AccessibilityThreatCategory.ADULT_APP_LAUNCH,
                foregroundPackage = pkg,
                onboardingSuspended = false
            )
            assertEquals(InterventionAction.NO_ACTION, launchDecision.action)
            assertFalse(launchDecision.performGlobalHome)
            assertFalse(launchDecision.performGlobalBack)

            val normalUsageDecision = AccessibilityInterventionPolicy.decide(
                category = AccessibilityThreatCategory.NONE,
                foregroundPackage = pkg,
                onboardingSuspended = false
            )
            assertEquals(InterventionAction.NO_ACTION, normalUsageDecision.action)
            assertFalse(normalUsageDecision.performGlobalHome)
            assertFalse(normalUsageDecision.performGlobalBack)
        }

        // Common English words that were previously false-positived via CORE_ADULT_DOMAINS bases
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("Candy Crush Saga").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("go deeper into android architecture").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("blacked out curtains for bedroom").blocked)
        assertFalse(ContentFilterEngine.evaluateAppStoreOrApkInstall("Candy Crush Saga").blocked)

        // Normal Reddit/X/Telegram posts mentioning "mature content" / "sensitive content" must NOT false-trigger
        assertEquals(
            null,
            ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(
                "com.reddit.frontpage",
                "game rating discussion about mature content labels"
            )
        )
        assertEquals(
            null,
            ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(
                "org.telegram.messenger",
                "news update on sensitive content policy changes"
            )
        )

        // Benign Battery Optimization & App Settings screens mentioning Aegis Shield must NOT trigger tamper guard
        assertFalse(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "aegis shield battery usage unrestricted allow background usage",
                packageName = "com.android.settings",
                isDeviceAdminActive = true
            )
        )
        assertFalse(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "aegis shield battery optimization not optimized",
                packageName = "com.miui.securitycenter",
                isDeviceAdminActive = true
            )
        )
    }

    // -------------------------------------------------------------------------
    // 2. Permission onboarding suspends intrusive actions safely & re-arms after
    // -------------------------------------------------------------------------

    @Test
    fun permissionOnboardingSuspendsIntrusiveActionsAndReArmsAutomatically() {
        val t0 = 1_000_000L
        assertFalse(OnboardingSessionGuard.isInterventionsSuspended(t0))

        // Start unified permission setup
        OnboardingSessionGuard.beginOnboardingSession(nowMs = t0)
        assertTrue(OnboardingSessionGuard.isInterventionsSuspended(t0 + 1_000L))
        assertTrue(OnboardingSessionGuard.isSettingsTamperGraceActive(t0 + 1_000L))

        // During onboarding, EVERY threat category resolves to NO_ACTION (never closes apps/settings)
        for (category in AccessibilityThreatCategory.entries) {
            val decision = AccessibilityInterventionPolicy.decide(
                category = category,
                foregroundPackage = "com.android.settings",
                onboardingSuspended = OnboardingSessionGuard.isInterventionsSuspended(t0 + 5_000L),
                isVideoSurfaceVerified = true,
                hasEditableSource = true
            )
            assertEquals("Category $category must not interfere during onboarding", InterventionAction.NO_ACTION, decision.action)
            assertFalse(decision.performGlobalBack)
            assertFalse(decision.performGlobalHome)
        }

        // Video skip/conceal is also suspended during onboarding
        assertFalse(
            AccessibilityInterventionPolicy.canExecuteVideoSkipOrConceal(
                targetPackage = "com.instagram.android",
                currentForegroundPackage = "com.instagram.android",
                onboardingSuspended = OnboardingSessionGuard.isInterventionsSuspended(t0 + 5_000L),
                isVideoSurfaceVerified = true
            )
        )

        // Launching a specific permission step keeps suspension alive cleanly
        OnboardingSessionGuard.markPermissionPromptLaunched(
            step = PermissionStep.BATTERY_OPTIMIZATION,
            nowMs = t0 + 10_000L
        )
        assertTrue(OnboardingSessionGuard.isInterventionsSuspended(t0 + 20_000L))

        // Completing onboarding immediately re-arms normal protection
        OnboardingSessionGuard.endOnboardingSession()
        assertFalse(OnboardingSessionGuard.isInterventionsSuspended(t0 + 20_001L))

        // Safety timeout invariant: even if onboarding is abandoned, protection NEVER stays permanently disabled
        OnboardingSessionGuard.beginOnboardingSession(nowMs = t0)
        assertFalse(
            OnboardingSessionGuard.isInterventionsSuspended(
                nowMs = t0 + OnboardingSessionGuard.MAX_ONBOARDING_SUSPEND_MS + 1L
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. Generic security events NEVER execute HOME or BACK or close foreground app
    // -------------------------------------------------------------------------

    @Test
    fun genericSecurityEventsNeverExecuteGlobalHomeOrGlobalBackOrForceCloseApp() {
        val genericCategories = listOf(
            AccessibilityThreatCategory.EXPLICIT_SEARCH_OR_URL_INPUT,
            AccessibilityThreatCategory.BROWSER_INCOGNITO_BYPASS,
            AccessibilityThreatCategory.SOCIAL_NSFW_GATE,
            AccessibilityThreatCategory.EXPLICIT_CHAT_LINK,
            AccessibilityThreatCategory.BLOCKED_APK_OR_STORE_INSTALL
        )

        for (category in genericCategories) {
            val decision = AccessibilityInterventionPolicy.decide(
                category = category,
                foregroundPackage = "com.android.chrome",
                onboardingSuspended = false,
                hasEditableSource = true
            )
            assertFalse("Category $category must NEVER perform GLOBAL_ACTION_HOME", decision.performGlobalHome)
            assertFalse("Category $category must NEVER perform GLOBAL_ACTION_BACK", decision.performGlobalBack)
            assertTrue(
                "Category $category must use non-closing overlay (never force-closing Activity)",
                decision.action == InterventionAction.CLEAR_INPUT_AND_SHOW_OVERLAY ||
                    decision.action == InterventionAction.SHOW_NON_CLOSING_OVERLAY
            )
        }

        // Even dedicated adult app launch & confirmed uninstall tamper NEVER execute GLOBAL_ACTION_HOME or BACK
        val adultAppDecision = AccessibilityInterventionPolicy.decide(
            category = AccessibilityThreatCategory.ADULT_APP_LAUNCH,
            foregroundPackage = "com.pornhub.android",
            onboardingSuspended = false
        )
        assertEquals(InterventionAction.LAUNCH_INTERVENTION_ACTIVITY_ONLY, adultAppDecision.action)
        assertFalse(adultAppDecision.performGlobalHome)
        assertFalse(adultAppDecision.performGlobalBack)

        val tamperDecision = AccessibilityInterventionPolicy.decide(
            category = AccessibilityThreatCategory.CONFIRMED_AEGIS_UNINSTALL_TAMPER,
            foregroundPackage = "com.google.android.packageinstaller",
            onboardingSuspended = false
        )
        assertEquals(InterventionAction.LAUNCH_INTERVENTION_ACTIVITY_ONLY, tamperDecision.action)
        assertFalse(tamperDecision.performGlobalHome)
        assertFalse(tamperDecision.performGlobalBack)
    }

    // -------------------------------------------------------------------------
    // 4. Confirmed inappropriate video still uses existing skip/conceal mechanism
    // -------------------------------------------------------------------------

    @Test
    fun confirmedInappropriateVideoUsesExistingSkipAndConcealOnlyOnVerifiedForegroundScreen() {
        // Requires matching foreground package & verified video surface
        assertTrue(
            AccessibilityInterventionPolicy.canExecuteVideoSkipOrConceal(
                targetPackage = "com.instagram.android",
                currentForegroundPackage = "com.instagram.android",
                onboardingSuspended = false,
                isVideoSurfaceVerified = true
            )
        )
        // If user switched apps before callback ran, skip/conceal is rejected safely
        assertFalse(
            AccessibilityInterventionPolicy.canExecuteVideoSkipOrConceal(
                targetPackage = "com.instagram.android",
                currentForegroundPackage = "com.whatsapp",
                onboardingSuspended = false,
                isVideoSurfaceVerified = true
            )
        )
        // Non-video screen is rejected
        assertFalse(
            AccessibilityInterventionPolicy.canExecuteVideoSkipOrConceal(
                targetPackage = "com.instagram.android",
                currentForegroundPackage = "com.instagram.android",
                onboardingSuspended = false,
                isVideoSurfaceVerified = false
            )
        )

        val decision = AccessibilityInterventionPolicy.decide(
            category = AccessibilityThreatCategory.CONFIRMED_INAPPROPRIATE_VIDEO,
            foregroundPackage = "com.instagram.android",
            onboardingSuspended = false,
            isVideoSurfaceVerified = true
        )
        assertEquals(InterventionAction.VIDEO_SKIP_OR_CONCEAL, decision.action)
        assertFalse(decision.performGlobalHome)

        // Existing VideoSkipCoordinator still skips vertical Reels via node scroll / swipe / overlay fallback
        val reelCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        var outcome: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = reelCard,
            platformName = "Instagram",
            reason = "Sexual video detected",
            signature = "verified_reel_sig",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer() = true
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit) = false
                override fun tryNavigateBack() = false
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String) = true
            }
        ) { outcome = it }
        assertEquals(VideoSkipOutcome.SKIPPED_VIA_NODE_SCROLL, outcome)
    }

    // -------------------------------------------------------------------------
    // 5. Battery Survival permission status verified from Android's real PowerManager
    // -------------------------------------------------------------------------

    @Test
    fun batterySurvivalStatusReadsRealAndroidPowerManagerAndHandlesOemRestrictionsHonestly() {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val shadowPowerManager = Shadows.shadowOf(powerManager)

        // Manifest declares REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        assertTrue(
            "AndroidManifest must declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            pkgInfo.requestedPermissions?.contains(android.Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) == true
        )

        // Initially NOT exempt in Android PowerManager -> must report false (never assumed granted)
        shadowPowerManager.setIgnoringBatteryOptimizations(context.packageName, false)
        assertFalse(SystemGuardChecker.isBatteryOptimizationIgnored(context))
        val initialStatus = SystemGuardChecker.inspectBatterySurvivalStatus(context)
        assertFalse(initialStatus.isIgnoringBatteryOptimizations)
        assertFalse(initialStatus.isUnrestrictedInAndroid)

        // Direct request intent targets ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS for this package
        val directIntent = SystemGuardChecker.buildDirectBatteryOptimizationRequestIntent(context.packageName)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, directIntent.action)
        assertEquals("package:${context.packageName}", directIntent.dataString)

        // Once Android actually grants exemption in PowerManager -> reports true honestly
        shadowPowerManager.setIgnoringBatteryOptimizations(context.packageName, true)
        assertTrue(SystemGuardChecker.isBatteryOptimizationIgnored(context))
        val grantedStatus = SystemGuardChecker.inspectBatterySurvivalStatus(context)
        assertTrue(grantedStatus.isIgnoringBatteryOptimizations)

        // OEM / OS background restriction check: even if Doze exemption is true, if backgroundRestricted=true
        // the layer MUST NOT be marked ACTIVE or granted!
        val oemRestrictedEnv = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = true,
            setupInitiated = true,
            sdkInt = 34,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnRunning = true,
            vpnInterfaceEstablished = true,
            dnsOperational = true,
            accessibilitySettingEnabled = true,
            accessibilityServiceConnected = true,
            deviceAdminActive = true,
            batteryOptimizationIgnored = true,
            backgroundRestrictedByOs = true,
            hasAggressiveOemBatteryPolicy = true,
            oemManufacturerName = "Xiaomi",
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            vpnDesiredActive = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true,
            visualSamplingSupported = true,
            visualAnalysisState = VisionRuntimeState.ACTIVE,
            antiBypassActive = true
        )
        val oemEval = ProtectionStatusManager.evaluate(oemRestrictedEnv)
        val bgLayer = oemEval.layers.first { it.id == ProtectionStatusManager.LAYER_BACKGROUND_ALERTS }
        assertEquals(LayerHealthState.NEEDS_PERMISSION, bgLayer.state)
        assertTrue(PermissionStep.BATTERY_OPTIMIZATION in oemEval.missingPermissions)
        assertFalse(oemEval.isTotalProtectionActive)
        assertTrue(bgLayer.detail.contains("Xiaomi", ignoreCase = true))

        // Aggressive OEM detection works across major Android OEMs
        assertTrue(SystemGuardChecker.hasAggressiveOemBatteryPolicy("Xiaomi"))
        assertTrue(SystemGuardChecker.hasAggressiveOemBatteryPolicy("OPPO"))
        assertTrue(SystemGuardChecker.hasAggressiveOemBatteryPolicy("vivo"))
        assertTrue(SystemGuardChecker.hasAggressiveOemBatteryPolicy("samsung"))
        assertFalse(SystemGuardChecker.hasAggressiveOemBatteryPolicy("Google"))
    }
}
