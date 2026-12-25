package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.local.ShieldLayers
import com.example.data.model.ProtectedPlatform
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.engine.FilterMatchResult
import com.example.engine.ai.MultiFrameVisualAggregator
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.diagnostics.AegisLiveDiagnostics
import com.example.engine.protection.AdultAppInstallGuard
import com.example.engine.protection.AppInstallSource
import com.example.engine.protection.NetworkBypassMonitor
import com.example.engine.protection.OnboardingSessionGuard
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.FeedProtectionDecision
import com.example.engine.social.FeedShieldOverlayController
import com.example.engine.social.RecommendationFeedProtector
import com.example.engine.social.ShortFormFeedBlocker
import com.example.engine.social.VideoSkipCoordinator
import com.example.engine.social.VideoSkipHost
import com.example.engine.social.VideoSkipOutcome
import com.example.engine.video.DeviceVideoAction
import com.example.engine.video.DeviceWideVideoProtector
import com.example.engine.video.LocalVideoLibraryScanner
import com.example.ui.BlockedInterventionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Layer 2 + Anti-Tamper + Anti-Bypass + On-Device Sexual Video Monitor:
 * 1) Intercepts explicit pornography searches, URLs, and explicit results across supported
 *    social media apps and browsers.
 * 2) Monitors supported social media video surfaces (Instagram Reels, YouTube Shorts & videos,
 *    Facebook Reels & videos, TikTok, Snapchat Spotlight, Reddit/X videos) using adaptive
 *    on-device visual sampling + multi-signal contextual classification so ONLY sexual or
 *    clearly sexually suggestive videos are auto-skipped or concealed — clean videos (comedy,
 *    sports, fitness, Islamic content, education, medical, news, normal dance) play normally.
 * 3) Verifies automatic skip outcomes via Accessibility node scroll or GestureResultCallback,
 *    falling back to permitted Accessibility overlay concealment if skipping fails/cancels.
 * 4) Blocks Free VPN / Proxy / Tor bypass apps, App Cloners, Browser Incognito/DoH bypasses,
 *    and guards against unauthorized uninstall/tampering.
 */
class AegisAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val visionExecutor = Executors.newSingleThreadExecutor()
    private val repository: AegisRepository by lazy {
        AegisRepository.getInstance(applicationContext)
    }
    private val visionAnalyzer: OnDeviceVisionAnalyzer by lazy {
        val am = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        OnDeviceVisionAnalyzer(
            context = applicationContext,
            lowRamMode = am?.isLowRamDevice == true
        )
    }
    private val feedOverlayController: FeedShieldOverlayController by lazy {
        // Must pass AccessibilityService context (NOT applicationContext) for TYPE_ACCESSIBILITY_OVERLAY
        FeedShieldOverlayController(this)
    }
    private val powerManager: PowerManager? by lazy {
        applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }
    private val visualScanInFlight = AtomicBoolean(false)

    @Volatile
    private var videoMonitorJob: Job? = null

    @Volatile
    private var monitoredVideoPackage: String = ""

    @Volatile
    private var connectedAtTimestamp = 0L

    @Volatile
    private var lastInterceptTimestamp = 0L

    @Volatile
    private var lastTamperInterceptTimestamp = 0L

    @Volatile
    private var lastVpnAutoHealTimestamp = 0L

    @Volatile
    private var lastAiVisualScanTimestamp = 0L

    @Volatile
    private var lastAiActionTimestamp = 0L

    @Volatile
    private var lastLoggedAiSignature = ""

    @Volatile
    private var lastLoggedAiSignatureTimestamp = 0L

    @Volatile
    private var currentActivePackage = ""

    @Volatile
    private var vpnHealWindowStartMs = 0L

    @Volatile
    private var vpnHealAttemptsInWindow = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectedAtTimestamp = System.currentTimeMillis()
        _isConnected.value = true
        vpnHealAttemptsInWindow = 0
        OnDeviceVisionAnalyzer.resetRuntimeHealth()
        // Ensure repository & synchronous lock flags are initialized immediately on service bind
        repository.hashCode()
        NetworkBypassMonitor.startMonitoring(applicationContext)
        serviceScope.launch {
            LocalVideoLibraryScanner.hydrateFlaggedVideoNames(repository)
        }
        autoHealVpnIfNeeded()
        val modeNote = if (ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) " (Uninstallable Test Mode)" else ""
        AegisLiveDiagnostics.log("A11Y", "Accessibility Shield connected & armed$modeNote")
        Log.d(TAG, "AegisAccessibilityService connected$modeNote")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        visionAnalyzer.onTrimMemory(level)
        LocalVideoLibraryScanner.onTrimMemory(level)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) {
            // Our own TYPE_ACCESSIBILITY_OVERLAY emits events under our packageName when focused/tapped.
            // Only hide overlays & stop background video monitor when user enters one of our Activities.
            val className = event.className?.toString().orEmpty()
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                className.contains("Activity", ignoreCase = true)
            ) {
                currentActivePackage = pkg
                stopBackgroundVideoMonitor()
                feedOverlayController.hideAll()
            }
            return
        }
        // Ignore transient SystemUI / IME / keyboard events so status-bar updates and overlays
        // NEVER overwrite currentActivePackage or kill the active video monitor.
        val isTransientOverlayPkg = isTransientSystemOrImePackage(pkg)
        if (!isTransientOverlayPkg && pkg != currentActivePackage) {
            val isProtectedSocialOrBrowser = ProtectedPlatform.fromPackageName(pkg) != null
            val isDeviceVideoApp = DeviceWideVideoProtector.isSupportedDeviceVideoPackage(pkg)
            val isWindowSwitch = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            if (isProtectedSocialOrBrowser || isDeviceVideoApp || isWindowSwitch) {
                currentActivePackage = pkg
                MultiFrameVisualAggregator.resetStream()
                DeviceWideVideoProtector.resetPackageHistory()
                if (!isProtectedSocialOrBrowser && !isDeviceVideoApp) {
                    stopBackgroundVideoMonitor()
                    feedOverlayController.hideAll()
                }
            }
        }

        val now = System.currentTimeMillis()

        // During active permission onboarding, suspend all intrusive blocking/intervention actions
        // so system permission screens and normal apps are never closed or interrupted.
        if (OnboardingSessionGuard.isInterventionsSuspended(now)) {
            stopBackgroundVideoMonitor()
            feedOverlayController.hideAll()
            return
        }

        autoHealVpnIfNeeded()

        // HIGHEST PRIORITY (runs BEFORE general cooldown): Anti-Uninstall & Tamper Guard
        // Disabled while ALLOW_INSTANT_UNINSTALL is true so the user can freely test and uninstall.
        val isAntiUninstallArmed = !ContentFilterEngine.ALLOW_INSTANT_UNINSTALL && (
            ContentFilterEngine.isStrictLockArmed() ||
                SystemGuardChecker.isDeviceAdminActive(applicationContext)
            )
        if (isAntiUninstallArmed &&
            ContentFilterEngine.isAntiUninstallSurfacePackage(pkg) &&
            now - lastTamperInterceptTimestamp >= TAMPER_INTERCEPT_COOLDOWN_MS
        ) {
            if (isTamperingWithAegis(pkg, event)) {
                lastTamperInterceptTimestamp = now
                lastInterceptTimestamp = now
                stopBackgroundVideoMonitor()
                feedOverlayController.hideAll()
                triggerBlockIntervention(
                    category = AccessibilityThreatCategory.CONFIRMED_AEGIS_UNINSTALL_TAMPER,
                    foregroundPackage = pkg,
                    platformKey = "system_settings",
                    platformName = "Uninstall & Settings Guard",
                    layer = ShieldLayers.TAMPER_GUARD,
                    matchedRule = "Anti-Tamper Guard blocked uninstall, deactivation, or settings bypass",
                    sourceNode = null
                )
                return
            }
        }

        // Always keep the periodic visual video monitor armed on BOTH supported social feeds AND
        // device-wide video playback apps (Gallery, Photos, Files, VLC, MX Player, OEM Players, Browsers)
        // BEFORE general cooldown returns.
        if (ContentFilterEngine.isAiSocialShieldEnabled()) {
            if (pkg in VIDEO_MONITOR_PACKAGES) {
                val videoPlatform = ProtectedPlatform.fromPackageName(pkg)
                if (videoPlatform != null && ContentFilterEngine.isPlatformProtected(videoPlatform.key)) {
                    ensureBackgroundVideoMonitorRunning(pkg, videoPlatform)
                }
            } else if (DeviceWideVideoProtector.isSupportedDeviceVideoPackage(pkg)) {
                ensureDeviceWideVideoMonitorRunning(pkg)
            }
        }

        val cooldown = if (ContentFilterEngine.isNightStrictWindowNow()) {
            NIGHT_INTERCEPT_COOLDOWN_MS
        } else {
            INTERCEPT_COOLDOWN_MS
        }
        val isScrollEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        if (!isScrollEvent && now - lastInterceptTimestamp < cooldown) return

        // 0. Dedicated Installed Adult / Porn App Launch Blocker (catches both static package patterns
        //    AND dynamically installed adult apps flagged via PackageInstallMonitorReceiver app labels)
        if (!AdultAppInstallGuard.isProtectedLegitimatePackage(pkg) &&
            AdultAppInstallGuard.isKnownAdultOrFlaggedPackage(pkg)
        ) {
            lastInterceptTimestamp = now
            stopBackgroundVideoMonitor()
            val detail = AdultAppInstallGuard.getFlaggedReasonForPackage(pkg)
                ?: "Adult / porn app blocked ($pkg)"
            triggerBlockIntervention(
                category = AccessibilityThreatCategory.ADULT_APP_LAUNCH,
                foregroundPackage = pkg,
                platformKey = "adult_app",
                platformName = "Adult / Porn App Blocker",
                layer = ShieldLayers.APP_INSTALL_GUARD,
                matchedRule = detail,
                sourceNode = null
            )
            return
        }

        // 1. Free VPN, Proxy & Tor Browser Bypass Blocker (never matches normal apps)
        if (ContentFilterEngine.isStrictLockArmed() &&
            !AccessibilityInterventionPolicy.isNormalUserOrSystemApp(pkg) &&
            isBypassVpnOrTorPackage(pkg)
        ) {
            lastInterceptTimestamp = now
            stopBackgroundVideoMonitor()
            triggerBlockIntervention(
                category = AccessibilityThreatCategory.BYPASS_VPN_OR_CLONER_LAUNCH,
                foregroundPackage = pkg,
                platformKey = "vpn_bypass",
                platformName = "VPN / Proxy Bypass Blocker",
                layer = ShieldLayers.TAMPER_GUARD,
                matchedRule = "Bypass VPN / Tor app blocked ($pkg)",
                sourceNode = null
            )
            return
        }

        // 1b. App Cloner / Parallel Space / Dual Space Bypass Blocker (never matches normal apps)
        if (ContentFilterEngine.isStrictLockArmed() &&
            !AccessibilityInterventionPolicy.isNormalUserOrSystemApp(pkg) &&
            ContentFilterEngine.isClonerOrParallelSpacePackage(pkg)
        ) {
            lastInterceptTimestamp = now
            stopBackgroundVideoMonitor()
            triggerBlockIntervention(
                category = AccessibilityThreatCategory.BYPASS_VPN_OR_CLONER_LAUNCH,
                foregroundPackage = pkg,
                platformKey = "cloner_bypass",
                platformName = "App Cloner / Parallel Space Blocker",
                layer = ShieldLayers.TAMPER_GUARD,
                matchedRule = "Parallel Space / App Cloner blocked ($pkg)",
                sourceNode = null
            )
            return
        }

        // 2b. Multi-Source Adult / Bypass App Install Guard:
        //     Play Store, 3P Stores, Package Installers, File Managers (.apk), & Browser APK Downloads
        if (pkg in APP_STORE_PACKAGES ||
            pkg in PACKAGE_INSTALLER_PACKAGES ||
            pkg in AdultAppInstallGuard.FILE_MANAGER_PACKAGES ||
            pkg in BROWSER_PACKAGES
        ) {
            val installBlock = detectBlockedAppInstallOrStoreListing(event, pkg)
            if (installBlock != null) {
                lastInterceptTimestamp = now
                val (matchedNode, match) = installBlock
                val surface = when {
                    pkg in PACKAGE_INSTALLER_PACKAGES -> "APK Installer Guard"
                    pkg in AdultAppInstallGuard.FILE_MANAGER_PACKAGES -> "File Manager APK Guard"
                    pkg in BROWSER_PACKAGES -> "Browser APK Download Guard"
                    else -> "App Store Install Guard"
                }
                triggerBlockIntervention(
                    category = AccessibilityThreatCategory.BLOCKED_APK_OR_STORE_INSTALL,
                    foregroundPackage = pkg,
                    platformKey = "app_install_guard",
                    platformName = surface,
                    layer = ShieldLayers.APP_INSTALL_GUARD,
                    matchedRule = "${match.category}: ${match.matchedRule}",
                    sourceNode = matchedNode
                )
                return
            }
        }

        // 2c. WhatsApp / Messenger / Discord Explicit Link Guard (non-closing; normal chats untouched)
        if (pkg in CHAT_LINK_GUARD_PACKAGES) {
            val root = rootInActiveWindow
            if (root != null) {
                val linkMatch = detectExplicitChatLink(root)
                if (linkMatch != null) {
                    lastInterceptTimestamp = now
                    triggerBlockIntervention(
                        category = AccessibilityThreatCategory.EXPLICIT_CHAT_LINK,
                        foregroundPackage = pkg,
                        platformKey = "chat_links",
                        platformName = "Chat Link & WebView Guard",
                        layer = ShieldLayers.APP_SEARCH_GUARD,
                        matchedRule = "${linkMatch.category}: ${linkMatch.matchedRule}",
                        sourceNode = null
                    )
                    return
                }
            }
            return
        }

        // 3. Check if active app is a protected social/browser platform
        val platform = ProtectedPlatform.fromPackageName(pkg) ?: return
        if (!ContentFilterEngine.isPlatformProtected(platform.key)) {
            stopBackgroundVideoMonitor()
            return
        }

        // 4. Browser Incognito Mode Guard (strict browser chrome UI indicators only; non-closing)
        if (pkg in BROWSER_PACKAGES) {
            val root = rootInActiveWindow
            if (root != null && detectIncognitoOrSecureDnsBypass(root)) {
                lastInterceptTimestamp = now
                triggerBlockIntervention(
                    category = AccessibilityThreatCategory.BROWSER_INCOGNITO_BYPASS,
                    foregroundPackage = pkg,
                    platformKey = platform.key,
                    platformName = "${platform.displayName} (Private Mode)",
                    layer = ShieldLayers.APP_SEARCH_GUARD,
                    matchedRule = "Incognito / Private Mode detected",
                    sourceNode = null
                )
                return
            }
        }

        val root = rootInActiveWindow

        // 5. Reddit / X / Telegram NSFW & 18+ Gate Guard (non-closing)
        if (root != null && pkg in NSFW_TOGGLE_GUARD_PACKAGES) {
            val nsfwGuardHit = detectNsfwSettingsOrGate(pkg, root)
            if (nsfwGuardHit != null) {
                lastInterceptTimestamp = now
                triggerBlockIntervention(
                    category = AccessibilityThreatCategory.SOCIAL_NSFW_GATE,
                    foregroundPackage = pkg,
                    platformKey = platform.key,
                    platformName = "${platform.displayName} (NSFW Guard)",
                    layer = ShieldLayers.APP_SEARCH_GUARD,
                    matchedRule = nsfwGuardHit,
                    sourceNode = null
                )
                return
            }
        }

        // 6. Fast check ONLY on actively typed editable search/URL input events (never on generic app launch/UI events)
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && event.source?.isEditable == true) {
            val eventText = event.text.joinToString(" ").trim()
            if (eventText.length >= 3) {
                val match = ContentFilterEngine.evaluateSearchOrUrl(eventText)
                if (match.blocked) {
                    lastInterceptTimestamp = now
                    triggerBlockIntervention(
                        category = AccessibilityThreatCategory.EXPLICIT_SEARCH_OR_URL_INPUT,
                        foregroundPackage = pkg,
                        platformKey = platform.key,
                        platformName = platform.displayName,
                        layer = ShieldLayers.APP_SEARCH_GUARD,
                        matchedRule = "${match.category}: ${match.matchedRule}",
                        sourceNode = event.source
                    )
                    return
                }
            }
        }

        // 7. Scan ONLY editable search inputs & browser URL bars (non-closing; clears query & shows overlay)
        if (root == null) return
        val matchPair = scanActivePlatformWindow(pkg, root)
        if (matchPair != null) {
            lastInterceptTimestamp = now
            feedOverlayController.hideAll()
            val (matchedNode, match) = matchPair
            triggerBlockIntervention(
                category = AccessibilityThreatCategory.EXPLICIT_SEARCH_OR_URL_INPUT,
                foregroundPackage = pkg,
                platformKey = platform.key,
                platformName = platform.displayName,
                layer = ShieldLayers.APP_SEARCH_GUARD,
                matchedRule = "${match.category}: ${match.matchedRule}",
                sourceNode = matchedNode
            )
            return
        }

        // 7b. Deterministic Short-Form & Discovery Feed Blocker (Instagram Reels/Explore,
        //     YouTube Shorts, Facebook Reels, TikTok For You, Snapchat Spotlight).
        //     Zero AI mistakes, zero thirst-trap frames visible, normal DMs/videos stay open!
        if (ContentFilterEngine.isShortFormFeedBlockerEnabled() &&
            ShortFormFeedBlocker.isSupportedPackage(pkg)
        ) {
            val shortFormMatch = ShortFormFeedBlocker.detectLiveSurface(pkg, root)
            if (shortFormMatch.blocked) {
                lastInterceptTimestamp = now
                stopBackgroundVideoMonitor()
                val sig = "short_form_${pkg}_${shortFormMatch.surfaceLabel.hashCode()}"
                AegisLiveDiagnostics.log(
                    "SHORT_FEED",
                    "Blocked ${shortFormMatch.surfaceLabel} (${shortFormMatch.matchedIndicator})"
                )
                feedOverlayController.showShortFormFeedBlockedOverlay(
                    platformName = shortFormMatch.platformName,
                    surfaceLabel = shortFormMatch.surfaceLabel,
                    signature = sig,
                    onLeaveShortFormFeed = {
                        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
                    }
                )
                recordDeduplicatedAiEvent(
                    signature = sig,
                    platformKey = platform.key,
                    platformName = shortFormMatch.platformName,
                    layer = ShieldLayers.APP_SEARCH_GUARD,
                    matchedRule = "Short-Form Feed Blocked: ${shortFormMatch.surfaceLabel}",
                    now = now
                )
                return
            } else {
                feedOverlayController.hideShortFormOverlayIfActive()
            }
        }

        // 8. Personal Device-Only Social Feed & Video Protection (strictly scoped to supported social/video platforms)
        if (ContentFilterEngine.isAiSocialShieldEnabled() && pkg in VIDEO_MONITOR_PACKAGES) {
            runAiRecommendationFeedProtection(
                pkg = pkg,
                platform = platform,
                root = root,
                now = now,
                isScrollTriggered = isScrollEvent
            )
            ensureBackgroundVideoMonitorRunning(pkg, platform)
        } else if (ContentFilterEngine.isAiSocialShieldEnabled() &&
            DeviceWideVideoProtector.isSupportedDeviceVideoPackage(pkg)
        ) {
            ensureDeviceWideVideoMonitorRunning(pkg)
        } else {
            stopBackgroundVideoMonitor()
        }
    }

    /**
     * Device-wide periodic visual monitor for System Gallery, Google Photos, Files & Downloads,
     * VLC, MX Player, OEM video players, and browser HTML5 video playback.
     * Reuses the EXACT SAME single [visionAnalyzer] & shared offline LiteRT NSFW model.
     */
    private fun ensureDeviceWideVideoMonitorRunning(pkg: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            !ContentFilterEngine.isOnDeviceVisualSamplingEnabled()
        ) {
            return
        }
        val existing = videoMonitorJob
        if (existing != null && existing.isActive && monitoredVideoPackage == pkg) {
            return
        }
        stopBackgroundVideoMonitor()
        monitoredVideoPackage = pkg
        videoMonitorJob = serviceScope.launch {
            while (isActive && _isConnected.value && currentActivePackage == pkg) {
                val intervalMs = computeAdaptiveVideoSampleIntervalMs()
                delay(intervalMs)

                if (currentActivePackage != pkg) break
                if (OnboardingSessionGuard.isInterventionsSuspended()) break
                if (!ContentFilterEngine.isAiSocialShieldEnabled() ||
                    !ContentFilterEngine.isOnDeviceVisualSamplingEnabled()
                ) {
                    break
                }
                if (powerManager?.isInteractive == false) continue
                if (feedOverlayController.isBlockingOverlayVisible()) continue

                val liveRoot = runCatching { rootInActiveWindow }.getOrNull() ?: continue
                if (isUserActivelyTyping(liveRoot)) continue

                val surfaceInfo = runCatching {
                    DeviceWideVideoProtector.inspectAccessibilityWindow(pkg, liveRoot)
                }.getOrNull() ?: continue
                if (!surfaceInfo.isActivePlaybackSurface) continue

                val nowMs = System.currentTimeMillis()
                if (nowMs - lastAiVisualScanTimestamp < intervalMs) continue
                if (!visualScanInFlight.compareAndSet(false, true)) continue

                try {
                    lastAiVisualScanTimestamp = nowMs
                    val blocked = sampleAndEvaluateDevicePlayback(pkg, surfaceInfo.appDisplayName, surfaceInfo.visibleTitleOrFilename)
                    if (!blocked && currentActivePackage == pkg && !feedOverlayController.isBlockingOverlayVisible()) {
                        // Already handled rapid follow-up inside sampleAndEvaluateDevicePlayback when needed
                    }
                } finally {
                    visualScanInFlight.set(false)
                }
            }
        }
    }

    private suspend fun sampleAndEvaluateDevicePlayback(
        pkg: String,
        appDisplayName: String,
        visibleTitle: String
    ): Boolean {
        val capture = visionAnalyzer.sampleAndAnalyzePlaybackViewport(
            service = this@AegisAccessibilityService,
            executor = visionExecutor
        )
        val signals = when (capture) {
            is OnDeviceVisionAnalyzer.PlaybackViewportCaptureResult.Analyzed -> capture.signals
            OnDeviceVisionAnalyzer.PlaybackViewportCaptureResult.SecureOrProtectedScreen -> {
                Log.d(TAG, "Secure/DRM window detected on $appDisplayName — frame honestly unscannable")
                return false
            }
            OnDeviceVisionAnalyzer.PlaybackViewportCaptureResult.RateLimited,
            OnDeviceVisionAnalyzer.PlaybackViewportCaptureResult.UnavailableOrFailed -> return false
        }

        if (currentActivePackage != pkg || feedOverlayController.isBlockingOverlayVisible()) return true

        val verdict = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = pkg,
            frameHash = signals.visualFeatures.frameHash,
            nsfwScores = signals.nsfwScores,
            visualFeatures = signals.visualFeatures,
            visibleTitleOrFilename = visibleTitle.ifBlank { signals.ocrText },
            flaggedSavedVideoNames = LocalVideoLibraryScanner.flaggedVideoDisplayNames.value,
            nowMs = System.currentTimeMillis()
        )

        when (verdict.action) {
            DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK -> {
                concealAndPauseDeviceVideoPlayback(
                    pkg = pkg,
                    appDisplayName = appDisplayName,
                    reason = verdict.reason,
                    signature = verdict.signature
                )
                return true
            }
            DeviceVideoAction.NEED_FOLLOWUP_CONFIRMATION -> {
                delay(RAPID_MULTIFRAME_FOLLOWUP_DELAY_MS)
                if (currentActivePackage != pkg || feedOverlayController.isBlockingOverlayVisible()) return true
                val secondCapture = visionAnalyzer.sampleAndAnalyzePlaybackViewport(
                    service = this@AegisAccessibilityService,
                    executor = visionExecutor
                )
                val secondSignals = (secondCapture as? OnDeviceVisionAnalyzer.PlaybackViewportCaptureResult.Analyzed)
                    ?.signals ?: return false
                val secondVerdict = DeviceWideVideoProtector.evaluatePlaybackFrame(
                    packageName = pkg,
                    frameHash = secondSignals.visualFeatures.frameHash,
                    nsfwScores = secondSignals.nsfwScores,
                    visualFeatures = secondSignals.visualFeatures,
                    visibleTitleOrFilename = visibleTitle.ifBlank { secondSignals.ocrText },
                    flaggedSavedVideoNames = LocalVideoLibraryScanner.flaggedVideoDisplayNames.value,
                    nowMs = System.currentTimeMillis()
                )
                if (secondVerdict.action == DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK) {
                    concealAndPauseDeviceVideoPlayback(
                        pkg = pkg,
                        appDisplayName = appDisplayName,
                        reason = secondVerdict.reason,
                        signature = secondVerdict.signature
                    )
                    return true
                }
                return false
            }
            DeviceVideoAction.ALLOW -> return false
        }
    }

    private fun concealAndPauseDeviceVideoPlayback(
        pkg: String,
        appDisplayName: String,
        reason: String,
        signature: String
    ) {
        val now = System.currentTimeMillis()
        if (OnboardingSessionGuard.isInterventionsSuspended(now)) return
        if (currentActivePackage != pkg) return

        DeviceWideVideoProtector.pauseActivePlaybackSafely(applicationContext)
        mainHandler.post {
            if (currentActivePackage != pkg) return@post
            feedOverlayController.showBlockedVideoConcealOverlay(
                platformName = appDisplayName,
                reason = reason,
                signature = signature,
                onExitVideo = {
                    DeviceWideVideoProtector.pauseActivePlaybackSafely(applicationContext)
                }
            )
        }
        recordDeduplicatedAiEvent(
            signature = signature,
            platformKey = "device_video",
            platformName = appDisplayName,
            layer = ShieldLayers.DEVICE_VIDEO_GUARD,
            matchedRule = reason,
            now = now
        )
    }

    /**
     * Maintains a single bounded, adaptive background visual sampling loop while the user is
     * actively viewing a supported social media video platform (Instagram Reels, YouTube Shorts/videos,
     * Facebook Reels/videos, TikTok, Snapchat Spotlight, Reddit/X feeds).
     *
     * Automatically pauses when the screen turns off, an overlay is active, or the user leaves the app.
     */
    private fun ensureBackgroundVideoMonitorRunning(pkg: String, platform: ProtectedPlatform) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            !ContentFilterEngine.isOnDeviceVisualSamplingEnabled()
        ) {
            return
        }
        val existing = videoMonitorJob
        if (existing != null && existing.isActive && monitoredVideoPackage == pkg) {
            return
        }
        stopBackgroundVideoMonitor()
        monitoredVideoPackage = pkg
        videoMonitorJob = serviceScope.launch {
            while (isActive && _isConnected.value && currentActivePackage == pkg) {
                val intervalMs = computeAdaptiveVideoSampleIntervalMs(platform.key)
                delay(intervalMs)

                if (currentActivePackage != pkg) break
                if (OnboardingSessionGuard.isInterventionsSuspended()) break
                if (!ContentFilterEngine.isAiSocialShieldEnabled() ||
                    !ContentFilterEngine.isOnDeviceVisualSamplingEnabled()
                ) {
                    break
                }
                if (powerManager?.isInteractive == false) continue
                if (feedOverlayController.isBlockingOverlayVisible()) continue

                val liveRoot = runCatching { rootInActiveWindow }.getOrNull() ?: continue
                if (isUserActivelyTyping(liveRoot)) continue

                val liveCards = runCatching {
                    RecommendationFeedProtector.extractFeedCardsFromTree(
                        packageName = pkg,
                        platformKey = platform.key,
                        root = liveRoot
                    )
                }.getOrNull().orEmpty()

                if (liveCards.none { it.isSupportedSocialFeedSurface() }) continue

                val nowMs = System.currentTimeMillis()
                if (nowMs - lastAiVisualScanTimestamp < intervalMs) continue
                if (!visualScanInFlight.compareAndSet(false, true)) continue

                try {
                    lastAiVisualScanTimestamp = nowMs
                    val scanOutcome = sampleAndEvaluateFeedCards(
                        pkg = pkg,
                        platform = platform,
                        cards = liveCards
                    )
                    // If Frame 1 showed borderline provocative visual scores on a moving video,
                    // take one rapid confirmation sample (~650ms later) so provocative Reels/Shorts
                    // confirm quickly without waiting for a full periodic tick.
                    if (!scanOutcome.acted && scanOutcome.needsRapidFollowUp) {
                        delay(RAPID_MULTIFRAME_FOLLOWUP_DELAY_MS)
                        if (currentActivePackage == pkg && !feedOverlayController.isBlockingOverlayVisible()) {
                            val refreshedCards = runCatching { rootInActiveWindow }.getOrNull()?.let { freshRoot ->
                                RecommendationFeedProtector.extractFeedCardsFromTree(
                                    packageName = pkg,
                                    platformKey = platform.key,
                                    root = freshRoot
                                )
                            } ?: liveCards
                            lastAiVisualScanTimestamp = System.currentTimeMillis()
                            sampleAndEvaluateFeedCards(
                                pkg = pkg,
                                platform = platform,
                                cards = refreshedCards
                            )
                        }
                    }
                } finally {
                    visualScanInFlight.set(false)
                }
            }
        }
    }

    private fun stopBackgroundVideoMonitor() {
        monitoredVideoPackage = ""
        videoMonitorJob?.cancel()
        videoMonitorJob = null
    }

    private fun computeAdaptiveVideoSampleIntervalMs(platformKey: String? = null): Long {
        val strictMode = ContentFilterEngine.isStrictSocialAiMode()
        val baseInterval = if (visionAnalyzer.isLowRamMode()) {
            if (strictMode) AI_VISUAL_SCAN_INTERVAL_LOW_RAM_STRICT_MS
            else AI_VISUAL_SCAN_INTERVAL_LOW_RAM_NORMAL_MS
        } else {
            if (strictMode) AI_VISUAL_SCAN_INTERVAL_STRICT_MS
            else AI_VISUAL_SCAN_INTERVAL_NORMAL_MS
        }
        // Adaptively tighten sampling cadence on fast-changing videos (non-low-RAM only)
        if (platformKey != null &&
            !visionAnalyzer.isLowRamMode() &&
            MultiFrameVisualAggregator.isFastChangingStream(platformKey)
        ) {
            return minOf(baseInterval, 1_100L)
        }
        return baseInterval
    }

    private fun isUserActivelyTyping(root: AccessibilityNodeInfo): Boolean {
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        return focused?.isEditable == true
    }

    /**
     * Personal device-only social feed protection sequence:
     * 1. Identify active supported social-media surface.
     * 2. Extract each individual visible feed item separately (never merging captions across posts).
     * 3. Check ONLY unmistakable explicit adult URLs / explicit pornography / cached blocks immediately.
     * 4. Run local on-device OCR + ML Kit Image Labeling + visual analysis per card region when available.
     * 5. Combine only signals belonging to each individual card and apply independent corroboration rules.
     * 6. Skip ONLY confirmed unsafe items (verified); allow all uncertain or safe items without overlays.
     */
    private data class VisualScanOutcome(
        val acted: Boolean,
        val needsRapidFollowUp: Boolean
    )

    private fun runAiRecommendationFeedProtection(
        pkg: String,
        platform: ProtectedPlatform,
        root: AccessibilityNodeInfo,
        now: Long,
        isScrollTriggered: Boolean = false
    ) {
        if (feedOverlayController.isBlockingOverlayVisible()) return
        if (isUserActivelyTyping(root)) return

        val strictMode = ContentFilterEngine.isStrictSocialAiMode()
        val feedCards = RecommendationFeedProtector.extractFeedCardsFromTree(
            packageName = pkg,
            platformKey = platform.key,
            root = root
        )
        if (feedCards.isEmpty()) return

        // Step 3: Immediate metadata-only block ONLY for unmistakable explicit adult URLs,
        // explicit pornography, explicit sexualized ad copy, or cached repeat exposures.
        // Weak/suggestive text-only items MUST proceed to visual analysis first.
        for (card in feedCards) {
            val immediateExplicit = RecommendationFeedProtector.evaluateImmediateExplicitMetadata(
                card = card,
                nowMs = now
            )
            if (immediateExplicit != null && immediateExplicit.action != FeedProtectionAction.ALLOW) {
                applyFeedProtectionDecision(
                    pkg = pkg,
                    platform = platform,
                    card = card,
                    decision = immediateExplicit,
                    frameHash = 0L,
                    now = now
                )
                return
            }
        }

        // Step 4: Run local on-device LiteRT NSFW CNN + ML Kit OCR + Image Labeling per card viewport (API 30+)
        val visualSamplingAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContentFilterEngine.isOnDeviceVisualSamplingEnabled()

        if (visualSamplingAvailable) {
            val baseIntervalMs = computeAdaptiveVideoSampleIntervalMs()
            val effectiveIntervalMs = if (isScrollTriggered) {
                minOf(baseIntervalMs, SCROLL_TRIGGERED_SCAN_MIN_INTERVAL_MS)
            } else {
                baseIntervalMs
            }
            if (now - lastAiVisualScanTimestamp >= effectiveIntervalMs &&
                visualScanInFlight.compareAndSet(false, true)
            ) {
                lastAiVisualScanTimestamp = now
                serviceScope.launch {
                    try {
                        val firstOutcome = sampleAndEvaluateFeedCards(
                            pkg = pkg,
                            platform = platform,
                            cards = feedCards
                        )
                        // Rapid follow-up sample when Frame 1 showed borderline provocative evidence
                        // OR normal buffering follow-up on video surfaces if first frame was neutral.
                        val hasVideoCard = feedCards.any { it.isVideoSurface() }
                        val shouldFollowUp = !firstOutcome.acted && (
                            firstOutcome.needsRapidFollowUp ||
                                (hasVideoCard && !visionAnalyzer.isLowRamMode())
                            )
                        if (shouldFollowUp) {
                            val followUpDelay = if (firstOutcome.needsRapidFollowUp) {
                                RAPID_MULTIFRAME_FOLLOWUP_DELAY_MS
                            } else {
                                VIDEO_BUFFER_FOLLOWUP_DELAY_MS
                            }
                            delay(followUpDelay)
                            if (currentActivePackage == pkg && !feedOverlayController.isBlockingOverlayVisible()) {
                                val refreshedCards = runCatching { rootInActiveWindow }.getOrNull()?.let { freshRoot ->
                                    RecommendationFeedProtector.extractFeedCardsFromTree(
                                        packageName = pkg,
                                        platformKey = platform.key,
                                        root = freshRoot
                                    )
                                } ?: feedCards
                                lastAiVisualScanTimestamp = System.currentTimeMillis()
                                sampleAndEvaluateFeedCards(
                                    pkg = pkg,
                                    platform = platform,
                                    cards = refreshedCards
                                )
                            }
                        }
                    } finally {
                        visualScanInFlight.set(false)
                    }
                }
            }
        } else {
            // Visual sampling unavailable on this OS/config: evaluate each card strictly on its own
            // reliable metadata; weak/suggestive text alone still resolves to ALLOW.
            val metadataEvaluations = RecommendationFeedProtector.evaluateFeedCardsOnScreen(
                cards = feedCards,
                visualSignalsByCardIndex = emptyMap(),
                strictMode = strictMode,
                nowMs = now
            )
            val firstUnsafe = metadataEvaluations.firstOrNull { (_, decision) ->
                decision.action != FeedProtectionAction.ALLOW
            }
            if (firstUnsafe != null) {
                applyFeedProtectionDecision(
                    pkg = pkg,
                    platform = platform,
                    card = firstUnsafe.first,
                    decision = firstUnsafe.second,
                    frameHash = 0L,
                    now = now
                )
            }
        }
    }

    private suspend fun sampleAndEvaluateFeedCards(
        pkg: String,
        platform: ProtectedPlatform,
        cards: List<ExtractedFeedCard>
    ): VisualScanOutcome {
        if (cards.isEmpty() || currentActivePackage != pkg || feedOverlayController.isBlockingOverlayVisible()) {
            return VisualScanOutcome(acted = true, needsRapidFollowUp = false)
        }
        val visualSignalsByCard = visionAnalyzer.sampleAndAnalyzeCardRegions(
            service = this@AegisAccessibilityService,
            executor = visionExecutor,
            cards = cards
        )
        if (visualSignalsByCard.isEmpty()) {
            return VisualScanOutcome(acted = false, needsRapidFollowUp = false)
        }

        if (currentActivePackage != pkg || feedOverlayController.isBlockingOverlayVisible()) {
            return VisualScanOutcome(acted = true, needsRapidFollowUp = false)
        }

        val evaluations = RecommendationFeedProtector.evaluateFeedCardsOnScreen(
            cards = cards,
            visualSignalsByCardIndex = visualSignalsByCard,
            strictMode = ContentFilterEngine.isStrictSocialAiMode(),
            nowMs = System.currentTimeMillis()
        )
        val actionable = evaluations.firstOrNull { (_, decision) ->
            decision.action != FeedProtectionAction.ALLOW
        }
        if (actionable == null) {
            val fastChanging = MultiFrameVisualAggregator.isFastChangingStream(platform.key)
            val needsRapid = evaluations.any { (_, decision) ->
                decision.classification.needsBorderlineReanalysis
            } || visualSignalsByCard.values.any { signals ->
                MultiFrameVisualAggregator.needsRapidFollowUpSample(
                    scores = signals.nsfwScores,
                    poseFraming = signals.poseFraming,
                    fastChangingScene = fastChanging
                )
            }
            return VisualScanOutcome(acted = false, needsRapidFollowUp = needsRapid)
        }

        val (targetCard, targetDecision) = actionable
        val frameHash = visualSignalsByCard[targetCard.cardIndex]?.visualFeatures?.frameHash ?: 0L
        applyFeedProtectionDecision(
            pkg = pkg,
            platform = platform,
            card = targetCard,
            decision = targetDecision,
            frameHash = frameHash,
            now = System.currentTimeMillis()
        )
        return VisualScanOutcome(acted = true, needsRapidFollowUp = false)
    }

    private fun applyFeedProtectionDecision(
        pkg: String,
        platform: ProtectedPlatform,
        card: ExtractedFeedCard,
        decision: FeedProtectionDecision,
        frameHash: Long,
        now: Long
    ) {
        if (OnboardingSessionGuard.isInterventionsSuspended(now)) return
        if (currentActivePackage != pkg) return

        val signature = decision.classification.contentSignature
        val reason = decision.classification.reason

        // Prevent scanning loops from double-skipping the exact same post while scrolling settles
        if (decision.action == FeedProtectionAction.BLOCK_AND_SKIP &&
            RecommendationFeedProtector.isRecentlySkipped(signature, frameHash, now)
        ) {
            return
        }

        if (now - lastAiActionTimestamp < AI_ACTION_COOLDOWN_MS) return
        lastAiActionTimestamp = now

        when (decision.action) {
            FeedProtectionAction.BLOCK_AND_SKIP -> {
                RecommendationFeedProtector.markCardRecentlySkipped(signature, frameHash, now)
                feedOverlayController.hideAll()
                executeVerifiedSkipOrConceal(
                    pkg = pkg,
                    platform = platform,
                    card = card,
                    reason = reason,
                    signature = signature,
                    preSkipFrameHash = frameHash,
                    now = now
                )
            }

            FeedProtectionAction.HIDE_OR_BLUR_OVERLAY -> {
                feedOverlayController.showSuspiciousOverlay(
                    platformName = platform.displayName,
                    categoryLabel = decision.classification.primaryCategory.displayName,
                    reason = reason,
                    signature = signature,
                    onSkipCard = {
                        RecommendationFeedProtector.rememberBlockedSignature(
                            signature = signature,
                            reasonLabel = decision.classification.primaryCategory.displayName,
                            frameHash = frameHash
                        )
                        RecommendationFeedProtector.markCardRecentlySkipped(signature, frameHash)
                        executeVerifiedSkipOrConceal(
                            pkg = pkg,
                            platform = platform,
                            card = card,
                            reason = "Skipped suggestive card: $reason",
                            signature = "skip_$signature",
                            preSkipFrameHash = frameHash,
                            now = System.currentTimeMillis()
                        )
                    },
                    onDismiss = {
                        RecommendationFeedProtector.markSuspiciousDismissed(signature)
                    }
                )
                recordDeduplicatedAiEvent(
                    signature = signature,
                    platformKey = platform.key,
                    platformName = platform.displayName,
                    layer = ShieldLayers.AI_FEED_SUSPICIOUS,
                    matchedRule = reason,
                    now = now
                )
            }

            FeedProtectionAction.ALLOW -> Unit
        }
    }

    /**
     * Executes the safest verified skip action via [VideoSkipCoordinator] ONLY when an
     * inappropriate post or video is positively detected and the current foreground screen is still
     * verified as the target social platform. Confirms post-skip movement via Accessibility card
     * change / perceptual viewport dHash delta before reporting success, and never executes
     * GLOBAL_ACTION_HOME or routine GLOBAL_ACTION_BACK.
     */
    private fun executeVerifiedSkipOrConceal(
        pkg: String,
        platform: ProtectedPlatform,
        card: ExtractedFeedCard,
        reason: String,
        signature: String,
        preSkipFrameHash: Long,
        now: Long
    ) {
        val preSkipCaptionSnapshot = card.captionText.trim()
        mainHandler.post {
            val isVerifiedFeedScreen = AccessibilityInterventionPolicy.canExecuteVideoSkipOrConceal(
                targetPackage = pkg,
                currentForegroundPackage = currentActivePackage,
                onboardingSuspended = OnboardingSessionGuard.isInterventionsSuspended(),
                isVideoSurfaceVerified = card.isSupportedSocialFeedSurface()
            )
            if (!isVerifiedFeedScreen) {
                Log.d(TAG, "Skipping feed intervention: screen no longer verified for $pkg")
                return@post
            }

            val skipHost = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer(): Boolean {
                    if (currentActivePackage != pkg) return false
                    val container = VideoSkipCoordinator.findScrollableVideoContainer(rootInActiveWindow)
                        ?: return false
                    return runCatching {
                        container.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }.getOrDefault(false)
                }

                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    if (currentActivePackage != pkg) return false
                    return performVerifiedSwipeUpGesture(onCompleted)
                }

                override fun tryNavigateBack(): Boolean {
                    // Never use GLOBAL_ACTION_BACK as a routine feed filtering action.
                    return false
                }

                override fun verifySkipMovedContentAway(onVerified: (Boolean) -> Unit) {
                    serviceScope.launch {
                        delay(POST_SKIP_VERIFY_DELAY_MS)
                        if (currentActivePackage != pkg) {
                            mainHandler.post { onVerified(true) }
                            return@launch
                        }

                        val postCaption = runCatching {
                            rootInActiveWindow?.let { freshRoot ->
                                RecommendationFeedProtector.extractFeedCardsFromTree(
                                    packageName = pkg,
                                    platformKey = platform.key,
                                    root = freshRoot
                                ).firstOrNull()?.captionText?.trim().orEmpty()
                            }.orEmpty()
                        }.getOrDefault("")

                        val captionChanged = preSkipCaptionSnapshot.length >= 6 &&
                            postCaption.isNotEmpty() &&
                            postCaption != preSkipCaptionSnapshot

                        val postHash = if (!captionChanged && preSkipFrameHash != 0L &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                        ) {
                            visionAnalyzer.captureCurrentMediaViewportHash(
                                service = this@AegisAccessibilityService,
                                executor = visionExecutor
                            )
                        } else {
                            0L
                        }

                        val movedAway = when {
                            captionChanged -> true
                            preSkipFrameHash != 0L && postHash != 0L ->
                                OnDeviceVisionAnalyzer.hammingDistance64(preSkipFrameHash, postHash) >
                                    POST_SKIP_MIN_HASH_DISTANCE
                            else -> true
                        }
                        mainHandler.post { onVerified(movedAway) }
                    }
                }

                override fun showConcealmentOverlayFallback(
                    platformName: String,
                    reason: String,
                    signature: String
                ): Boolean {
                    if (currentActivePackage != pkg) return false
                    return feedOverlayController.showBlockedVideoConcealOverlay(
                        platformName = platformName,
                        reason = reason,
                        signature = signature,
                        onExitVideo = {
                            // Safely scroll forward if scrollable; never force-close the app via BACK/HOME.
                            if (currentActivePackage == pkg) {
                                val container = VideoSkipCoordinator.findScrollableVideoContainer(rootInActiveWindow)
                                runCatching {
                                    container?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                                }
                            }
                        }
                    )
                }
            }

            VideoSkipCoordinator.executeSkipOrConceal(
                card = card,
                platformName = platform.displayName,
                reason = reason,
                signature = signature,
                host = skipHost
            ) { outcome ->
                when (outcome) {
                    VideoSkipOutcome.SKIPPED_VIA_NODE_SCROLL,
                    VideoSkipOutcome.SKIPPED_VIA_GESTURE,
                    VideoSkipOutcome.EXITED_VIA_BACK -> {
                        MultiFrameVisualAggregator.resetStream(platform.key)
                        Log.d(TAG, "Verified feed skip ($outcome) on ${platform.displayName}: $reason")
                        feedOverlayController.showBriefBlockedBanner(
                            platformName = platform.displayName,
                            reason = reason
                        )
                        recordDeduplicatedAiEvent(
                            signature = signature,
                            platformKey = platform.key,
                            platformName = platform.displayName,
                            layer = ShieldLayers.AI_FEED_BLOCKED,
                            matchedRule = "$reason ($outcome)",
                            now = now
                        )
                    }

                    VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK -> {
                        MultiFrameVisualAggregator.resetStream(platform.key)
                        Log.w(TAG, "Skip unavailable/cancelled or unconfirmed on ${platform.displayName}; concealed via fallback overlay")
                        recordDeduplicatedAiEvent(
                            signature = signature,
                            platformKey = platform.key,
                            platformName = platform.displayName,
                            layer = ShieldLayers.AI_FEED_BLOCKED,
                            matchedRule = "$reason (Concealed via fallback overlay)",
                            now = now
                        )
                    }

                    VideoSkipOutcome.FAILED -> {
                        Log.w(TAG, "Failed to skip or conceal detected content on ${platform.displayName}")
                    }
                }
            }
        }
    }

    private fun performVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
        return runCatching {
            val metrics = resources.displayMetrics
            val x = metrics.widthPixels * 0.5f
            val startY = metrics.heightPixels * 0.78f
            val endY = metrics.heightPixels * 0.18f
            if (x <= 0f || startY <= endY) return false
            val path = Path().apply {
                moveTo(x, startY)
                lineTo(x, endY)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 180L))
                .build()
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onCompleted(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCompleted(false)
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)
    }

    private fun recordDeduplicatedAiEvent(
        signature: String,
        platformKey: String,
        platformName: String,
        layer: String,
        matchedRule: String,
        now: Long
    ) {
        if (signature == lastLoggedAiSignature &&
            now - lastLoggedAiSignatureTimestamp < AI_LOG_DEDUPE_MS
        ) {
            return
        }
        lastLoggedAiSignature = signature
        lastLoggedAiSignatureTimestamp = now
        serviceScope.launch {
            repository.recordBlockedEvent(
                platformKey = platformKey,
                platformName = platformName,
                layer = layer,
                matchedRule = matchedRule
            )
        }
    }

    /**
     * Guards Reddit, X (Twitter), and Telegram from enabling NSFW / Sensitive Media settings
     * or passing 18+ adult confirmation gates.
     */
    private fun detectNsfwSettingsOrGate(
        pkg: String,
        root: AccessibilityNodeInfo
    ): String? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 55) {
            val (node, depth) = queue.removeFirst()
            visited++
            val combinedLower = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim().lowercase()
            val hit = ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(pkg, combinedLower)
            if (hit != null) return hit
            if (depth < 9) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }
        return null
    }

    private fun isBypassVpnOrTorPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (lower in KNOWN_BYPASS_VPN_PACKAGES) return true
        if (lower.startsWith("com.android.") || lower.startsWith("com.google.android.")) return false
        return lower.contains(".vpn") ||
            lower.contains("supervpn") ||
            lower.contains("turbovpn") ||
            lower.contains("thundervpn") ||
            lower.contains("torbrowser") ||
            lower.contains("psiphon") ||
            lower.contains("proxybrowser") ||
            lower.contains("unblock.proxy")
    }

    /**
     * Scans Play Store, OEM/third-party App Stores (both search queries AND app install listing pages),
     * Android Package Installer, File Managers (`.apk` / `.xapk` entries), and Browser APK download
     * prompts to block adult/XXX app installations from all sources while leaving legitimate apps untouched.
     */
    private fun detectBlockedAppInstallOrStoreListing(
        event: AccessibilityEvent,
        pkg: String
    ): Pair<AccessibilityNodeInfo?, FilterMatchResult>? {
        val includeVpnBypass = ContentFilterEngine.isStrictLockArmed()
        val isPackageInstaller = pkg in PACKAGE_INSTALLER_PACKAGES
        val isFileManager = pkg in AdultAppInstallGuard.FILE_MANAGER_PACKAGES
        val isBrowser = pkg in BROWSER_PACKAGES
        val isAppStore = pkg in APP_STORE_PACKAGES

        // 1) Actively typed search queries in App Stores / File Managers
        if ((isAppStore || isFileManager) &&
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED &&
            event.source?.isEditable == true
        ) {
            val eventText = event.text.joinToString(" ").trim()
            if (eventText.length >= 3 && !eventText.lowercase().contains("aegis shield")) {
                val directMatch = ContentFilterEngine.evaluateAppStoreOrApkInstall(
                    rawText = eventText,
                    includeVpnBypass = includeVpnBypass
                )
                if (directMatch.blocked) {
                    return event.source to directMatch
                }
            }
        }

        val root = rootInActiveWindow ?: return null
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        var hasInstallButtonVisible = false
        val storeListingCandidates = ArrayList<String>(12)

        while (queue.isNotEmpty() && visited < 75) {
            val (node, depth) = queue.removeFirst()
            visited++
            val isEditableSearch = node.isEditable
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val candidate = text.ifEmpty { desc }

            if (candidate.length >= 3 && !candidate.lowercase().contains("aegis shield")) {
                val lower = candidate.lowercase()
                if (isAppStore && (lower == "install" || lower == "get" || lower == "download apk" || lower == "install apk")) {
                    hasInstallButtonVisible = true
                }

                when {
                    isPackageInstaller -> {
                        val apkEval = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
                            rawText = candidate,
                            source = AppInstallSource.PACKAGE_INSTALLER,
                            includeVpnBypass = includeVpnBypass
                        )
                        if (apkEval.blocked) {
                            return null to FilterMatchResult(true, apkEval.matchedRule, apkEval.category)
                        }
                    }
                    isFileManager -> {
                        val apkEval = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
                            rawText = candidate,
                            source = AppInstallSource.FILE_MANAGER,
                            includeVpnBypass = includeVpnBypass
                        )
                        if (apkEval.blocked) {
                            return null to FilterMatchResult(true, apkEval.matchedRule, apkEval.category)
                        }
                    }
                    isBrowser -> {
                        if (lower.contains(".apk") || lower.contains(".xapk") ||
                            lower.contains("download file") || lower.contains("file might be harmful")
                        ) {
                            val apkEval = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
                                rawText = candidate,
                                source = AppInstallSource.BROWSER_APK_DOWNLOAD,
                                includeVpnBypass = includeVpnBypass
                            )
                            if (apkEval.blocked) {
                                return null to FilterMatchResult(true, apkEval.matchedRule, apkEval.category)
                            }
                        }
                    }
                    isAppStore && isEditableSearch -> {
                        val match = ContentFilterEngine.evaluateAppStoreOrApkInstall(
                            rawText = candidate,
                            includeVpnBypass = includeVpnBypass
                        )
                        if (match.blocked) {
                            return node to match
                        }
                    }
                    isAppStore -> {
                        if (candidate.length in 3..140) {
                            storeListingCandidates.add(candidate)
                        }
                    }
                }
            }
            if (depth < 10) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }

        // 2) For App Store detail pages (non-editable), ONLY evaluate listing titles when an Install button is visible
        if (isAppStore && hasInstallButtonVisible) {
            val source = if (pkg == PLAY_STORE_PACKAGE) {
                AppInstallSource.PLAY_STORE
            } else {
                AppInstallSource.THIRD_PARTY_STORE
            }
            for (titleText in storeListingCandidates) {
                val listingEval = AdultAppInstallGuard.evaluateStoreListingDetail(
                    visibleTitleOrSummary = titleText,
                    hasInstallActionVisible = true,
                    source = source,
                    includeVpnBypass = includeVpnBypass
                )
                if (listingEval.blocked) {
                    return null to FilterMatchResult(true, listingEval.matchedRule, listingEval.category)
                }
            }
        }

        return null
    }

    /**
     * Scans ONLY URLs / domains inside WhatsApp, Messenger, and Discord (including in-app WebViews)
     * so normal private chat messages are completely untouched while explicit porn/AI-porn/proxy links are blocked.
     */
    private fun detectExplicitChatLink(root: AccessibilityNodeInfo): FilterMatchResult? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 55) {
            val (node, depth) = queue.removeFirst()
            visited++
            val text = node.text?.toString()?.trim().orEmpty()
            if (text.length >= 5 && text.contains(".")) {
                val hit = ContentFilterEngine.evaluateChatLinkOnly(text)
                if (hit.blocked) return hit
            }
            if (depth < 9) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }
        return null
    }

    private fun detectIncognitoOrSecureDnsBypass(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 45) {
            val (node, depth) = queue.removeFirst()
            visited++
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()

            // Match ONLY genuine browser Incognito chrome UI elements, never arbitrary webpage text
            if (viewId.contains("incognito") ||
                combined.contains("you've gone incognito") ||
                combined.contains("you’ve gone incognito") ||
                combined.contains("close incognito")
            ) {
                return true
            }
            if (depth < 7) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }
        return false
    }

    private fun autoHealVpnIfNeeded() {
        if (!ContentFilterEngine.isTotalProtectionArmed() &&
            !ContentFilterEngine.isPermanentLockArmed()
        ) return
        val netState = NetworkBypassMonitor.refreshNow(applicationContext)
        if (AegisVpnService.isRunning.value) {
            vpnHealAttemptsInWindow = 0
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastVpnAutoHealTimestamp < VPN_AUTO_HEAL_COOLDOWN_MS) return
        lastVpnAutoHealTimestamp = now

        // Android permits only one active VpnService per user at a time: if an external VPN
        // is actively connected, do not spam restart loops — NetworkBypassMonitor already alerts
        // the user and will auto-restore Aegis VPN immediately when the external VPN disconnects.
        if (netState.externalVpnConflictActive) {
            return
        }

        if (VpnService.prepare(applicationContext) != null) {
            SystemGuardChecker.notifyProtectionNeedsAttention(
                applicationContext,
                "VPN permission was revoked. Open Aegis Shield to restore DNS Firewall."
            )
            return
        }

        if (now - vpnHealWindowStartMs > VPN_HEAL_WINDOW_MS) {
            vpnHealWindowStartMs = now
            vpnHealAttemptsInWindow = 0
        }
        if (vpnHealAttemptsInWindow >= MAX_VPN_HEAL_ATTEMPTS_PER_WINDOW) {
            SystemGuardChecker.notifyProtectionNeedsAttention(
                applicationContext,
                "DNS Firewall stopped repeatedly. Tap to inspect or disable battery restrictions."
            )
            return
        }
        vpnHealAttemptsInWindow++
        runCatching { AegisVpnService.start(applicationContext) }
    }

    /**
     * Scans ONLY editable search/URL inputs (and browser address bars) for explicit searches/URLs.
     * Normal visible feed captions, titles, and video surfaces are evaluated exclusively inside
     * [RecommendationFeedProtector] so ordinary browsing never triggers false-positive blocks.
     */
    private fun scanActivePlatformWindow(
        pkg: String,
        root: AccessibilityNodeInfo
    ): Pair<AccessibilityNodeInfo?, FilterMatchResult>? {
        val isBrowser = pkg in BROWSER_PACKAGES
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_NODES_PER_SCAN) {
            val (node, depth) = queue.removeFirst()
            visited++

            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val className = node.className?.toString()?.lowercase().orEmpty()
            val isEditableInput = node.isEditable || className.contains("edittext")
            val isBrowserUrlBar = isBrowser && (
                viewId.contains("url_bar") ||
                    viewId.contains("omnibox") ||
                    viewId.contains("location_bar")
                )

            if (isEditableInput || isBrowserUrlBar) {
                val nodeText = node.text?.toString()?.trim().orEmpty()
                if (nodeText.length >= 3) {
                    val result = ContentFilterEngine.evaluateSearchOrUrl(nodeText)
                    if (result.blocked) {
                        return (if (isEditableInput) node else null) to result
                    }
                }
            }

            if (depth < MAX_SCAN_DEPTH) {
                val childCount = node.childCount
                for (i in 0 until childCount) {
                    val child = node.getChild(i)
                    if (child != null) {
                        queue.add(child to (depth + 1))
                    }
                }
            }
        }
        return null
    }

    private fun isTamperingWithAegis(pkg: String, event: AccessibilityEvent): Boolean {
        val now = System.currentTimeMillis()
        val isAdminAlreadyActive = SystemGuardChecker.isDeviceAdminActive(applicationContext)

        val combinedBuilder = StringBuilder(256)
        event.text.forEach { cs ->
            if (!cs.isNullOrBlank()) combinedBuilder.append(cs).append(' ')
        }
        event.contentDescription?.let { cs ->
            if (cs.isNotBlank()) combinedBuilder.append(cs).append(' ')
        }

        val roots = LinkedHashSet<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots.add(it) }
        runCatching {
            windows?.forEach { win ->
                win?.root?.let { roots.add(it) }
            }
        }

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        roots.forEach { queue.add(it) }
        var visited = 0
        var seesPermanentOsBypass = false

        while (queue.isNotEmpty() && visited < MAX_TAMPER_NODES_PER_SCAN) {
            val node = queue.removeFirst()
            visited++
            val rawText = node.text?.toString().orEmpty()
            val rawDesc = node.contentDescription?.toString().orEmpty()
            if (rawText.isNotEmpty()) combinedBuilder.append(rawText).append(' ')
            if (rawDesc.isNotEmpty() && rawDesc != rawText) combinedBuilder.append(rawDesc).append(' ')

            if (!seesPermanentOsBypass &&
                ContentFilterEngine.isPermanentLockArmed() &&
                pkg == "com.android.settings"
            ) {
                val lower = "$rawText $rawDesc".lowercase()
                if (lower.contains("private dns provider hostname") ||
                    lower.contains("usb debugging") ||
                    lower.contains("wireless debugging") ||
                    lower.contains("oem unlocking") ||
                    lower.contains("switch to guest") ||
                    lower.contains("add guest") ||
                    lower.contains("add user") ||
                    lower.contains("multiple users") ||
                    lower.contains("dual apps") ||
                    lower.contains("app twin") ||
                    lower.contains("parallel apps") ||
                    lower.contains("set time automatically") ||
                    lower.contains("use network-provided time") ||
                    lower.contains("factory data reset") ||
                    lower.contains("erase all data")
                ) {
                    seesPermanentOsBypass = true
                }
            }

            val childCount = node.childCount.coerceAtMost(24)
            for (i in 0 until childCount) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }

        val combinedLower = combinedBuilder.toString().lowercase()
        val pkgLower = pkg.lowercase()

        // ALWAYS honor active onboarding, user-initiated settings grace, and post-connect settle window
        // across ALL settings/OEM security packages before evaluating tamper heuristics.
        if (OnboardingSessionGuard.isSettingsTamperGraceActive(now) ||
            now < settingsBoostGraceUntilMs ||
            now - connectedAtTimestamp < POST_CONNECT_SETTINGS_GRACE_MS
        ) {
            return false
        }

        if (!isAdminAlreadyActive && (
                combinedLower.contains("activate this device admin") ||
                    combinedLower.contains("activate device admin") ||
                    combinedLower.contains("activate this device administrator")
                )
        ) {
            return false
        }

        if (seesPermanentOsBypass) return true

        return ContentFilterEngine.isAegisUninstallOrTamperText(
            combinedTextLower = combinedLower,
            packageName = pkg,
            isDeviceAdminActive = isAdminAlreadyActive
        )
    }

    private fun triggerBlockIntervention(
        category: AccessibilityThreatCategory,
        foregroundPackage: String,
        platformKey: String,
        platformName: String,
        layer: String,
        matchedRule: String,
        sourceNode: AccessibilityNodeInfo?
    ) {
        val decision = AccessibilityInterventionPolicy.decide(
            category = category,
            foregroundPackage = foregroundPackage,
            onboardingSuspended = OnboardingSessionGuard.isInterventionsSuspended(),
            hasEditableSource = sourceNode?.isEditable == true
        )
        if (decision.action == InterventionAction.NO_ACTION) {
            return
        }

        if (decision.clearEditableSource && sourceNode != null && sourceNode.isEditable) {
            runCatching {
                val clearArgs = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        ""
                    )
                }
                sourceNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
            }
        }

        AegisLiveDiagnostics.log(
            "FILTER",
            "$platformName: $matchedRule (${decision.action.name})"
        )

        serviceScope.launch {
            repository.recordBlockedEvent(
                platformKey = platformKey,
                platformName = platformName,
                layer = layer,
                matchedRule = matchedRule
            )
        }

        when (decision.action) {
            InterventionAction.CLEAR_INPUT_AND_SHOW_OVERLAY,
            InterventionAction.SHOW_NON_CLOSING_OVERLAY -> {
                feedOverlayController.showBlockedContentOverlay(
                    platformName = platformName,
                    reason = matchedRule,
                    signature = "${platformKey}_${matchedRule.hashCode()}"
                )
            }

            InterventionAction.LAUNCH_INTERVENTION_ACTIVITY_ONLY -> {
                val intent = Intent(this, BlockedInterventionActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                    putExtra(BlockedInterventionActivity.EXTRA_PLATFORM_NAME, platformName)
                    putExtra(BlockedInterventionActivity.EXTRA_LAYER, layer)
                    putExtra(BlockedInterventionActivity.EXTRA_RULE, matchedRule)
                }
                runCatching { startActivity(intent) }
            }

            InterventionAction.VIDEO_SKIP_OR_CONCEAL,
            InterventionAction.NO_ACTION -> Unit
        }
    }

    override fun onInterrupt() {
        stopBackgroundVideoMonitor()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _isConnected.value = false
        stopBackgroundVideoMonitor()
        feedOverlayController.hideAll()
        AegisLiveDiagnostics.log("A11Y", "Accessibility Shield disconnected/killed by system", isWarning = true)
        if (ContentFilterEngine.isTotalProtectionArmed()) {
            SystemGuardChecker.notifyProtectionNeedsAttention(
                applicationContext,
                "Accessibility Protection disconnected. Open Aegis Shield to re-enable."
            )
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _isConnected.value = false
        stopBackgroundVideoMonitor()
        feedOverlayController.hideAll()
        visionAnalyzer.close()
        runCatching { visionExecutor.shutdownNow() }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AegisAccessibility"
        private const val INTERCEPT_COOLDOWN_MS = 1400L
        private const val NIGHT_INTERCEPT_COOLDOWN_MS = 900L
        private const val TAMPER_INTERCEPT_COOLDOWN_MS = 280L
        private const val POST_CONNECT_SETTINGS_GRACE_MS = 4000L
        private const val VPN_AUTO_HEAL_COOLDOWN_MS = 12_000L
        private const val VPN_HEAL_WINDOW_MS = 180_000L
        private const val MAX_VPN_HEAL_ATTEMPTS_PER_WINDOW = 3
        private const val AI_VISUAL_SCAN_INTERVAL_STRICT_MS = 1600L
        private const val AI_VISUAL_SCAN_INTERVAL_NORMAL_MS = 2200L
        private const val AI_VISUAL_SCAN_INTERVAL_LOW_RAM_STRICT_MS = 2200L
        private const val AI_VISUAL_SCAN_INTERVAL_LOW_RAM_NORMAL_MS = 3000L
        private const val SCROLL_TRIGGERED_SCAN_MIN_INTERVAL_MS = 950L
        private const val RAPID_MULTIFRAME_FOLLOWUP_DELAY_MS = 650L
        private const val VIDEO_BUFFER_FOLLOWUP_DELAY_MS = 1050L
        private const val POST_SKIP_VERIFY_DELAY_MS = 420L
        private const val POST_SKIP_MIN_HASH_DISTANCE = 5
        private const val AI_ACTION_COOLDOWN_MS = 950L
        private const val AI_LOG_DEDUPE_MS = 5000L

        internal fun isTransientSystemOrImePackage(pkg: String): Boolean {
            val lower = pkg.lowercase()
            return lower == "com.android.systemui" ||
                lower == "android" ||
                lower.contains("inputmethod") ||
                lower.contains("gboard") ||
                lower.contains("honeyboard") ||
                lower.contains("swiftkey") ||
                lower.contains("latinime") ||
                lower == "com.google.android.gms"
        }

        @Volatile
        private var settingsBoostGraceUntilMs: Long = 0L

        fun grantTemporarySettingsBoostGrace(durationMs: Long = 60_000L) {
            settingsBoostGraceUntilMs = System.currentTimeMillis() + durationMs
            OnboardingSessionGuard.markSettingsNavigationStarted(durationMs)
        }

        private const val MAX_NODES_PER_SCAN = 75
        private const val MAX_TAMPER_NODES_PER_SCAN = 140
        private const val MAX_SCAN_DEPTH = 11
        private const val PLAY_STORE_PACKAGE = "com.android.vending"

        private val VIDEO_MONITOR_PACKAGES = setOf(
            "com.instagram.android",
            "com.instagram.lite",
            "com.google.android.youtube",
            "com.facebook.katana",
            "com.facebook.lite",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.snapchat.android",
            "com.reddit.frontpage",
            "com.twitter.android"
        )

        private val NSFW_TOGGLE_GUARD_PACKAGES = setOf(
            "com.reddit.frontpage",
            "com.twitter.android",
            "org.telegram.messenger",
            "org.telegram.messenger.web"
        )

        private val CHAT_LINK_GUARD_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.facebook.orca",
            "com.facebook.mlite",
            "com.discord"
        )

        private val BROWSER_PACKAGES = setOf(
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
            "com.UCMobile.intl"
        )

        private val KNOWN_BYPASS_VPN_PACKAGES = setOf(
            "org.torproject.torbrowser",
            "org.torproject.android",
            "com.jrzheng.supervpnfree",
            "free.vpn.unblock.proxy.turbovpn",
            "free.vpn.unblock.proxy.turbovpn.lite",
            "com.fast.free.unblock.thunder.vpn",
            "com.fast.free.unblock.secure.vpn",
            "com.psiphon3",
            "com.psiphon3.subscription",
            "org.getlantern.lantern",
            "ch.protonvpn.android",
            "com.windscribe.vpn",
            "hotspotshield.android.vpn",
            "com.cloudflare.onedotonedotonedotone",
            "com.nordvpn.android",
            "com.expressvpn.vpn",
            "com.surfshark.vpnclient.android",
            "com.privateinternetaccess.android",
            "com.tunnelbear.android",
            "com.opera.mini.native",
            "com.opera.gx"
        )

        private val APP_STORE_PACKAGES = setOf(
            PLAY_STORE_PACKAGE,
            "com.sec.android.app.samsungapps",
            "com.xiaomi.mipicks",
            "com.heytap.market",
            "com.oppo.market",
            "com.vivo.appstore",
            "com.huawei.appmarket",
            "com.aptoide.partners",
            "cm.aptoide.pt",
            "com.apkpure.aegon",
            "com.uptodown",
            "org.fdroid.fdroid"
        )

        private val PACKAGE_INSTALLER_PACKAGES = setOf(
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.oplus.appdetail",
            "com.coloros.appdetail",
            "com.vivo.appfilter"
        )

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    }
}
