package com.example.engine.protection

/**
 * Guided checklists for genuine OS-level Private DNS (stops Chrome DoH & mobile ISP port-53 bypass)
 * and official platform-side "Less Sensitive / Restricted Mode / Reset Suggested Content" settings.
 *
 * Honest capability boundary: Third-party Android apps cannot directly modify remote social-media
 * recommendation algorithms, so guiding the owner directly to each app's native algorithm-reset
 * controls is the only reliable way to clean server-side feeds permanently.
 */
data class PlatformAlgorithmGuide(
    val id: String,
    val platformName: String,
    val packageName: String,
    val stepsSummary: String
)

object PlatformAlgorithmChecklist {

    const val PRIVATE_DNS_CLEANBROWSING_ADULT = "adult-filter-dns.cleanbrowsing.org"
    const val PRIVATE_DNS_ADGUARD_FAMILY = "family.adguard-dns.com"

    val PLATFORM_GUIDES: List<PlatformAlgorithmGuide> = listOf(
        PlatformAlgorithmGuide(
            id = "instagram",
            platformName = "Instagram",
            packageName = "com.instagram.android",
            stepsSummary = "Settings → Content preferences → Sensitive content → Less, then tap Reset suggested content"
        ),
        PlatformAlgorithmGuide(
            id = "youtube",
            platformName = "YouTube",
            packageName = "com.google.android.youtube",
            stepsSummary = "Settings → General → turn ON Restricted Mode"
        ),
        PlatformAlgorithmGuide(
            id = "facebook",
            platformName = "Facebook",
            packageName = "com.facebook.katana",
            stepsSummary = "Settings → Content preferences → Sensitive content → Reduce (More)"
        ),
        PlatformAlgorithmGuide(
            id = "tiktok",
            platformName = "TikTok",
            packageName = "com.zhiliaoapp.musically",
            stepsSummary = "Settings → Content preferences → Refresh your For You feed + turn ON Restricted Mode"
        )
    )
}
