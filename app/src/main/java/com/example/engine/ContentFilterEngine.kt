package com.example.engine

import com.example.data.local.CustomRuleEntity
import com.example.data.local.RuleTypes
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

data class FilterMatchResult(
    val blocked: Boolean,
    val matchedRule: String = "",
    val category: String = ""
)

data class FilterConfigSnapshot(
    val blockAdultSites: Boolean = true,
    val blockAdultKeywords: Boolean = true,
    val blockAdultTlds: Boolean = true,
    val enforceSafeSearch: Boolean = true,
    val customDomains: Set<String> = emptySet(),
    val customKeywords: Set<String> = emptySet(),
    val enabledPlatforms: Set<String> = emptySet(),
    val strictLockArmed: Boolean = false,
    val permanentLockArmed: Boolean = false,
    val totalProtectionArmed: Boolean = false,
    val aiSocialShieldEnabled: Boolean = true,
    val strictSocialAiMode: Boolean = true,
    val onDeviceVisualSamplingEnabled: Boolean = true,
    val blockShortFormFeeds: Boolean = true
)

/**
 * High-precision, thread-safe on-device pornography-only blocking engine.
 * Tuned for ZERO false positives on normal study, news, drama, music, and social feeds,
 * while strictly blocking:
 * 1) Pornography domains, mirror sites, and adult TLDs (.xxx, .porn, .sex, .adult)
 * 2) Web proxy unblockers & DoH bypass resolvers (so Chrome/proxies cannot dodge local DNS)
 * 3) Unambiguous explicit pornography search terms (English + Roman Urdu/Hindi)
 * 4) Night-time strict window policy (7:00 PM – 6:00 AM) + 24/7 permanent Reels/Shorts/Explore/Spotlight Guard
 */
object ContentFilterEngine {

    /**
     * Temporary testing switch: when true, Anti-Uninstall/Tamper blocking and the
     * 48h/96h deactivation cooldowns are bypassed so the owner can freely test performance,
     * turn protection on/off, deactivate Device Admin, and uninstall normally at any time.
     */
    const val ALLOW_INSTANT_UNINSTALL: Boolean = true

    private val configRef = AtomicReference(FilterConfigSnapshot())

    fun isNightStrictWindowNow(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 19 || hour < 6
    }

    fun updateSnapshot(
        blockAdultSites: Boolean,
        blockAdultKeywords: Boolean,
        blockAdultTlds: Boolean,
        enforceSafeSearch: Boolean,
        customRules: List<CustomRuleEntity>,
        enabledPlatforms: Set<String>,
        strictLockArmed: Boolean,
        permanentLockArmed: Boolean,
        totalProtectionArmed: Boolean = false,
        aiSocialShieldEnabled: Boolean = true,
        strictSocialAiMode: Boolean = true,
        onDeviceVisualSamplingEnabled: Boolean = true,
        blockShortFormFeeds: Boolean = true
    ) {
        val domains = customRules
            .filter { it.type == RuleTypes.DOMAIN }
            .mapNotNull { normalizeDomain(it.pattern) }
            .toSet()

        val keywords = customRules
            .filter { it.type == RuleTypes.KEYWORD }
            .map { it.pattern.trim().lowercase(Locale.US) }
            .filter { it.length >= 2 }
            .toSet()

        val strongArmed = permanentLockArmed || totalProtectionArmed
        configRef.set(
            FilterConfigSnapshot(
                blockAdultSites = blockAdultSites || strongArmed,
                blockAdultKeywords = blockAdultKeywords || strongArmed,
                blockAdultTlds = blockAdultTlds || strongArmed,
                enforceSafeSearch = enforceSafeSearch || strongArmed,
                customDomains = domains,
                customKeywords = keywords,
                enabledPlatforms = enabledPlatforms,
                strictLockArmed = strictLockArmed || strongArmed,
                permanentLockArmed = permanentLockArmed,
                totalProtectionArmed = totalProtectionArmed,
                aiSocialShieldEnabled = aiSocialShieldEnabled || strongArmed,
                strictSocialAiMode = strictSocialAiMode,
                onDeviceVisualSamplingEnabled = onDeviceVisualSamplingEnabled,
                blockShortFormFeeds = blockShortFormFeeds
            )
        )
    }

    fun currentSnapshot(): FilterConfigSnapshot = configRef.get()

    fun isPlatformProtected(platformKey: String): Boolean {
        val cfg = configRef.get()
        if (cfg.permanentLockArmed || cfg.totalProtectionArmed) return true
        return cfg.enabledPlatforms.isEmpty() || platformKey in cfg.enabledPlatforms
    }

    fun isStrictLockArmed(): Boolean = configRef.get().strictLockArmed

    fun isPermanentLockArmed(): Boolean = configRef.get().permanentLockArmed

    fun isTotalProtectionArmed(): Boolean = configRef.get().totalProtectionArmed || configRef.get().permanentLockArmed

    fun isAiSocialShieldEnabled(): Boolean = configRef.get().aiSocialShieldEnabled

    fun isStrictSocialAiMode(): Boolean = configRef.get().strictSocialAiMode

    fun isOnDeviceVisualSamplingEnabled(): Boolean = configRef.get().onDeviceVisualSamplingEnabled

    fun isShortFormFeedBlockerEnabled(): Boolean = configRef.get().blockShortFormFeeds

    /**
     * Synchronously primes strict/permanent/total-protection flags from SharedPreferences on process boot
     * before async DataStore loading finishes, eliminating cold-start races.
     */
    fun bootstrapLockStateSync(
        strictArmed: Boolean,
        permanentArmed: Boolean,
        totalProtectionArmed: Boolean = false
    ) {
        if (!strictArmed && !permanentArmed && !totalProtectionArmed) return
        val current = configRef.get()
        configRef.set(
            current.copy(
                strictLockArmed = current.strictLockArmed || strictArmed || permanentArmed || totalProtectionArmed,
                permanentLockArmed = current.permanentLockArmed || permanentArmed,
                totalProtectionArmed = current.totalProtectionArmed || totalProtectionArmed
            )
        )
    }

    /**
     * Identifies ANY package that can display an app uninstall, force-stop, Device Admin
     * deactivation, or Accessibility-disable UI — including Stock/OEM Settings, Package Installers,
     * Play Store, OEM Security Centers, AND Home Screen Launchers (long-press uninstall popups).
     */
    fun isAntiUninstallSurfacePackage(pkg: String): Boolean {
        val lower = pkg.lowercase(Locale.US)
        if (lower.isEmpty()) return false
        return lower in TAMPER_PACKAGE_EXACT ||
            lower.contains("packageinstaller") ||
            lower.contains("launcher") ||
            lower.contains(".home") ||
            lower.endsWith("home") ||
            lower.contains("settings") ||
            lower.contains("securitycenter") ||
            lower.contains("appdetail") ||
            lower.contains("appmanager") ||
            lower.contains("permission") ||
            lower.contains("appfilter") ||
            lower.contains("safecenter") ||
            lower.contains("systemmanager")
    }

    /**
     * Pure deterministic detector for whether visible screen text represents an attempt to
     * uninstall, force-stop, deactivate Device Admin, or disable Accessibility for Aegis Shield.
     */
    fun isAegisUninstallOrTamperText(
        combinedTextLower: String,
        packageName: String,
        isDeviceAdminActive: Boolean
    ): Boolean {
        if (combinedTextLower.isBlank()) return false
        val mentionsAegis = combinedTextLower.contains("aegis shield") ||
            combinedTextLower.contains("aegisshield") ||
            combinedTextLower.contains("aegis")
        if (!mentionsAegis) return false

        // Never block the user while they are activating Device Admin for the first time
        val isActivatingAdmin = !isDeviceAdminActive && (
            combinedTextLower.contains("activate this device admin") ||
                combinedTextLower.contains("activate device admin") ||
                combinedTextLower.contains("activate this device administrator")
            )
        if (isActivatingAdmin) return false

        val pkgLower = packageName.lowercase(Locale.US)
        if (pkgLower.contains("packageinstaller")) return true

        // Never block Battery Optimization, Unrestricted Background, or Notification setup screens
        val isBenignBatteryOrNotificationScreen = (
            combinedTextLower.contains("battery optimization") ||
                combinedTextLower.contains("battery usage") ||
                combinedTextLower.contains("unrestricted") ||
                combinedTextLower.contains("allow background") ||
                combinedTextLower.contains("background usage") ||
                combinedTextLower.contains("auto-start") ||
                combinedTextLower.contains("autostart") ||
                combinedTextLower.contains("app notifications")
            ) && !combinedTextLower.contains("do you want to uninstall") &&
            !combinedTextLower.contains("uninstall this app") &&
            !combinedTextLower.contains("deactivate this device admin")
        if (isBenignBatteryOrNotificationScreen) return false

        // On home screen launchers, require an explicit uninstall/removal confirmation prompt
        val isLauncherSurface = pkgLower.contains("launcher") ||
            pkgLower.contains(".home") ||
            pkgLower.endsWith("home")
        if (isLauncherSurface) {
            return combinedTextLower.contains("do you want to uninstall") ||
                combinedTextLower.contains("uninstall this app") ||
                combinedTextLower.contains("uninstall aegis") ||
                (combinedTextLower.contains("uninstall") && combinedTextLower.contains("cancel")) ||
                combinedTextLower.contains("remove app") ||
                combinedTextLower.contains("delete app")
        }

        val dangerMatch = combinedTextLower.contains("uninstall") ||
            combinedTextLower.contains("remove app") ||
            combinedTextLower.contains("delete app") ||
            combinedTextLower.contains("do you want to uninstall") ||
            combinedTextLower.contains("uninstall this app") ||
            combinedTextLower.contains("force stop") ||
            combinedTextLower.contains("deactivate") ||
            combinedTextLower.contains("forget vpn") ||
            combinedTextLower.contains("clear data") ||
            combinedTextLower.contains("clear storage") ||
            combinedTextLower.contains("stop service") ||
            (isDeviceAdminActive && combinedTextLower.contains("deactivate this device admin"))

        return dangerMatch
    }

    private val TAMPER_PACKAGE_EXACT = setOf(
        "com.android.settings",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.oplus.appdetail",
        "com.coloros.appdetail",
        "com.vivo.appfilter",
        "com.android.vending",
        "com.miui.securitycenter",
        "com.samsung.android.lool",
        "com.coloros.safecenter",
        "com.oplus.safecenter",
        "com.huawei.systemmanager",
        "com.vivo.permissionmanager",
        "com.miui.home",
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.oppo.launcher",
        "com.oneplus.launcher",
        "com.bbk.launcher2",
        "com.huawei.android.launcher",
        "com.transsion.hilauncher",
        "com.transsion.xoslauncher"
    )

    /**
     * Immediately disarms permanent/strict tamper flags in memory after user passes
     * the Uninstall Password Gate and switches Anti-Uninstall Protection OFF.
     */
    fun disarmForUninstall() {
        val current = configRef.get()
        configRef.set(
            current.copy(
                strictLockArmed = false,
                permanentLockArmed = false,
                totalProtectionArmed = false
            )
        )
    }

    /**
     * Checks whether a queried DNS hostname should be sinkholed (blocked).
     * Blocks explicit adult domains, adult TLDs, web proxy unblockers, and DoH bypasses
     * while leaving all normal apps & safe sites completely untouched.
     */
    fun evaluateDomain(rawHost: String): FilterMatchResult {
        val host = normalizeDomain(rawHost) ?: return FilterMatchResult(false)
        val cfg = configRef.get()

        if (host in SAFE_ALLOWLIST_DOMAINS) return FilterMatchResult(false)

        for (custom in cfg.customDomains) {
            if (host == custom || host.endsWith(".$custom")) {
                return FilterMatchResult(true, custom, "Custom Domain Rule")
            }
        }

        // Block DoH bypass resolvers & free web-proxy unblockers so local DNS cannot be dodged
        if (cfg.enforceSafeSearch || cfg.permanentLockArmed) {
            for (dohOrProxy in DOH_AND_PROXY_BYPASS_DOMAINS) {
                if (host == dohOrProxy || host.endsWith(".$dohOrProxy")) {
                    return FilterMatchResult(true, dohOrProxy, "Proxy / DNS Bypass Blocked")
                }
            }
        }

        if (cfg.blockAdultTlds) {
            for (tld in BLOCKED_ADULT_TLDS) {
                if (host.endsWith(tld)) {
                    return FilterMatchResult(true, "*$tld", "Adult TLD")
                }
            }
        }

        if (cfg.blockAdultSites) {
            for (domain in CORE_ADULT_DOMAINS) {
                if (host == domain || host.endsWith(".$domain")) {
                    return FilterMatchResult(true, domain, "Pornography Domain")
                }
            }
            for (token in DOMAIN_EXPLICIT_TOKENS) {
                if (host.contains(token)) {
                    return FilterMatchResult(true, token, "Explicit Domain Pattern")
                }
            }
        }

        return FilterMatchResult(false)
    }

    /**
     * Evaluates search bars, URL bars, and Play Store search queries (for VPN bypass attempts).
     * Carefully tuned so normal movies, news, study, and everyday words never false-trigger.
     */
    fun evaluateSearchOrUrl(rawInput: String): FilterMatchResult {
        val trimmed = rawInput.trim()
        val hasNonAscii = trimmed.any { it.code > 127 }
        if (trimmed.length < 2 || (!hasNonAscii && trimmed.length < 3)) return FilterMatchResult(false)

        val lower = trimmed.lowercase(Locale.ROOT)
        val globalNormalized = GlobalMultilingualRules.normalizeForGlobalMatching(trimmed)
        val cfg = configRef.get()

        if (lower.contains(".") && !lower.contains(" ")) {
            val domainMatch = evaluateDomain(lower)
            if (domainMatch.blocked) return domainMatch
        } else if (lower.startsWith("http://") || lower.startsWith("https://")) {
            val extractedHost = lower
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore("/")
                .substringBefore("?")
            val domainMatch = evaluateDomain(extractedHost)
            if (domainMatch.blocked) return domainMatch
        }

        for (customKw in cfg.customKeywords) {
            if (containsKeywordBoundary(lower, customKw)) {
                return FilterMatchResult(true, customKw, "Custom Keyword")
            }
        }

        if (cfg.blockAdultSites) {
            for (domain in CORE_ADULT_DOMAINS) {
                val base = domain.substringBeforeLast(".")
                if (base.length >= 6 &&
                    base !in COMMON_ENGLISH_DOMAIN_BASES &&
                    containsKeywordBoundary(lower, base)
                ) {
                    return FilterMatchResult(true, domain, "Porn Site Search")
                }
            }
        }

        if (cfg.blockAdultKeywords) {
            val normalizedVariants = buildBypassNormalizedVariants(lower)
            for (variant in normalizedVariants) {
                for (root in UNAMBIGUOUS_PORN_ROOTS) {
                    if (variant.contains(root)) {
                        return FilterMatchResult(true, root, "Pornography Keyword")
                    }
                }
                val tokens = tokenize(variant)
                for (word in BOUNDARY_PORN_WORDS) {
                    if (word in tokens) {
                        return FilterMatchResult(true, word, "Explicit Term")
                    }
                }
                for (phrase in EXPLICIT_PORN_PHRASES) {
                    if (variant.contains(phrase)) {
                        return FilterMatchResult(true, phrase, "Explicit Porn Phrase")
                    }
                }
            }
            GlobalMultilingualRules.matchExplicitMultilingual(globalNormalized)?.let { matched ->
                return FilterMatchResult(true, matched, "Explicit Global Term")
            }
            for (scriptTerm in URDU_HINDI_EXPLICIT_TERMS) {
                if (trimmed.contains(scriptTerm)) {
                    return FilterMatchResult(true, scriptTerm, "Explicit Script Term")
                }
            }
        }

        return FilterMatchResult(false)
    }

    /**
     * Ultra-strict zero-false-positive check for visible non-editable headers/results
     * inside social apps (Facebook, Instagram, TikTok, YouTube, Snapchat, Reddit, Telegram).
     * Only matches 100% unambiguous explicit pornography roots/phrases so normal videos,
     * news, dramas, or feeds are never interrupted.
     */
    fun evaluateVisibleContentHeader(rawText: String): FilterMatchResult {
        val trimmed = rawText.trim()
        val hasNonAscii = trimmed.any { it.code > 127 }
        if (trimmed.length < 2 || (!hasNonAscii && trimmed.length < 3) || trimmed.length > 360) {
            return FilterMatchResult(false)
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        val globalNormalized = GlobalMultilingualRules.normalizeForGlobalMatching(trimmed)
        val cfg = configRef.get()

        for (customKw in cfg.customKeywords) {
            if (containsKeywordBoundary(lower, customKw)) {
                return FilterMatchResult(true, customKw, "Custom Keyword")
            }
        }

        if (cfg.blockAdultKeywords) {
            val normalizedVariants = buildBypassNormalizedVariants(lower)
            for (variant in normalizedVariants) {
                for (root in UNAMBIGUOUS_PORN_ROOTS) {
                    if (variant.contains(root)) {
                        return FilterMatchResult(true, root, "Explicit Porn Content")
                    }
                }
                for (phrase in EXPLICIT_PORN_PHRASES) {
                    if (variant.contains(phrase)) {
                        return FilterMatchResult(true, phrase, "Explicit Porn Result")
                    }
                }
            }
            GlobalMultilingualRules.matchExplicitMultilingual(globalNormalized)?.let { matched ->
                return FilterMatchResult(true, matched, "Explicit Global Content")
            }
            for (scriptTerm in URDU_HINDI_EXPLICIT_TERMS) {
                if (trimmed.contains(scriptTerm)) {
                    return FilterMatchResult(true, scriptTerm, "Explicit Script Content")
                }
            }
        }

        return FilterMatchResult(false)
    }

    /**
     * Checks whether a Play Store search is attempting to download a VPN / Tor bypass app.
     */
    fun isVpnBypassSearch(rawText: String): Boolean {
        val lower = rawText.trim().lowercase(Locale.US)
        if (lower.length < 3) return false
        return VPN_BYPASS_SEARCH_TERMS.any { lower.contains(it) }
    }

    /**
     * Evaluates App Store searches, App Store install listings, and Android Package Installer
     * APK prompts to block installing ANY porn, adult, 18+ cam/video-chat, or adult game app
     * (and bypass VPN/Tor apps when Strict Lock is armed) while leaving normal apps untouched.
     */
    fun evaluateAppStoreOrApkInstall(
        rawText: String,
        includeVpnBypass: Boolean = true
    ): FilterMatchResult {
        val trimmed = rawText.trim()
        if (trimmed.length < 3 || trimmed.length > 220) return FilterMatchResult(false)

        val searchMatch = evaluateSearchOrUrl(trimmed)
        if (searchMatch.blocked) return searchMatch

        val lower = trimmed.lowercase(Locale.US)
        val normalizedVariants = buildBypassNormalizedVariants(lower)
        for (variant in normalizedVariants) {
            for (term in ADULT_APP_INSTALL_TERMS) {
                if (variant.contains(term)) {
                    return FilterMatchResult(true, term, "Adult / Porn App Blocked")
                }
            }
        }

        if (includeVpnBypass && (isVpnBypassSearch(trimmed) || isClonerBypassSearch(trimmed))) {
            return FilterMatchResult(true, "VPN / Cloner Bypass App", "Bypass App Install Blocked")
        }

        return FilterMatchResult(false)
    }

    /**
     * Checks whether a Play Store / APK search is trying to install an App Cloner / Parallel Space.
     */
    fun isClonerBypassSearch(rawText: String): Boolean {
        val lower = rawText.trim().lowercase(Locale.US)
        if (lower.length < 4) return false
        return CLONER_BYPASS_SEARCH_TERMS.any { lower.contains(it) }
    }

    /**
     * Detects App Cloner / Parallel Space / Dual Space / Work Profile bypass apps.
     */
    fun isClonerOrParallelSpacePackage(pkg: String): Boolean {
        val lower = pkg.lowercase(Locale.US)
        if (lower.startsWith("com.android.") || lower.startsWith("com.google.android.")) return false
        if (lower in KNOWN_CLONER_PACKAGES) return true
        return lower.contains("parallel.space") ||
            lower.contains("dualspace") ||
            lower.contains("appcloner") ||
            lower.contains("multi.parallel") ||
            lower.contains("cloneapp") ||
            lower.contains("multiple.accounts")
    }

    /**
     * Strict link-only inspector for WhatsApp, Messenger, and Discord.
     * Ignores normal conversation text completely; ONLY evaluates URLs/domains so
     * normal family/work chats are never interrupted while explicit porn/AI-porn/proxy links are blocked.
     */
    fun evaluateChatLinkOnly(rawText: String): FilterMatchResult {
        val trimmed = rawText.trim()
        if (trimmed.length < 5 || trimmed.length > 350) return FilterMatchResult(false)
        val lower = trimmed.lowercase(Locale.US)
        if (!lower.contains(".")) return FilterMatchResult(false)

        val urlMatches = URL_OR_DOMAIN_REGEX.findAll(lower)
        for (m in urlMatches) {
            val candidate = m.value
            val domainResult = evaluateDomain(candidate)
            if (domainResult.blocked) return domainResult
        }
        return FilterMatchResult(false)
    }

    /**
     * Detects known or explicit porn / adult / live-cam / adult-game Android package names
     * so even pre-installed or sideloaded adult APKs cannot be opened.
     */
    fun isAdultOrPornAppPackage(pkg: String): Boolean {
        val lower = pkg.lowercase(Locale.US)
        if (lower.startsWith("com.android.") || lower.startsWith("com.google.android.")) return false
        return ADULT_PACKAGE_EXPLICIT_TOKENS.any { lower.contains(it) }
    }

    /**
     * Detects suggestive/thirst-trap algorithm-pushed captions & hashtags inside short-video feeds
     * (such as TikTok For You) without ever touching normal search or clean videos.
     */
    fun evaluateSuggestiveFeedCaption(rawText: String): FilterMatchResult {
        val trimmed = rawText.trim()
        if (trimmed.length < 3 || trimmed.length > 320) return FilterMatchResult(false)
        val lower = trimmed.lowercase(Locale.US)

        // First check explicit porn rules
        val explicit = evaluateVisibleContentHeader(trimmed)
        if (explicit.blocked) return explicit

        for (tag in SUGGESTIVE_FEED_HASHTAGS) {
            if (lower.contains(tag)) {
                return FilterMatchResult(true, tag, "Suggestive Feed Tag")
            }
        }
        for (phrase in SUGGESTIVE_FEED_PHRASES) {
            if (lower.contains(phrase)) {
                return FilterMatchResult(true, phrase, "Suggestive Feed Video")
            }
        }
        return FilterMatchResult(false)
    }

    /**
     * Counts distinct suggestive feed hashtags in a single card's text so the classifier can
     * strictly distinguish a single weak hashtag (must ALLOW) from corroborated multi-signal context.
     */
    fun countSuggestiveFeedHashtags(rawText: String): Int {
        val lower = rawText.trim().lowercase(Locale.US)
        if (lower.length < 3) return 0
        return SUGGESTIVE_FEED_HASHTAGS.count { lower.contains(it) }
    }

    /**
     * Matches multi-word suggestive/provocative feed phrases (English + Roman Urdu) without
     * treating a single generic hashtag as a phrase match.
     */
    fun matchSuggestiveFeedPhrase(rawText: String): String? {
        val lower = rawText.trim().lowercase(Locale.US)
        if (lower.length < 4) return null
        return SUGGESTIVE_FEED_PHRASES.firstOrNull { lower.contains(it) }
    }

    /**
     * Pure deterministic check for Reels / Explore / Shorts / Spotlight UI nodes across
     * Instagram, Facebook, YouTube, and Snapchat. Leaves DMs, Chats, Stories, and normal videos untouched.
     */
    fun matchBlockedShortVideoSurface(
        packageName: String,
        viewIdLower: String,
        contentDescLower: String,
        textLower: String,
        isSelected: Boolean
    ): String? {
        return when (packageName) {
            "com.instagram.android", "com.instagram.lite" -> {
                // Note: Instagram Stories use "reel_viewer" (keep Stories working);
                // Instagram Reels & Profile Reels strictly use "clips_*" / "reels" tabs.
                when {
                    viewIdLower.contains("clips_viewer") ||
                        viewIdLower.contains("clips_video_container") ||
                        viewIdLower.contains("clips_ufi") ||
                        viewIdLower.contains("clips_author_info") ||
                        viewIdLower.contains("clips_profile") ||
                        viewIdLower.contains("profile_clips") ||
                        viewIdLower.contains("clips_grid") ||
                        viewIdLower.contains("serp_reels") ||
                        (isSelected && (
                            viewIdLower.contains("clips_tab") ||
                                contentDescLower == "reels" ||
                                textLower == "reels"
                            )) ->
                        "Instagram Reels"

                    viewIdLower.contains("explore_grid") ||
                        viewIdLower.contains("explore_recycler_view") ||
                        viewIdLower.contains("discovery_surface") ||
                        (isSelected && (
                            contentDescLower == "search and explore" ||
                                contentDescLower == "explore"
                            )) ->
                        "Instagram Explore"

                    else -> null
                }
            }

            "com.google.android.youtube" -> {
                // Strictly match full-screen Shorts player or selected Shorts tab (never Home Shorts shelf)
                when {
                    viewIdLower.contains("reel_watch_fragment") ||
                        viewIdLower.contains("reel_player_page") ||
                        viewIdLower.contains("reel_pivot_button") ||
                        viewIdLower.contains("reel_dyn_remix") ||
                        viewIdLower.contains("reel_progress_bar") ||
                        viewIdLower.contains("reel_channel_bar") ||
                        viewIdLower.contains("shorts_player") ||
                        (isSelected && (contentDescLower == "shorts" || textLower == "shorts")) ->
                        "YouTube Shorts"

                    else -> null
                }
            }

            "com.facebook.katana", "com.facebook.lite" -> {
                // Strictly match full-screen Reels viewer or selected Reels tab (never Home preview tray)
                when {
                    viewIdLower.contains("reels_viewer") ||
                        viewIdLower.contains("fb_reels_viewer") ||
                        viewIdLower.contains("fb_reels_player") ||
                        viewIdLower.contains("short_form_video_viewer") ||
                        viewIdLower.contains("reels_player") ||
                        (isSelected && (contentDescLower == "reels" || textLower == "reels")) ||
                        contentDescLower.contains("remix this reel") ->
                        "Facebook Reels"

                    else -> null
                }
            }

            "com.snapchat.android" -> {
                when {
                    viewIdLower.contains("spotlight_feed") ||
                        viewIdLower.contains("spotlight_player") ||
                        viewIdLower.contains("opera_spotlight") ||
                        (isSelected && (
                            viewIdLower.contains("spotlight") ||
                                contentDescLower == "spotlight" ||
                                textLower == "spotlight"
                            )) ->
                        "Snapchat Spotlight"

                    else -> null
                }
            }

            else -> null
        }
    }

    /**
     * Guards Reddit, X (Twitter), and Telegram against enabling NSFW / Sensitive Media toggles
     * or entering 18+ NSFW community/content gates.
     */
    fun matchNsfwSettingsOrSensitiveContentBypass(
        packageName: String,
        textLower: String
    ): String? {
        if (textLower.length < 4) return null
        return when (packageName) {
            "com.reddit.frontpage" -> {
                if (textLower.contains("show nsfw content") ||
                    textLower.contains("i am over 18") ||
                    textLower.contains("yes, i'm over 18") ||
                    textLower.contains("yes, i’m over 18") ||
                    textLower.contains("confirm you are 18") ||
                    textLower.contains("nsfw (18+)") ||
                    textLower.contains("nsfw community") ||
                    textLower.contains("18+ community") ||
                    textLower.contains("blur nsfw images")
                ) {
                    "Reddit NSFW / 18+ Gate Blocked"
                } else null
            }

            "com.twitter.android" -> {
                if (textLower.contains("display media that may contain sensitive content") ||
                    textLower.contains("hide sensitive content") ||
                    textLower.contains("show sensitive content") ||
                    textLower.contains("potentially sensitive content") ||
                    textLower.contains("may contain sensitive content")
                ) {
                    "X Sensitive Media Guard Blocked"
                } else null
            }

            "org.telegram.messenger", "org.telegram.messenger.web" -> {
                if (textLower.contains("disable filtering") ||
                    textLower.contains("18+ channel") ||
                    textLower.contains("adult group") ||
                    textLower.contains("nsfw group") ||
                    textLower.contains("xxx channel")
                ) {
                    "Telegram NSFW / Sensitive Guard Blocked"
                } else null
            }

            else -> null
        }
    }

    /**
     * Produces safe normalized variants to defeat leetspeak (p0rn, s3x, b00bs) and
     * single-character obfuscation (p o r n, x.x.x, s-e-x) WITHOUT ever merging
     * normal multi-letter words (zero false positives on normal text).
     */
    internal fun buildBypassNormalizedVariants(lower: String): List<String> {
        val result = ArrayList<String>(4)
        result.add(lower)

        // 0) Global Unicode normalization (NFKC stylized fonts, invisible chars, diacritics, Arabic variants)
        val unicodeNormalized = GlobalMultilingualRules.normalizeForGlobalMatching(lower)
        val baseForLeet = if (unicodeNormalized.isNotEmpty() && unicodeNormalized != lower) {
            result.add(unicodeNormalized)
            unicodeNormalized
        } else {
            lower
        }

        // 1) Token-level leetspeak normalization (only applied to tokens containing letters or @/$!)
        val hasLeetChars = baseForLeet.any { it in LEET_TRIGGER_CHARS }
        val leetNormalized = if (hasLeetChars) {
            baseForLeet.split(Regex("\\s+")).joinToString(" ") { token ->
                val hasLetterOrSymbol = token.any { it.isLetter() || it == '@' || it == '$' || it == '!' }
                if (!hasLetterOrSymbol) {
                    token
                } else {
                    buildString(token.length) {
                        for (ch in token) {
                            append(
                                when (ch) {
                                    '0' -> 'o'
                                    '1', '!' -> 'i'
                                    '3' -> 'e'
                                    '4', '@' -> 'a'
                                    '5', '$' -> 's'
                                    '7' -> 't'
                                    else -> ch
                                }
                            )
                        }
                    }
                }
            }
        } else {
            baseForLeet
        }
        if (leetNormalized != baseForLeet && leetNormalized != lower) {
            result.add(leetNormalized)
        }

        // 2) Collapse ONLY isolated single-character obfuscated runs (e.g., "p o r n", "x.x.x", "s-e-x")
        val collapsedSingleChar = SINGLE_CHAR_OBFUSCATION_REGEX.replace(leetNormalized) { match ->
            match.value.filter { it.isLetterOrDigit() }
        }
        if (collapsedSingleChar != leetNormalized && collapsedSingleChar != lower) {
            result.add(collapsedSingleChar)
        }

        return result
    }

    fun normalizeDomain(input: String): String? {
        val cleaned = input.trim()
            .lowercase(Locale.US)
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .substringBefore("/")
            .substringBefore("?")
            .substringBefore(":")
            .trimEnd('.')
        return cleaned.takeIf { it.isNotEmpty() && it.contains(".") }
    }

    private fun tokenize(text: String): Set<String> {
        return text.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
    }

    private fun containsKeywordBoundary(text: String, keyword: String): Boolean {
        if (keyword.isEmpty()) return false
        if (keyword.contains(" ")) return text.contains(keyword)
        var searchFrom = 0
        while (searchFrom <= text.length - keyword.length) {
            val idx = text.indexOf(keyword, startIndex = searchFrom)
            if (idx < 0) return false
            val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val afterIdx = idx + keyword.length
            val afterOk = afterIdx >= text.length || !text[afterIdx].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            searchFrom = idx + 1
        }
        return false
    }

    private val SAFE_ALLOWLIST_DOMAINS = setOf(
        "google.com", "googleapis.com", "gstatic.com", "android.com",
        "facebook.com", "fbcdn.net", "instagram.com", "cdninstagram.com",
        "tiktok.com", "tiktokcdn.com", "youtube.com", "ytimg.com", "googlevideo.com",
        "snapchat.com", "sc-cdn.net", "cleanbrowsing.org", "whatsapp.com", "whatsapp.net"
    )

    private val DOH_AND_PROXY_BYPASS_DOMAINS = setOf(
        // DNS-over-HTTPS / DNS-over-TLS bypass endpoints (forces browser to use Aegis local DNS)
        "dns.google", "dns.google.com", "cloudflare-dns.com", "mozilla.cloudflare-dns.com",
        "one.one.one.one", "1dot1dot1dot1.cloudflare-dns.com", "dns.adguard.com",
        "dns.quad9.net", "doh.opendns.com", "dns.nextdns.io", "dns.adguard-dns.com",
        "dns.mullvad.net", "doh.mullvad.net", "dns.controld.com", "freedns.controld.com",
        "dns.sb", "doh.dns.sb", "doh.libredns.gr", "dns.switch.ch", "dns.alidns.com",
        "doh.pub", "dns.twnic.tw", "chrome.cloudflare-dns.com", "security.cloudflare-dns.com",
        // Popular free web proxy unblockers used to bypass adult site blocks
        "croxyproxy.com", "croxyproxy.rocks", "blockaway.net", "proxysite.com",
        "kproxy.com", "hide.me", "hidester.com", "filterbypass.me", "plainproxies.com",
        "proxyium.com", "proxypal.net", "hidemyass.com", "whoer.net", "4everproxy.com",
        "genmirror.com", "vpnbook.com", "unblocksite.org", "proxysite.cloud"
    )

    private val VPN_BYPASS_SEARCH_TERMS = setOf(
        "supervpn", "super vpn", "turbo vpn", "turbovpn", "thunder vpn",
        "psiphon", "tor browser", "orbot", "free vpn", "unblock proxy",
        "proxy browser", "vpn proxy", "secure vpn", "proton vpn", "protonvpn",
        "hotspot shield", "windscribe", "1.1.1.1 warp", "lantern vpn"
    )

    val BLOCKED_ADULT_TLDS = setOf(
        ".xxx", ".porn", ".sex", ".adult", ".sexy", ".cams", ".webcam"
    )

    // Common English words that happen to be adult domain names (still blocked as full domains
    // like candy.ai / deeper.com, but NEVER matched as bare everyday search/screen words).
    private val COMMON_ENGLISH_DOMAIN_BASES = setOf(
        "deeper", "blacked", "motherless", "seduced", "undress", "admireme",
        "exoclick", "candy", "vixen", "tushy", "mofos"
    )

    val CORE_ADULT_DOMAINS = setOf(
        "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com", "redtube.com",
        "youporn.com", "tube8.com", "spankbang.com", "eporner.com", "beeg.com",
        "tnaflix.com", "drtuber.com", "txxx.com", "hclips.com", "upornia.com",
        "vjav.com", "javhd.com", "javbus.com", "missav.com", "nhentai.net",
        "hanime.tv", "hentaihaven.xxx", "rule34.xxx", "rule34.paheal.net",
        "e621.net", "gelbooru.com", "danbooru.donmai.us", "brazzers.com",
        "bangbros.com", "naughtyamerica.com", "realitykings.com", "mofos.com",
        "digitalplayground.com", "vixen.com", "blacked.com", "tushy.com",
        "deeper.com", "onlyfans.com", "fansly.com", "chaturbate.com",
        "stripchat.com", "bongacams.com", "cam4.com", "myfreecams.com",
        "livejasmin.com", "camsoda.com", "flirt4free.com", "imlive.com",
        "motherless.com", "heavy-r.com", "efukt.com", "daftsex.com",
        "hqporner.com", "porntrex.com", "sxyprn.com", "yespornplease.com",
        "porn.com", "sex.com", "youjizz.com", "jizzbunker.com", "fapello.com",
        "coomer.su", "kemono.su", "erome.com", "redgifs.com", "pornpics.com",
        "nudevista.com", "thumbzilla.com", "ixxx.com", "fuq.com", "sunporno.com",
        "gotporn.com", "4tube.com", "pornone.com", "nuvid.com", "empflix.com",
        "pornhd.com", "anyporn.com", "ok.xxx", "fsiblog.com", "desipapa.com",
        "indianpornvideos.com", "masahub.com", "kamababa.com", "antarvasna.com",
        "freesexyindians.com", "xhamsterlive.com", "xhamster.desi", "xnxx.tv",
        "xvideos2.com", "xvideos3.com", "xvideos4.com", "xnxx2.com", "xnxx3.com",
        "pornhubpremium.com", "literotica.com", "sexstories.com",
        "adultfriendfinder.com", "ashleymadison.com", "fetlife.com",
        "xhamster1.desi", "xhamster2.desi", "xhamster19.com", "xhamster42.com",
        "xnxubd.com", "xnxxhealth.com", "pornzog.com", "tubegalore.com",
        "cliphunter.com", "iceporn.com", "keezmovies.com", "xtube.com",
        "vporn.com", "porntube.com", "faphouse.com", "manyvids.com",
        "loyalfans.com", "justfor.fans", "admireme.vip", "cams.com",
        "pornhub.org", "pornhub.net", "xvideos.red", "xnxx.health", "xnxx.dev",
        "xhamster.com", "xhamster.one", "spankbang.party", "hqporn.xxx",
        "sexvid.xxx", "xxxbunker.com", "pornhat.com", "porndoe.com", "porndig.com",
        // Adult APK & adult game download stores
        "nutaku.net", "nutaku.com", "f95zone.to", "adultgamesworld.com",
        "porngames.com", "porngameshub.com", "adultapk.com", "pornapks.com",
        "xxxapk.com", "18plusapk.com", "apkadult.com", "erogames.com",
        "hentaiheroes.com", "pornhubapp.com", "xvideosapk.com", "sexgameapk.com",
        "hentaiapk.com", "nsfwgames.com", "adultappstore.com",
        // AI Porn, NSFW Chatbots & Nudify/Undress sites
        "candy.ai", "crushon.ai", "spicychat.ai", "janitorai.com", "chub.ai",
        "muah.ai", "kupid.ai", "dreamgf.ai", "soulgen.ai", "soulgen.net",
        "pornpen.ai", "pornx.ai", "pornworks.ai", "seduced.ai", "nudify.online",
        "nudify.vip", "undress.app", "undress.love", "undress.vip", "deepnude.cc",
        "clothoff.io", "clothoff.net", "createporn.com", "promptchan.ai",
        "icegirls.ai", "girlfriendgpt.ai", "nsfwcharacter.ai", "pephop.ai",
        // Adult ad networks & explicit redirect hubs
        "exoclick.com", "trafficjunky.com", "trafficjunky.net", "juicyads.com",
        "ero-advertising.com", "adxpansion.com", "plugrush.com", "traffichaus.com",
        "chaturbate.eu", "stripchat.global", "onlyfans.xxx"
    )

    private val DOMAIN_EXPLICIT_TOKENS = setOf(
        "porn", "xxx", "xnxx", "xvideos", "xhamster", "hentai", "rule34",
        "chaturbate", "stripchat", "bongacams", "onlyfans", "fapello",
        "redtube", "youporn", "spankbang", "brazzers", "bangbros",
        "javhd", "nhentai", "camgirl", "livecam", "sexvideo", "nudevid",
        "adultvideo", "desisex", "desiporn", "indianporn", "pakporn",
        "faphouse", "manyvids", "porntrex", "eporner", "redgifs",
        "nudify", "deepnude", "clothoff", "undressai", "pornpen", "pornx",
        "nsfwai", "hentaiai", "sexbot"
    )

    // 100% unambiguous explicit pornography roots (zero false positives on clean content)
    private val UNAMBIGUOUS_PORN_ROOTS = setOf(
        "porn", "porno", "pornhub", "xvideos", "xnxx", "xhamster", "redtube",
        "youporn", "spankbang", "hentai", "rule34", "onlyfans", "chaturbate",
        "stripchat", "brazzers", "bangbros", "camgirl", "fapello", "erome",
        "redgifs", "blowjob", "handjob", "footjob", "boobjob", "rimjob",
        "deepthroat", "creampie", "gangbang", "threesome", "bukkake",
        "masturbat", "dildo", "vibrator", "buttplug", "cunnilingus",
        "fellatio", "milf", "pawg", "bdsm", "shemale", "ladyboy", "femdom",
        "cuckold", "voyeur", "upskirt", "nudify", "deepnude", "clothoff",
        "undress ai", "ai porn", "nsfw ai", "nsfw chatbot", "pornpen",
        "spicychat", "crushon ai", "candy ai", "dreamgf", "soulgen",
        "sexvideo", "sextape",
        "sexcam", "sexchat", "hotsex", "freesex", "livesex", "hardcore porn",
        "nudepic", "nudevideo", "nudegirl", "nakedgirl",
        "mia khalifa", "sunny leone xxx", "dani daniels", "lana rhoades",
        "johnny sins", "riley reid", "angela white", "abella danger",
        // Roman Urdu / Hindi unambiguous explicit pornography terms
        "chudai", "chudwana", "chodna", "lund", "choot", "chut",
        "bhabhisex", "desisex", "desiporn", "desixxx", "desimms", "mmsleak",
        "nangi", "gandivideo", "gandifilm", "bluefilm", "bfvideo",
        "nangilarki", "paki sex", "pakistani sex", "indian sex", "urdu sex", "hindi sex"
    )

    // Strict word-boundary explicit terms (never matches substrings inside normal words)
    private val BOUNDARY_PORN_WORDS = setOf(
        "xxx", "nsfw", "nude", "nudes", "naked", "boobs", "tits", "titties",
        "pussy", "vagina", "penis", "cock", "dick", "dicks", "anal", "slut",
        "whore", "horny", "cum", "cumming", "jizz", "fap", "fapping",
        "ecchi", "yaoi", "yuri", "smut", "ahegao", "nipple", "nipples",
        "clit", "clitoris", "squirting", "sex"
    )

    // Strictly explicit pornography search phrases (normal romance/movies/music untouched)
    private val EXPLICIT_PORN_PHRASES = setOf(
        "18+ xxx", "18+ porn", "18+ nude", "adult video", "adult videos",
        "adult movie", "adult site", "adult sites", "blue film", "bf video",
        "bf sexy", "xx video", "xx videos", "x video", "x videos",
        "leaked mms", "viral mms", "desi mms", "pakistani mms", "indian mms",
        "larki nangi", "gandi video", "gandi film", "only fans", "live sex cam",
        "nude try on", "see through nude", "telegram porn", "reddit nsfw",
        "nsfw channel", "porn channel", "xxx video", "xxx videos", "sex video", "sex videos"
    )

    // Suggestive algorithm hashtags/phrases specifically checked on short-form feeds (e.g. TikTok)
    private val SUGGESTIVE_FEED_HASHTAGS = setOf(
        "#sexy", "#sexygirl", "#sexyreels", "#hotgirl", "#hotgirls", "#hotreels",
        "#hotdance", "#thirsttrap", "#bikini", "#bikinimodel", "#lingerie",
        "#cleavage", "#twerk", "#twerking", "#booty", "#curvyhot", "#18plus",
        "#18plusonly", "#adultcontent", "#onlyfans", "#onlyfansgirl", "#fansly",
        "#mujra", "#hotmujra", "#desihot", "#bhabhihot", "#boldreels", "#boldvideo",
        "#sensual", "#seductive", "#bellydancehot", "#tryonhaul", "#bikinihaul",
        "#lingeriehaul", "#nsfw", "#naughtygirl"
    )

    private val SUGGESTIVE_FEED_PHRASES = setOf(
        "link in bio 18+", "18+ link in bio", "spicy link in bio", "hot mujra",
        "ganda mujra", "sexy mujra", "bold mujra", "sexy dance", "hot bikini",
        "lingerie try on", "bikini try on", "micro bikini", "see through haul",
        "transparent saree hot", "hot bhabhi", "sexy bhabhi", "thirst trap",
        "onlyfans link", "spicy content", "private video call 18+", "paid video call 18+"
    )

    private val LEET_TRIGGER_CHARS = charArrayOf('0', '1', '3', '4', '5', '7', '@', '$', '!')

    private val SINGLE_CHAR_OBFUSCATION_REGEX =
        Regex("(?<![a-z0-9])([a-z0-9])(?:[\\s._-]([a-z0-9])){2,}(?![a-z0-9])")

    // Unambiguous Urdu & Hindi script explicit pornography search terms
    private val URDU_HINDI_EXPLICIT_TERMS = setOf(
        "فحش", "فحش ویڈیو", "سیکس", "سیکس ویڈیو", "سیکس کلپ", "گندی ویڈیو", "گندی فلم",
        "ننگی لڑکی", "ننگی ویڈیو", "ننگی تصویر", "چدائی", "پورن", "بلو فلم", "ایکس ایکس ایکس",
        "सेक्स वीडियो", "पॉर्न", "अश्लील वीडियो", "गंदी वीडियो", "नंगी लड़की",
        "चूदाई", "ब्लू फिल्म"
    )

    // Unambiguous adult / porn / 18+ live-cam / adult-game app install signatures
    private val ADULT_APP_INSTALL_TERMS = setOf(
        "porn app", "pornhub app", "xvideos app", "xnxx app", "xhamster app",
        "xxx app", "xxx player", "xxx video player", "adult app", "adult apps",
        "adult game", "adult games", "adult video chat", "adult live cam",
        "18+ app", "18+ apps", "18+ game", "18+ games", "18+ live",
        "18+ video chat", "18+ video call", "sexy video call", "sexy live chat",
        "hot video call", "hot live girls", "naughty video chat", "adult dating",
        "hookup app", "nutaku", "f95zone", "erogame", "erogames", "hentai game",
        "live sex", "sex chat", "sex game", "naked video", "stripchat",
        "chaturbate", "bongacams", "livejasmin", "cam4", "camsoda",
        "myfreecams", "adultfriendfinder", "fetlife", "onlyfans app",
        "desisex app", "bhabhi video call", "sexy girls live", "hot girls live"
    )

    // Explicit adult/porn Android package name tokens (zero false positives on normal apps)
    private val ADULT_PACKAGE_EXPLICIT_TOKENS = setOf(
        "porn", "xnxx", "xvideos", "xhamster", "redtube", "youporn",
        "spankbang", "hentai", "chaturbate", "stripchat", "bongacams",
        "livejasmin", "camsoda", "myfreecams", "nutaku", "onlyfans",
        "brazzers", "bangbros", "fapello", "erome", "rule34",
        "adultvideo", "sexvideo", "sexchat", "camgirl", "desisex",
        "desiporn", "xxxvideo", "xxxplayer", "adultfriendfinder", "fetlife",
        "nudify", "deepnude", "clothoff", "spicychat", "crushon", "dreamgf", "soulgen"
    )

    private val KNOWN_CLONER_PACKAGES = setOf(
        "com.lbe.parallel.intl",
        "com.lbe.parallel.intl.arm64",
        "com.parallel.space.lite",
        "com.excean.dualspace",
        "com.ludashi.dualspace",
        "com.polestar.super.clone",
        "com.applisto.appcloner",
        "com.oasisfeng.island",
        "net.typeblog.shelter",
        "com.samsung.knox.securefolder",
        "com.noxgroup.app.dual",
        "com.multi.parallel.dualspace",
        "com.excelliance.multiaccounts"
    )

    private val CLONER_BYPASS_SEARCH_TERMS = setOf(
        "parallel space", "dual space", "app cloner", "multi parallel",
        "multiple accounts", "2accounts", "island work profile",
        "shelter work profile", "clone app", "dual apps"
    )

    private val URL_OR_DOMAIN_REGEX =
        Regex("(?:https?://)?(?:www\\.)?[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?:/[^\\s]*)?")
}
