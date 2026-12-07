package com.example.engine.social

/**
 * Official sensitive-content restriction settings guide for supported social media platforms.
 *
 * Transparency Policy:
 * Aegis Shield CANNOT directly modify or control the private server-side recommendation
 * algorithms of Instagram, TikTok, Facebook, YouTube, Snapchat, Reddit, or X.
 * Instead, Aegis Shield combines:
 * 1) On-device AI classification + Accessibility feed filtering of visible content
 * 2) Local VPN DNS firewall + Anti-Bypass domain blocking
 * 3) Direct guidance to enable each platform's strictest official sensitive-content settings
 */
data class PlatformSafetySettingItem(
    val platformName: String,
    val packageNames: List<String>,
    val supportedSurfaces: String,
    val officialSettingName: String,
    val officialSteps: String
)

object PlatformSafetySettingsGuide {

    const val HONESTY_DISCLOSURE =
        "Aegis Shield analyzes only visible on-device content via Android Accessibility, on-device ML Kit OCR/vision, and local DNS filtering. It cannot modify private server-side recommendation algorithms of third-party apps, and no automated filter guarantees 100% accuracy. Enable each platform's official strictest controls below for strongest combined protection."

    val PLATFORMS: List<PlatformSafetySettingItem> = listOf(
        PlatformSafetySettingItem(
            platformName = "Instagram",
            packageNames = listOf("com.instagram.android", "com.instagram.lite"),
            supportedSurfaces = "Feed, Reels, Explore recommendations, search bar & bio links",
            officialSettingName = "Sensitive Content Control → Less",
            officialSteps = "Profile → Menu (☰) → Content preferences → Sensitive content → select \"Less\"."
        ),
        PlatformSafetySettingItem(
            platformName = "TikTok",
            packageNames = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            supportedSurfaces = "For You video feed, search, captions, hashtags & visual frames",
            officialSettingName = "Restricted Mode + Refresh For You Feed",
            officialSteps = "Profile → Menu (☰) → Settings and privacy → Content preferences → turn ON \"Restricted Mode\" and tap \"Refresh your For You feed\"."
        ),
        PlatformSafetySettingItem(
            platformName = "YouTube",
            packageNames = listOf("com.google.android.youtube"),
            supportedSurfaces = "Home recommendations, Shorts, video previews, search & captions",
            officialSettingName = "Restricted Mode (Strict)",
            officialSteps = "Profile → Settings → General → turn ON \"Restricted Mode\"."
        ),
        PlatformSafetySettingItem(
            platformName = "Facebook",
            packageNames = listOf("com.facebook.katana", "com.facebook.lite"),
            supportedSurfaces = "News Feed, Reels, suggested posts, sponsored ads & in-app links",
            officialSettingName = "Reduce Sensitive Content → Reduce more",
            officialSteps = "Menu (☰) → Settings & privacy → Settings → News Feed → Reduce → Sensitive content → \"Reduce more\"."
        ),
        PlatformSafetySettingItem(
            platformName = "Snapchat",
            packageNames = listOf("com.snapchat.android"),
            supportedSurfaces = "Spotlight, Discover cards, captions & search",
            officialSettingName = "Hide Sensitive Content",
            officialSteps = "Profile → Settings (⚙) → Privacy Controls / Content Controls → restrict sensitive Discover & Spotlight content."
        ),
        PlatformSafetySettingItem(
            platformName = "Reddit",
            packageNames = listOf("com.reddit.frontpage"),
            supportedSurfaces = "Home/Popular feed, recommended posts, links & search",
            officialSettingName = "Show Mature Content (18+) → OFF",
            officialSteps = "Profile → Settings → turn OFF \"Show mature content (I'm over 18)\" and turn ON \"Blur mature images\"."
        ),
        PlatformSafetySettingItem(
            platformName = "X (Twitter)",
            packageNames = listOf("com.twitter.android"),
            supportedSurfaces = "For You timeline, search, video cards & redirect links",
            officialSettingName = "Hide Sensitive Content",
            officialSteps = "Settings and privacy → Privacy and safety → Content you see → turn OFF \"Display media that may contain sensitive content\" and turn ON \"Hide sensitive content\" in Search settings."
        )
    )
}
