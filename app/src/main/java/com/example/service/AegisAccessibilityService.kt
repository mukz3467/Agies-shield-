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
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.FeedProtectionDecision
import com.example.engine.social.FeedShieldOverlayController
import com.example.engine.social.RecommendationFeedProtector
import com.example.engine.social.VideoSkipCoordinator
import com.example.engine.social.VideoSkipHost
import com.example.engine.social.VideoSkipOutcome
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
        OnDeviceVisionAnalyzer(lowRamMode = am?.isLowRamDevice == true)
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
        autoHealVpnIfNeeded()
        Log.d(TAG, "AegisAccessibilityService connected; on-device video monitoring armed")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        visionAnalyzer.onTrimMemory(level)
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
        if (pkg != currentActivePackage) {
            currentActivePackage = pkg
            if (ProtectedPlatform.fromPackageName(pkg) == null) {
                stopBackgroundVideoMonitor()
                feedOverlayController.hideAll()
            }
        }

        autoHealVpnIfNeeded()

        val now = System.currentTimeMillis()

        // HIGHEST PRIORITY (runs BEFORE general cooldown): Ironclad Anti-Uninstall & Tamper Guard
        // Guards Settings, Package Installers, Play Store, OEM Security Centers, AND Home Screen Launchers.
        val isAntiUninstallArmed = ContentFilterEngine.isStrictLockArmed() ||
            SystemGuardChecker.isDeviceAdminActive(applicationContext)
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
                    platformKey = "system_settings",
                    platformName = "Uninstall & Settings Guard",
                    layer = ShieldLayers.TAMPER_GUARD,
                    matchedRule = "Anti-Tamper Guard blocked uninstall, deactivation, or settings bypass",
                    sourceNode = null
                )
                return
            }
        }

        val cooldown = if (ContentFilterEngine.isNightStrictWindowNow()) {
            NIGHT_INTERCEPT_COOLDOWN_MS
        } else {
            INTERCEPT_COOLDOWN_MS
        }
        if (now - lastInterceptTimestamp < cooldown) return

        // 0. Installed Adult / Porn App Launch Blocker (always active)
        if (ContentFilterEngine.isAdultOrPornAppPackage(pkg)) {
            lastInterceptTimestamp = now
            stopBackgroundVideoMonitor()
            triggerBlockIntervention(
                platformKey = "adult_app",
                platformName = "Adult / Porn App Blocker",
                layer = ShieldLayers.APP_SEARCH_GUARD,
                matchedRule = "Adult / porn app blocked ($pkg)",
                sourceNode = null
            )
            return
        }

        // 1. Free VPN, Proxy & Tor Browser Bypass Blocker (blocks apps that override local DNS VPN)
        if (ContentFilterEngine.isStrictLockArmed() && isBypassVpnOrTorPackage(pkg)) {
            lastInterceptTimestamp = now
            stopBackgroundVideoMonitor()
            triggerBlockIntervention(
                platformKey = "vpn_bypass",
                platformName = "VPN / Proxy Bypass Blocker",
                layer = ShieldLayers.TAMPER_GUARD,
                matchedRule = "Bypass VPN / Tor app blocked ($pkg)",
                sourceNode = null
            )
            return
        }

        // 1b. App Cloner / Parallel Space / Dual Space Bypass Blocker
        if (ContentFilterEngine.isStrictLockArmed() && ContentFilterEngine.isClonerOrParallelSpacePackage(pkg)) {
            lastInterceptTimestamp = now
            stopBackgroundVideoMonitor()
            triggerBlockIntervention(
                platformKey = "cloner_bypass",
                platformName = "App Cloner / Parallel Space Blocker",
                layer = ShieldLayers.TAMPER_GUARD,
                matchedRule = "Parallel Space / App Cloner blocked ($pkg)",
                sourceNode = null
            )
            return
        }

        // 2b. App Store & APK Package Installer Porn / Adult / Bypass-App Install Blocker
        if (pkg in APP_STORE_PACKAGES || pkg in PACKAGE_INSTALLER_PACKAGES) {
            val installBlock = detectBlockedAppInstallOrStoreListing(event, pkg)
            if (installBlock != null) {
                lastInterceptTimestamp = now
                val (matchedNode, match) = installBlock
                val surface = if (pkg in PACKAGE_INSTALLER_PACKAGES) {
                    "APK Installer Guard"
                } else {
                    "App Store Install Guard"
                }
                triggerBlockIntervention(
                    platformKey = "app_install_guard",
                    platformName = surface,
                    layer = ShieldLayers.TAMPER_GUARD,
                    matchedRule = "${match.category}: ${match.matchedRule}",
                    sourceNode = matchedNode
                )
                return
            }
        }

        // 2c. WhatsApp / Messenger / Discord Explicit Link & In-App Browser Guard (normal chats untouched)
        if (pkg in CHAT_LINK_GUARD_PACKAGES) {
            val root = rootInActiveWindow
            if (root != null) {
                val linkMatch = detectExplicitChatLink(root)
                if (linkMatch != null) {
                    lastInterceptTimestamp = now
                    triggerBlockIntervention(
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

        // 4. Browser Incognito / Private Mode & Chrome Secure DNS Guard
        if (pkg in BROWSER_PACKAGES) {
            val root = rootInActiveWindow
            if (root != null && detectIncognitoOrSecureDnsBypass(root)) {
                lastInterceptTimestamp = now
                triggerBlockIntervention(
                    platformKey = platform.key,
                    platformName = "${platform.displayName} (Private Mode)",
                    layer = ShieldLayers.APP_SEARCH_GUARD,
                    matchedRule = "Incognito / Private Mode & Secure DNS bypass blocked",
                    sourceNode = null
                )
                return
            }
        }

        val root = rootInActiveWindow

        // 5. Reddit / X / Telegram NSFW & Sensitive Content Toggle Guard
        if (root != null && pkg in NSFW_TOGGLE_GUARD_PACKAGES) {
            val nsfwGuardHit = detectNsfwSettingsOrGate(pkg, root)
            if (nsfwGuardHit != null) {
                lastInterceptTimestamp = now
                triggerBlockIntervention(
                    platformKey = platform.key,
                    platformName = "${platform.displayName} (NSFW Guard)",
                    layer = ShieldLayers.APP_SEARCH_GUARD,
                    matchedRule = nsfwGuardHit,
                    sourceNode = null
                )
                return
            }
        }

        // 6. Fast check on event text (typed search query or URL bar text)
        val eventText = event.text.joinToString(" ").trim()
        if (eventText.length >= 3) {
            val match = ContentFilterEngine.evaluateSearchOrUrl(eventText)
            if (match.blocked) {
                lastInterceptTimestamp = now
                triggerBlockIntervention(
                    platformKey = platform.key,
                    platformName = platform.displayName,
                    layer = ShieldLayers.APP_SEARCH_GUARD,
                    matchedRule = "${match.category}: ${match.matchedRule}",
                    sourceNode = event.source
                )
                return
            }
        }

        // 7. Deep scan editable search/URL inputs & explicit pornographic result headers
        if (root == null) return
        val matchPair = scanActivePlatformWindow(root)
        if (matchPair != null) {
            lastInterceptTimestamp = now
            feedOverlayController.hideAll()
            val (matchedNode, match) = matchPair
            triggerBlockIntervention(
                platformKey = platform.key,
                platformName = platform.displayName,
                layer = ShieldLayers.APP_SEARCH_GUARD,
                matchedRule = "${match.category}: ${match.matchedRule}",
                sourceNode = matchedNode
            )
            return
        }

        // 8. Multi-Layer On-Device Sexual Video & Recommendation Feed Protection
        if (ContentFilterEngine.isAiSocialShieldEnabled()) {
            runAiRecommendationFeedProtection(
                pkg = pkg,
                platform = platform,
                root = root,
                now = now
            )
            if (pkg in VIDEO_MONITOR_PACKAGES) {
                ensureBackgroundVideoMonitorRunning(pkg, platform)
            } else {
                stopBackgroundVideoMonitor()
            }
        } else {
            stopBackgroundVideoMonitor()
        }
    }

    /**
     * Maintains a single bounded, adaptive background visual sampling loop while the user is
     * actively viewing a supported social media video platform (Instagram Reels, YouTube Shorts/videos,
     * Facebook Reels/videos, TikTok, Snapchat Spotlight, Reddit/X videos).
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
                val intervalMs = computeAdaptiveVideoSampleIntervalMs()
                delay(intervalMs)

                if (currentActivePackage != pkg) break
                if (!ContentFilterEngine.isAiSocialShieldEnabled() ||
                    !ContentFilterEngine.isOnDeviceVisualSamplingEnabled()
                ) {
                    break
                }
                if (powerManager?.isInteractive == false) continue
                if (feedOverlayController.isBlockingOverlayVisible()) continue

                val liveRoot = runCatching { rootInActiveWindow }.getOrNull() ?: continue
                if (isUserActivelyTyping(liveRoot)) continue

                val liveCard = runCatching {
                    RecommendationFeedProtector.extractFeedCardFromTree(
                        packageName = pkg,
                        platformKey = platform.key,
                        root = liveRoot
                    )
                }.getOrNull() ?: continue

                if (!liveCard.isVideoSurface()) continue

                val nowMs = System.currentTimeMillis()
                if (nowMs - lastAiVisualScanTimestamp < intervalMs) continue
                if (!visualScanInFlight.compareAndSet(false, true)) continue

                try {
                    lastAiVisualScanTimestamp = nowMs
                    sampleAndEvaluateVideoFrame(
                        pkg = pkg,
                        platform = platform,
                        card = liveCard
                    )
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

    private fun computeAdaptiveVideoSampleIntervalMs(): Long {
        val strictMode = ContentFilterEngine.isStrictSocialAiMode()
        return if (visionAnalyzer.isLowRamMode()) {
            if (strictMode) AI_VISUAL_SCAN_INTERVAL_LOW_RAM_STRICT_MS
            else AI_VISUAL_SCAN_INTERVAL_LOW_RAM_NORMAL_MS
        } else {
            if (strictMode) AI_VISUAL_SCAN_INTERVAL_STRICT_MS
            else AI_VISUAL_SCAN_INTERVAL_NORMAL_MS
        }
    }

    private fun isUserActivelyTyping(root: AccessibilityNodeInfo): Boolean {
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        return focused?.isEditable == true
    }

    /**
     * Runs the separate [RecommendationFeedProtector] module on visible social media feeds,
     * video players, thumbnails, captions, hashtags, and (throttled on API 30+) on-device
     * ML Kit OCR + Image Labeling + skin-cluster frame samples.
     */
    private fun runAiRecommendationFeedProtection(
        pkg: String,
        platform: ProtectedPlatform,
        root: AccessibilityNodeInfo,
        now: Long
    ) {
        // Skip redundant feed evaluation/screenshotting while a privacy/concealment veil is up
        if (feedOverlayController.isBlockingOverlayVisible()) return
        if (isUserActivelyTyping(root)) return

        val strictMode = ContentFilterEngine.isStrictSocialAiMode()
        val feedCard = RecommendationFeedProtector.extractFeedCardFromTree(
            packageName = pkg,
            platformKey = platform.key,
            root = root
        )

        // Instant Layer A: Explicit domains, adult funnels, repeat-exposure memory & static cards
        val instantDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = feedCard,
            visualSignals = null,
            strictMode = strictMode,
            nowMs = now
        )
        if (instantDecision.action != FeedProtectionAction.ALLOW) {
            applyFeedProtectionDecision(platform, feedCard, instantDecision, frameHash = 0L, now = now)
            return
        }

        // Throttled Layer B: On-Device ML Kit OCR + Image Labeling + visual frame sampling (API 30+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContentFilterEngine.isOnDeviceVisualSamplingEnabled()
        ) {
            val scanIntervalMs = computeAdaptiveVideoSampleIntervalMs()
            if (now - lastAiVisualScanTimestamp >= scanIntervalMs &&
                visualScanInFlight.compareAndSet(false, true)
            ) {
                lastAiVisualScanTimestamp = now
                serviceScope.launch {
                    try {
                        val actedOnFirstFrame = sampleAndEvaluateVideoFrame(
                            pkg = pkg,
                            platform = platform,
                            card = feedCard
                        )
                        // Follow-up sample after buffering window on video surfaces if first frame was neutral
                        if (!actedOnFirstFrame &&
                            feedCard.isVideoSurface() &&
                            !visionAnalyzer.isLowRamMode()
                        ) {
                            delay(VIDEO_BUFFER_FOLLOWUP_DELAY_MS)
                            if (currentActivePackage == pkg && !feedOverlayController.isBlockingOverlayVisible()) {
                                val refreshedCard = runCatching { rootInActiveWindow }.getOrNull()?.let { freshRoot ->
                                    RecommendationFeedProtector.extractFeedCardFromTree(
                                        packageName = pkg,
                                        platformKey = platform.key,
                                        root = freshRoot
                                    )
                                } ?: feedCard
                                sampleAndEvaluateVideoFrame(
                                    pkg = pkg,
                                    platform = platform,
                                    card = refreshedCard
                                )
                            }
                        }
                    } finally {
                        visualScanInFlight.set(false)
                    }
                }
            }
        }
    }

    private suspend fun sampleAndEvaluateVideoFrame(
        pkg: String,
        platform: ProtectedPlatform,
        card: ExtractedFeedCard
    ): Boolean {
        if (currentActivePackage != pkg || feedOverlayController.isBlockingOverlayVisible()) {
            return true
        }
        val visualSignals = visionAnalyzer.sampleAndAnalyzeScreen(
            service = this@AegisAccessibilityService,
            executor = visionExecutor
        ) ?: return false

        if (currentActivePackage != pkg || feedOverlayController.isBlockingOverlayVisible()) {
            return true
        }

        val visualDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = card,
            visualSignals = visualSignals,
            strictMode = ContentFilterEngine.isStrictSocialAiMode()
        )
        if (visualDecision.action != FeedProtectionAction.ALLOW) {
            applyFeedProtectionDecision(
                platform = platform,
                card = card,
                decision = visualDecision,
                frameHash = visualSignals.visualFeatures.frameHash,
                now = System.currentTimeMillis()
            )
            return true
        }
        return false
    }

    private fun applyFeedProtectionDecision(
        platform: ProtectedPlatform,
        card: ExtractedFeedCard,
        decision: FeedProtectionDecision,
        frameHash: Long,
        now: Long
    ) {
        if (now - lastAiActionTimestamp < AI_ACTION_COOLDOWN_MS) return
        lastAiActionTimestamp = now

        val signature = decision.classification.contentSignature
        val reason = decision.classification.reason

        when (decision.action) {
            FeedProtectionAction.BLOCK_AND_SKIP -> {
                feedOverlayController.hideAll()
                executeVerifiedSkipOrConceal(
                    platform = platform,
                    card = card,
                    reason = reason,
                    signature = signature,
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
                        executeVerifiedSkipOrConceal(
                            platform = platform,
                            card = card,
                            reason = "Skipped suspicious card: $reason",
                            signature = "skip_$signature",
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
     * Executes the safest verified skip action via [VideoSkipCoordinator] and ONLY reports a
     * skip/block after Accessibility confirms completion (or after fallback concealment attaches).
     */
    private fun executeVerifiedSkipOrConceal(
        platform: ProtectedPlatform,
        card: ExtractedFeedCard,
        reason: String,
        signature: String,
        now: Long
    ) {
        mainHandler.post {
            val skipHost = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer(): Boolean {
                    val container = VideoSkipCoordinator.findScrollableVideoContainer(rootInActiveWindow)
                        ?: return false
                    return runCatching {
                        container.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }.getOrDefault(false)
                }

                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    return performVerifiedSwipeUpGesture(onCompleted)
                }

                override fun tryNavigateBack(): Boolean {
                    return runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)
                }

                override fun showConcealmentOverlayFallback(
                    platformName: String,
                    reason: String,
                    signature: String
                ): Boolean {
                    return feedOverlayController.showBlockedVideoConcealOverlay(
                        platformName = platformName,
                        reason = reason,
                        signature = signature,
                        onExitVideo = {
                            if (!runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)) {
                                runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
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
                        Log.d(TAG, "Verified video skip ($outcome) on ${platform.displayName}: $reason")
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
                        Log.w(TAG, "Skip unavailable/cancelled on ${platform.displayName}; concealed via fallback overlay")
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
                        Log.w(TAG, "Failed to skip or conceal detected video on ${platform.displayName}")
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
     * Scans Play Store, OEM/third-party App Stores, and Android Package Installer
     * to block searching for or installing ANY porn/adult/18+ app or bypass VPN/Tor APK,
     * while leaving all normal app installations completely untouched.
     */
    private fun detectBlockedAppInstallOrStoreListing(
        event: AccessibilityEvent,
        pkg: String
    ): Pair<AccessibilityNodeInfo?, FilterMatchResult>? {
        val includeVpnBypass = ContentFilterEngine.isStrictLockArmed()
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

        val root = rootInActiveWindow ?: return null
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        val isPackageInstaller = pkg in PACKAGE_INSTALLER_PACKAGES

        while (queue.isNotEmpty() && visited < 65) {
            val (node, depth) = queue.removeFirst()
            visited++
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val isSearchField = node.isEditable || viewId.contains("search")
            val text = node.text?.toString()?.trim().orEmpty()

            if (text.length >= 3 && !text.lowercase().contains("aegis shield")) {
                if (isPackageInstaller || isSearchField || text.length <= 120) {
                    val match = ContentFilterEngine.evaluateAppStoreOrApkInstall(
                        rawText = text,
                        includeVpnBypass = includeVpnBypass
                    )
                    if (match.blocked) {
                        return (if (isSearchField) node else null) to match
                    }
                }
            }
            if (depth < 10) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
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

            if (viewId.contains("incognito") ||
                combined.contains("you've gone incognito") ||
                combined.contains("you’ve gone incognito") ||
                combined.contains("close incognito") ||
                combined.contains("incognito tab") ||
                combined.contains("inprivate browsing") ||
                combined.contains("private browsing") ||
                combined.contains("secret mode") ||
                (ContentFilterEngine.isStrictLockArmed() && combined.contains("use secure dns"))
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
        if (AegisVpnService.isRunning.value) {
            vpnHealAttemptsInWindow = 0
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastVpnAutoHealTimestamp < VPN_AUTO_HEAL_COOLDOWN_MS) return
        lastVpnAutoHealTimestamp = now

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
     * Scans editable search/URL inputs and unmistakable explicit pornographic headers.
     * Suggestive video captions/hashtags are NOT blocked here — they are evaluated with visual
     * corroboration inside [RecommendationFeedProtector] + [OnDeviceContentClassifier].
     */
    private fun scanActivePlatformWindow(
        root: AccessibilityNodeInfo
    ): Pair<AccessibilityNodeInfo?, FilterMatchResult>? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_NODES_PER_SCAN) {
            val (node, depth) = queue.removeFirst()
            visited++

            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val className = node.className?.toString()?.lowercase().orEmpty()
            val isInputOrUrl = node.isEditable ||
                className.contains("edittext") ||
                viewId.contains("url_bar") ||
                viewId.contains("search") ||
                viewId.contains("query") ||
                viewId.contains("omnibox") ||
                viewId.contains("address")

            val nodeText = node.text?.toString()?.trim().orEmpty()
            if (nodeText.length >= 3) {
                val result = if (isInputOrUrl) {
                    ContentFilterEngine.evaluateSearchOrUrl(nodeText)
                } else {
                    ContentFilterEngine.evaluateVisibleContentHeader(nodeText)
                }
                if (result.blocked) {
                    return (if (isInputOrUrl) node else null) to result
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

        if (!isAdminAlreadyActive && (
                combinedLower.contains("activate this device admin") ||
                    combinedLower.contains("activate device admin") ||
                    combinedLower.contains("activate this device administrator")
                )
        ) {
            return false
        }

        val mentionsAegis = combinedLower.contains("aegis shield") ||
            combinedLower.contains("aegisshield") ||
            combinedLower.contains("aegis")
        val hardUninstallAttempt = mentionsAegis && (
            pkgLower.contains("packageinstaller") ||
                combinedLower.contains("uninstall") ||
                combinedLower.contains("do you want to uninstall") ||
                combinedLower.contains("remove app") ||
                combinedLower.contains("delete app") ||
                combinedLower.contains("force stop") ||
                combinedLower.contains("deactivate") ||
                combinedLower.contains("clear data") ||
                combinedLower.contains("clear storage")
            )
        if (hardUninstallAttempt) {
            return true
        }

        if (pkg == "com.android.settings") {
            if (now < settingsBoostGraceUntilMs) return false
            if (now - connectedAtTimestamp < POST_CONNECT_SETTINGS_GRACE_MS) {
                return false
            }
        }

        if (seesPermanentOsBypass) return true

        return ContentFilterEngine.isAegisUninstallOrTamperText(
            combinedTextLower = combinedLower,
            packageName = pkg,
            isDeviceAdminActive = isAdminAlreadyActive
        )
    }

    private fun triggerBlockIntervention(
        platformKey: String,
        platformName: String,
        layer: String,
        matchedRule: String,
        sourceNode: AccessibilityNodeInfo?
    ) {
        if (sourceNode != null && sourceNode.isEditable) {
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

        performGlobalAction(GLOBAL_ACTION_BACK)
        performGlobalAction(GLOBAL_ACTION_HOME)

        serviceScope.launch {
            repository.recordBlockedEvent(
                platformKey = platformKey,
                platformName = platformName,
                layer = layer,
                matchedRule = matchedRule
            )
        }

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

    override fun onInterrupt() {
        stopBackgroundVideoMonitor()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _isConnected.value = false
        stopBackgroundVideoMonitor()
        feedOverlayController.hideAll()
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
        private const val AI_VISUAL_SCAN_INTERVAL_STRICT_MS = 1500L
        private const val AI_VISUAL_SCAN_INTERVAL_NORMAL_MS = 2400L
        private const val AI_VISUAL_SCAN_INTERVAL_LOW_RAM_STRICT_MS = 2600L
        private const val AI_VISUAL_SCAN_INTERVAL_LOW_RAM_NORMAL_MS = 3600L
        private const val VIDEO_BUFFER_FOLLOWUP_DELAY_MS = 1100L
        private const val AI_ACTION_COOLDOWN_MS = 950L
        private const val AI_LOG_DEDUPE_MS = 5000L

        @Volatile
        private var settingsBoostGraceUntilMs: Long = 0L

        fun grantTemporarySettingsBoostGrace(durationMs: Long = 60_000L) {
            settingsBoostGraceUntilMs = System.currentTimeMillis() + durationMs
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
