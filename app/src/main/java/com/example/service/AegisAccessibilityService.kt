package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.local.ShieldLayers
import com.example.data.model.ProtectedPlatform
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.engine.FilterMatchResult
import com.example.ui.BlockedInterventionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Layer 2 + Anti-Tamper + Anti-Bypass Fortress:
 * 1) Automatically intercepts pornography searches, URLs, and explicit results across
 *    Facebook, Instagram, TikTok, YouTube, Snapchat, Chrome, Google, browsers, Reddit, X, Telegram.
 * 2) Blocks Free VPN / Proxy / Tor Browser bypass apps AND Play Store searches for bypass VPNs.
 * 3) Blocks Browser Incognito / Private / Secret tabs and Chrome "Use secure DNS" DoH settings.
 * 4) Blocks Uninstall, Force Stop, Clear Data, Accessibility disable, and Device Admin removal.
 * 5) Permanent 24/7 Reels / Explore / Shorts / Spotlight Guard (Instagram, Facebook, YouTube, Snapchat)
 *    + TikTok suggestive algorithm caption filter, leaving DMs, Chats, Stories & normal videos intact.
 * 6) Auto-heals the Local DNS VPN Firewall and tightens response during Night Guard (7 PM - 6 AM).
 */
class AegisAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository: AegisRepository by lazy {
        AegisRepository.getInstance(applicationContext)
    }

    @Volatile
    private var connectedAtTimestamp = 0L

    @Volatile
    private var lastInterceptTimestamp = 0L

    @Volatile
    private var lastShortVideoBackTimestamp = 0L

    @Volatile
    private var lastShortVideoLogTimestamp = 0L

    @Volatile
    private var lastVpnAutoHealTimestamp = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectedAtTimestamp = System.currentTimeMillis()
        _isConnected.value = true
        autoHealVpnIfNeeded()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return

        autoHealVpnIfNeeded()

        val now = System.currentTimeMillis()
        val cooldown = if (ContentFilterEngine.isNightStrictWindowNow()) {
            NIGHT_INTERCEPT_COOLDOWN_MS
        } else {
            INTERCEPT_COOLDOWN_MS
        }
        if (now - lastInterceptTimestamp < cooldown) return

        // 0. Installed Adult / Porn App Launch Blocker (always active)
        if (ContentFilterEngine.isAdultOrPornAppPackage(pkg)) {
            lastInterceptTimestamp = now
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
            triggerBlockIntervention(
                platformKey = "cloner_bypass",
                platformName = "App Cloner / Parallel Space Blocker",
                layer = ShieldLayers.TAMPER_GUARD,
                matchedRule = "Parallel Space / App Cloner blocked ($pkg)",
                sourceNode = null
            )
            return
        }

        // 2. Ironclad Anti-Uninstall & Settings Tamper Guard
        if (ContentFilterEngine.isStrictLockArmed() && pkg in TAMPER_WATCH_PACKAGES) {
            if (isTamperingWithAegis(pkg)) {
                lastInterceptTimestamp = now
                triggerBlockIntervention(
                    platformKey = "system_settings",
                    platformName = "Uninstall & Settings Guard",
                    layer = ShieldLayers.TAMPER_GUARD,
                    matchedRule = "Permanent Lock blocks uninstall, USB debug, guest mode or clock cheat",
                    sourceNode = null
                )
                return
            }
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
        if (!ContentFilterEngine.isPlatformProtected(platform.key)) return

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

        // 5. Permanent 24/7 Reels / Explore / Shorts / Spotlight Guard (silent Back, keeps app & chats working)
        val root = rootInActiveWindow
        if (root != null && pkg in SHORT_VIDEO_GUARD_PACKAGES) {
            val shortVideoCooldown = if (ContentFilterEngine.isNightStrictWindowNow()) {
                NIGHT_SHORT_VIDEO_BACK_COOLDOWN_MS
            } else {
                SHORT_VIDEO_BACK_COOLDOWN_MS
            }
            if (now - lastShortVideoBackTimestamp >= shortVideoCooldown) {
                val blockedSurface = detectBlockedShortVideoSurface(pkg, root)
                if (blockedSurface != null) {
                    lastShortVideoBackTimestamp = now
                    triggerShortVideoBackGuard(
                        platformKey = platform.key,
                        surfaceName = blockedSurface,
                        now = now
                    )
                    return
                }
            }
        }

        // 5b. Reddit / X / Telegram NSFW & Sensitive Content Toggle Guard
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

        // 7. Deep scan editable search/URL inputs, explicit result headers & TikTok suggestive feed captions
        if (root == null) return
        val matchPair = scanActivePlatformWindow(root, pkg)
        if (matchPair != null) {
            lastInterceptTimestamp = now
            val (matchedNode, match) = matchPair
            triggerBlockIntervention(
                platformKey = platform.key,
                platformName = platform.displayName,
                layer = ShieldLayers.APP_SEARCH_GUARD,
                matchedRule = "${match.category}: ${match.matchedRule}",
                sourceNode = matchedNode
            )
        }
    }

    /**
     * Detects Instagram Reels/Explore, Facebook Reels, YouTube Shorts, and Snapchat Spotlight
     * without disturbing DMs, Chats, Stories, or normal horizontal videos.
     */
    private fun detectBlockedShortVideoSurface(
        pkg: String,
        root: AccessibilityNodeInfo
    ): String? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        var matchedSurface: String? = null

        while (queue.isNotEmpty() && visited < MAX_SHORT_VIDEO_NODES_PER_SCAN) {
            val (node, depth) = queue.removeFirst()
            visited++

            // If user is actively typing in a search box, let Search Guard handle explicit queries
            if (node.isEditable && node.isFocused) {
                return null
            }

            if (matchedSurface == null) {
                val viewIdLower = node.viewIdResourceName?.lowercase().orEmpty()
                val descLower = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val textLower = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val surface = ContentFilterEngine.matchBlockedShortVideoSurface(
                    packageName = pkg,
                    viewIdLower = viewIdLower,
                    contentDescLower = descLower,
                    textLower = textLower,
                    isSelected = node.isSelected
                )
                if (surface != null) {
                    matchedSurface = surface
                }
            }

            if (depth < MAX_SHORT_VIDEO_SCAN_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }
        return matchedSurface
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

    /**
     * Immediately exits Reels / Explore / Shorts / Spotlight via Back so the user returns
     * cleanly to the app's Home feed or Chats without closing the whole app.
     */
    private fun triggerShortVideoBackGuard(
        platformKey: String,
        surfaceName: String,
        now: Long
    ) {
        performGlobalAction(GLOBAL_ACTION_BACK)

        if (now - lastShortVideoLogTimestamp >= SHORT_VIDEO_LOG_DEDUPE_MS) {
            lastShortVideoLogTimestamp = now
            serviceScope.launch {
                repository.recordBlockedEvent(
                    platformKey = platformKey,
                    platformName = surfaceName,
                    layer = ShieldLayers.SHORT_VIDEO_GUARD,
                    matchedRule = "Permanent 24/7 $surfaceName Blocked"
                )
            }
        }
    }

    private fun isBypassVpnOrTorPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (lower in KNOWN_BYPASS_VPN_PACKAGES) return true
        // Heuristic for unknown free VPN / proxy / Tor apps (excluding Android system & our app)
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
                // Inside Package Installer, scan every visible label (APK title / prompt);
                // inside App Stores, scan search boxes & concise app titles/cards.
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
        if (!ContentFilterEngine.isPermanentLockArmed()) return
        if (AegisVpnService.isRunning.value) return
        val now = System.currentTimeMillis()
        if (now - lastVpnAutoHealTimestamp < VPN_AUTO_HEAL_COOLDOWN_MS) return
        lastVpnAutoHealTimestamp = now
        if (VpnService.prepare(applicationContext) == null) {
            runCatching { AegisVpnService.start(applicationContext) }
        }
    }

    private fun scanActivePlatformWindow(
        root: AccessibilityNodeInfo,
        pkg: String
    ): Pair<AccessibilityNodeInfo?, FilterMatchResult>? {
        val isTikTokFeed = pkg in TIKTOK_PACKAGES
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
                val result = when {
                    isInputOrUrl -> ContentFilterEngine.evaluateSearchOrUrl(nodeText)
                    isTikTokFeed -> ContentFilterEngine.evaluateSuggestiveFeedCaption(nodeText)
                    else -> ContentFilterEngine.evaluateVisibleContentHeader(nodeText)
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

    private fun isTamperingWithAegis(pkg: String): Boolean {
        val now = System.currentTimeMillis()
        val isAdminAlreadyActive = SystemGuardChecker.isDeviceAdminActive(applicationContext)

        // Allow Settings briefly during initial 3-layer arming (Step 2 -> Step 3) and when user
        // opens Battery Optimization or Always-On VPN settings from the in-app Boost dialog.
        if (pkg == "com.android.settings") {
            if (now < settingsBoostGraceUntilMs) return false
            val graceWindowMs = if (isAdminAlreadyActive) {
                POST_CONNECT_SETTINGS_GRACE_MS
            } else {
                INITIAL_SETUP_SETTINGS_GRACE_MS
            }
            if (now - connectedAtTimestamp < graceWindowMs) {
                return false
            }
        }

        val root = rootInActiveWindow ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var seesAegis = false
        var seesDangerAction = false
        var seesDeviceAdminActivationPrompt = false

        while (queue.isNotEmpty() && visited < 75) {
            val node = queue.removeFirst()
            visited++
            val text = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()
            if (text.contains("aegis shield") ||
                text.contains("aegis") ||
                text.contains("aegisshield")
            ) {
                seesAegis = true
            }
            if (text.contains("activate this device admin") ||
                text.contains("activate device admin")
            ) {
                seesDeviceAdminActivationPrompt = true
            }
            if (text.contains("uninstall") ||
                text.contains("delete") ||
                text.contains("remove") ||
                text.contains("force stop") ||
                text.contains("deactivate") ||
                text.contains("disable") ||
                text.contains("disconnect") ||
                text.contains("forget vpn") ||
                text.contains("clear data") ||
                text.contains("clear storage") ||
                text.contains("turn off") ||
                text.contains("stop service") ||
                text.contains("use aegis shield") ||
                (isAdminAlreadyActive && text.contains("device admin")) ||
                text.contains("private dns")
            ) {
                seesDangerAction = true
            }
            // Guard high-risk Android OS bypass screens when Permanent Lock is armed:
            // Private DNS, USB Debugging / Developer Options (PC ADB uninstall), Guest/Multiple Users,
            // Dual Apps / App Cloner, Manual Date & Time (Night Guard cheat), and Factory Reset.
            if (ContentFilterEngine.isPermanentLockArmed() && pkg == "com.android.settings") {
                if (text.contains("private dns provider hostname") ||
                    text.contains("usb debugging") ||
                    text.contains("wireless debugging") ||
                    text.contains("oem unlocking") ||
                    text.contains("switch to guest") ||
                    text.contains("add guest") ||
                    text.contains("add user") ||
                    text.contains("multiple users") ||
                    text.contains("dual apps") ||
                    text.contains("app twin") ||
                    text.contains("parallel apps") ||
                    text.contains("set time automatically") ||
                    text.contains("use network-provided time") ||
                    text.contains("factory data reset") ||
                    text.contains("erase all data")
                ) {
                    return true
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        // Never block the user while they are activating Device Admin for the first time
        if (!isAdminAlreadyActive && seesDeviceAdminActivationPrompt) {
            return false
        }
        return seesAegis && (seesDangerAction || pkg.contains("packageinstaller"))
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

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        _isConnected.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val INTERCEPT_COOLDOWN_MS = 1400L
        private const val NIGHT_INTERCEPT_COOLDOWN_MS = 900L
        private const val POST_CONNECT_SETTINGS_GRACE_MS = 4000L
        private const val INITIAL_SETUP_SETTINGS_GRACE_MS = 30_000L
        private const val SHORT_VIDEO_BACK_COOLDOWN_MS = 650L
        private const val NIGHT_SHORT_VIDEO_BACK_COOLDOWN_MS = 500L
        private const val SHORT_VIDEO_LOG_DEDUPE_MS = 4000L
        private const val VPN_AUTO_HEAL_COOLDOWN_MS = 6000L

        @Volatile
        private var settingsBoostGraceUntilMs: Long = 0L

        fun grantTemporarySettingsBoostGrace(durationMs: Long = 60_000L) {
            settingsBoostGraceUntilMs = System.currentTimeMillis() + durationMs
        }
        private const val MAX_NODES_PER_SCAN = 75
        private const val MAX_SCAN_DEPTH = 11
        private const val MAX_SHORT_VIDEO_NODES_PER_SCAN = 65
        private const val MAX_SHORT_VIDEO_SCAN_DEPTH = 10
        private const val PLAY_STORE_PACKAGE = "com.android.vending"

        private val SHORT_VIDEO_GUARD_PACKAGES = setOf(
            "com.instagram.android",
            "com.google.android.youtube",
            "com.facebook.katana",
            "com.facebook.lite",
            "com.snapchat.android"
        )

        private val TIKTOK_PACKAGES = setOf(
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill"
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
            "com.duckduckgo.mobile.android"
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

        private val TAMPER_WATCH_PACKAGES = setOf(
            "com.android.settings",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.oplus.appdetail",
            "com.coloros.appdetail",
            PLAY_STORE_PACKAGE,
            "com.miui.securitycenter",
            "com.samsung.android.lool",
            "com.coloros.safecenter",
            "com.oplus.safecenter",
            "com.huawei.systemmanager",
            "com.vivo.permissionmanager"
        )

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    }
}
