package com.example.data.model

import androidx.compose.ui.graphics.Color

enum class ProtectedPlatform(
    val key: String,
    val displayName: String,
    val category: String,
    val protectionSummary: String,
    val packages: List<String>,
    val accentColor: Color
) {
    CHROME(
        key = "chrome",
        displayName = "Google Chrome",
        category = "Browser",
        protectionSummary = "URL bar guard + Adult DNS + SafeSearch",
        packages = listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev"),
        accentColor = Color(0xFF4285F4)
    ),
    GOOGLE(
        key = "google",
        displayName = "Google Search",
        category = "Search",
        protectionSummary = "Search query intercept + Forced SafeSearch",
        packages = listOf("com.google.android.googlequicksearchbox"),
        accentColor = Color(0xFF34A853)
    ),
    FACEBOOK(
        key = "facebook",
        displayName = "Facebook",
        category = "Social",
        protectionSummary = "In-app search + Reels & WebView filter",
        packages = listOf("com.facebook.katana", "com.facebook.lite"),
        accentColor = Color(0xFF1877F2)
    ),
    INSTAGRAM(
        key = "instagram",
        displayName = "Instagram",
        category = "Social",
        protectionSummary = "AI Feed + Explore & Reels guard + Link DNS",
        packages = listOf("com.instagram.android", "com.instagram.lite"),
        accentColor = Color(0xFFE1306C)
    ),
    TIKTOK(
        key = "tiktok",
        displayName = "TikTok",
        category = "Social",
        protectionSummary = "Search bar & hashtag filter + WebView DNS",
        packages = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        accentColor = Color(0xFF25F4EE)
    ),
    YOUTUBE(
        key = "youtube",
        displayName = "YouTube",
        category = "Video",
        protectionSummary = "Search intercept + Restricted DNS layer",
        packages = listOf("com.google.android.youtube"),
        accentColor = Color(0xFFFF0033)
    ),
    SNAPCHAT(
        key = "snapchat",
        displayName = "Snapchat",
        category = "Social",
        protectionSummary = "Spotlight & search guard + WebView DNS",
        packages = listOf("com.snapchat.android"),
        accentColor = Color(0xFFFFD600)
    ),
    OTHER_BROWSERS(
        key = "other_browsers",
        displayName = "Other Browsers",
        category = "Browsers",
        protectionSummary = "Firefox, Brave, Edge, Opera, Samsung, DuckDuckGo, Vivaldi, Kiwi",
        packages = listOf(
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
        ),
        accentColor = Color(0xFF38BDF8)
    ),
    REDDIT(
        key = "reddit",
        displayName = "Reddit",
        category = "Social",
        protectionSummary = "NSFW subreddit search & domain guard",
        packages = listOf("com.reddit.frontpage"),
        accentColor = Color(0xFFFF4500)
    ),
    X_TWITTER(
        key = "x_twitter",
        displayName = "X (Twitter)",
        category = "Social",
        protectionSummary = "Explicit search & media link protection",
        packages = listOf("com.twitter.android"),
        accentColor = Color(0xFF94A3B8)
    ),
    TELEGRAM(
        key = "telegram",
        displayName = "Telegram",
        category = "Messaging",
        protectionSummary = "Channel search & external link filter",
        packages = listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        accentColor = Color(0xFF26A5E4)
    );

    companion object {
        fun fromPackageName(packageName: String): ProtectedPlatform? =
            entries.firstOrNull { packageName in it.packages }

        fun fromKey(key: String): ProtectedPlatform? =
            entries.firstOrNull { it.key == key }
    }
}

enum class DnsProvider(
    val id: String,
    val displayName: String,
    val primaryIp: String,
    val secondaryIp: String,
    val subtitle: String
) {
    CLEANBROWSING_ADULT(
        id = "cleanbrowsing_adult",
        displayName = "CleanBrowsing Adult",
        primaryIp = "185.228.168.10",
        secondaryIp = "185.228.169.11",
        subtitle = "Blocks all adult domains + forces SafeSearch"
    ),
    CLOUDFLARE_FAMILY(
        id = "cloudflare_family",
        displayName = "Cloudflare Family",
        primaryIp = "1.1.1.3",
        secondaryIp = "1.0.0.3",
        subtitle = "Ultra-fast global adult & malware DNS block"
    ),
    ADGUARD_FAMILY(
        id = "adguard_family",
        displayName = "AdGuard Family",
        primaryIp = "94.140.14.15",
        secondaryIp = "94.140.15.16",
        subtitle = "Adult filter + SafeSearch + tracker blocking"
    );

    companion object {
        fun fromId(id: String): DnsProvider =
            entries.firstOrNull { it.id == id } ?: CLEANBROWSING_ADULT
    }
}
