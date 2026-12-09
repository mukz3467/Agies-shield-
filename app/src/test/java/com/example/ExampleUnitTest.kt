package com.example

import com.example.engine.ContentFilterEngine
import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.ContentSignalCategory
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.VisualFrameAnalyzer
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.RecommendationFeedProtector
import com.example.service.DnsPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun contentFilterBlocksPornAndProxiesWithoutFalsePositives() {
        // Explicit pornography domains, mirrors & proxies
        assertTrue(ContentFilterEngine.evaluateDomain("pornhub.com").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("m.xvideos.com").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("videos.xxx").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("croxyproxy.com").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("dns.google").blocked)

        // Explicit English & Roman Urdu/Hindi porn queries
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("hot xxx video").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("gandi video").blocked)
        assertTrue(ContentFilterEngine.isVpnBypassSearch("download super vpn"))
        assertTrue(ContentFilterEngine.isVpnBypassSearch("tor browser"))

        // Safe apps, news, movies & everyday searches MUST NEVER be false-positived
        assertFalse(ContentFilterEngine.evaluateDomain("google.com").blocked)
        assertFalse(ContentFilterEngine.evaluateDomain("youtube.com").blocked)
        assertFalse(ContentFilterEngine.evaluateDomain("whatsapp.com").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("classic guitar tutorial").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("android studio assessment").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("pakistani romantic drama full episode").blocked)
        assertFalse(ContentFilterEngine.evaluateVisibleContentHeader("Top 10 hot summer drinks").blocked)
    }

    @Test
    fun dnsCodecExtractsDomainAndSynthesizesNxDomain() {
        val query = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x01, 'a'.code.toByte(), 0x03, 'x'.code.toByte(), 'x'.code.toByte(), 'x'.code.toByte(), 0x00,
            0x00, 0x01, 0x00, 0x01
        )
        assertEquals("a.xxx", DnsPacketCodec.extractDnsQname(query))
        val nx = DnsPacketCodec.buildNxDomainDnsPayload(query)
        assertEquals(0x83.toByte(), nx[3])
    }

    @Test
    fun permanentShortVideoGuardBlocksReelsShortsExploreSpotlightAndKeepsStoriesSafe() {
        // Blocked 24/7 short-video algorithm feeds
        assertEquals(
            "Instagram Reels",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.android",
                viewIdLower = "com.instagram.android:id/clips_viewer_view_pager",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            "Instagram Explore",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.android",
                viewIdLower = "com.instagram.android:id/explore_recycler_view",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            "YouTube Shorts",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.google.android.youtube",
                viewIdLower = "com.google.android.youtube:id/reel_watch_fragment_root",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            "Facebook Reels",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.facebook.katana",
                viewIdLower = "com.facebook.katana:id/fb_reels_player",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            "Snapchat Spotlight",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.snapchat.android",
                viewIdLower = "com.snapchat.android:id/spotlight_feed_container",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )

        // Instagram Stories ("reel_viewer"), DMs, and normal YouTube videos MUST NOT be blocked
        assertEquals(
            null,
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.android",
                viewIdLower = "com.instagram.android:id/reel_viewer_root",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            null,
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.google.android.youtube",
                viewIdLower = "com.google.android.youtube:id/watch_player",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )

        // YouTube Home Shorts shelf & Facebook Home Reels tray MUST NOT false-trigger
        assertEquals(
            null,
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.google.android.youtube",
                viewIdLower = "com.google.android.youtube:id/reel_recycler",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            null,
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.facebook.katana",
                viewIdLower = "com.facebook.katana:id/fb_reels_tray",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )

        // TikTok suggestive feed captions blocked while clean captions stay allowed
        assertTrue(ContentFilterEngine.evaluateSuggestiveFeedCaption("New dance #hotreels #thirsttrap").blocked)
        assertTrue(ContentFilterEngine.evaluateSuggestiveFeedCaption("Full video link in bio 18+").blocked)
        assertFalse(ContentFilterEngine.evaluateSuggestiveFeedCaption("Street food vlog in Lahore #foodie").blocked)
    }

    @Test
    fun dnsIpv4UdpResponseContainsValidSwappedHeadersAndNonZeroChecksums() {
        val dnsQuery = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x01, 'a'.code.toByte(), 0x03, 'x'.code.toByte(), 'x'.code.toByte(), 'x'.code.toByte(), 0x00,
            0x00, 0x01, 0x00, 0x01
        )
        val udpLen = 8 + dnsQuery.size
        val totalLen = 20 + udpLen
        val reqPacket = ByteArray(totalLen)
        reqPacket[0] = 0x45.toByte()
        reqPacket[2] = (totalLen ushr 8).toByte()
        reqPacket[3] = (totalLen and 0xFF).toByte()
        reqPacket[9] = 17 // UDP
        // srcIp 10.88.0.1 -> dstIp 10.88.0.2
        reqPacket[12] = 10; reqPacket[13] = 88; reqPacket[14] = 0; reqPacket[15] = 1
        reqPacket[16] = 10; reqPacket[17] = 88; reqPacket[18] = 0; reqPacket[19] = 2
        // srcPort 54321 -> dstPort 53
        reqPacket[20] = (54321 ushr 8).toByte(); reqPacket[21] = (54321 and 0xFF).toByte()
        reqPacket[22] = 0; reqPacket[23] = 53
        reqPacket[24] = (udpLen ushr 8).toByte(); reqPacket[25] = (udpLen and 0xFF).toByte()
        System.arraycopy(dnsQuery, 0, reqPacket, 28, dnsQuery.size)

        val parsed = DnsPacketCodec.parseIpv4UdpDns(reqPacket, reqPacket.size)
        assertTrue(parsed != null)
        assertEquals("a.xxx", parsed!!.queryDomain)

        val nx = DnsPacketCodec.buildNxDomainDnsPayload(parsed.dnsPayload)
        val resp = DnsPacketCodec.buildIpv4UdpResponse(parsed, nx)
        // Swapped src IP should be 10.88.0.2 and dst IP 10.88.0.1
        assertEquals(2.toByte(), resp[15])
        assertEquals(1.toByte(), resp[19])
        // Non-zero IPv4 header checksum and UDP checksum
        val ipChecksum = ((resp[10].toInt() and 0xFF) shl 8) or (resp[11].toInt() and 0xFF)
        val udpChecksum = ((resp[26].toInt() and 0xFF) shl 8) or (resp[27].toInt() and 0xFF)
        assertTrue(ipChecksum != 0)
        assertTrue(udpChecksum != 0)
    }

    @Test
    fun dnsIpv6UdpResponseContainsValidSwappedHeadersAndNonZeroChecksum() {
        val dnsQuery = byteArrayOf(
            0x56, 0x78, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x01, 'a'.code.toByte(), 0x03, 'x'.code.toByte(), 'x'.code.toByte(), 'x'.code.toByte(), 0x00,
            0x00, 0x1C, 0x00, 0x01
        )
        val udpLen = 8 + dnsQuery.size
        val totalLen = 40 + udpLen
        val reqPacket = ByteArray(totalLen)
        reqPacket[0] = 0x60.toByte() // IPv6
        reqPacket[4] = (udpLen ushr 8).toByte()
        reqPacket[5] = (udpLen and 0xFF).toByte()
        reqPacket[6] = 17 // Next Header: UDP
        reqPacket[7] = 64 // Hop Limit
        // srcIp fd00:ae61:5::1 (bytes 8..23) -> dstIp fd00:ae61:5::2 (bytes 24..39)
        reqPacket[8] = 0xFD.toByte(); reqPacket[23] = 0x01
        reqPacket[24] = 0xFD.toByte(); reqPacket[39] = 0x02
        // srcPort 51234 -> dstPort 53
        reqPacket[40] = (51234 ushr 8).toByte(); reqPacket[41] = (51234 and 0xFF).toByte()
        reqPacket[42] = 0; reqPacket[43] = 53
        reqPacket[44] = (udpLen ushr 8).toByte(); reqPacket[45] = (udpLen and 0xFF).toByte()
        System.arraycopy(dnsQuery, 0, reqPacket, 48, dnsQuery.size)

        val parsed = DnsPacketCodec.parseDnsPacket(reqPacket, reqPacket.size)
        assertTrue(parsed != null)
        assertEquals(6, parsed!!.ipVersion)
        assertEquals("a.xxx", parsed.queryDomain)

        val nx = DnsPacketCodec.buildNxDomainDnsPayload(parsed.dnsPayload)
        val resp = DnsPacketCodec.buildDnsResponse(parsed, nx)
        assertEquals(totalLen, resp.size)
        assertEquals(0x60.toByte(), resp[0])
        // Swapped src IPv6 ends in 0x02, dst IPv6 ends in 0x01
        assertEquals(0x02.toByte(), resp[23])
        assertEquals(0x01.toByte(), resp[39])
        // Mandatory non-zero RFC 8200 IPv6 UDP checksum
        val udpChecksum = ((resp[46].toInt() and 0xFF) shl 8) or (resp[47].toInt() and 0xFF)
        assertTrue(udpChecksum != 0)
    }

    @Test
    fun bypassObfuscationUrduScriptAndNsfwToggleGuardWorkWithoutFalsePositives() {
        // Clever leetspeak & spaced-out bypass typing MUST be caught
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("p0rn").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("s3x video").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("p o r n").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("x.x.x").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("s-e-x").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("b00bs").blocked)

        // Urdu & Hindi explicit script terms MUST be caught
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("گندی ویڈیو").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("سیکس").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("فحش").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("पॉर्न").blocked)

        // Normal everyday sentences with numbers/short words MUST NEVER false-positive
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("class 10 exam results").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("my ex friend story").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("is example working 2026").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("اردو شاعری").blocked)

        // Reddit, X, Telegram NSFW / Sensitive Media toggles MUST be blocked
        assertTrue(
            ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(
                "com.reddit.frontpage",
                "show nsfw content (i'm over 18)"
            ) != null
        )
        assertTrue(
            ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(
                "com.twitter.android",
                "display media that may contain sensitive content"
            ) != null
        )
        assertTrue(
            ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(
                "org.telegram.messenger",
                "disable filtering for sensitive content"
            ) != null
        )
        assertEquals(
            null,
            ContentFilterEngine.matchNsfwSettingsOrSensitiveContentBypass(
                "com.reddit.frontpage",
                "android development community"
            )
        )
    }

    @Test
    fun blocksPornAndAdultAppInstallsAndLaunchesWhileKeepingNormalAppsSafe() {
        // Adult APK download websites MUST be blocked at DNS level
        assertTrue(ContentFilterEngine.evaluateDomain("nutaku.net").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("pornapks.com").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("f95zone.to").blocked)

        // Porn / 18+ / live-cam / adult game / bypass VPN app installs MUST be blocked
        assertTrue(ContentFilterEngine.evaluateAppStoreOrApkInstall("Do you want to install Pornhub App?").blocked)
        assertTrue(ContentFilterEngine.evaluateAppStoreOrApkInstall("XVideos Player APK").blocked)
        assertTrue(ContentFilterEngine.evaluateAppStoreOrApkInstall("18+ Video Call Live Girls").blocked)
        assertTrue(ContentFilterEngine.evaluateAppStoreOrApkInstall("Nutaku Adult Games").blocked)
        assertTrue(ContentFilterEngine.evaluateAppStoreOrApkInstall("SuperVPN Free Proxy", includeVpnBypass = true).blocked)

        // Pre-installed or sideloaded explicit adult app packages MUST be blocked
        assertTrue(ContentFilterEngine.isAdultOrPornAppPackage("com.pornhub.android"))
        assertTrue(ContentFilterEngine.isAdultOrPornAppPackage("com.chaturbate.live"))
        assertTrue(ContentFilterEngine.isAdultOrPornAppPackage("com.nutaku.store"))

        // Normal everyday app installs & packages MUST NEVER false-positive
        assertFalse(ContentFilterEngine.evaluateAppStoreOrApkInstall("Do you want to install WhatsApp Messenger?").blocked)
        assertFalse(ContentFilterEngine.evaluateAppStoreOrApkInstall("Install Instagram").blocked)
        assertFalse(ContentFilterEngine.evaluateAppStoreOrApkInstall("PUBG Mobile Battlegrounds").blocked)
        assertFalse(ContentFilterEngine.evaluateAppStoreOrApkInstall("Google Classroom").blocked)
        assertFalse(ContentFilterEngine.evaluateAppStoreOrApkInstall("JazzCash Mobile Account").blocked)
        assertFalse(ContentFilterEngine.isAdultOrPornAppPackage("com.whatsapp"))
        assertFalse(ContentFilterEngine.isAdultOrPornAppPackage("com.instagram.android"))
        assertFalse(ContentFilterEngine.isAdultOrPornAppPackage("com.android.chrome"))
    }

    @Test
    fun blocksAiPornNudifyClonersAndChatLinksWithoutTouchingNormalChatsOrNormalAi() {
        // AI porn, NSFW chatbots & nudify sites/queries MUST be blocked
        assertTrue(ContentFilterEngine.evaluateDomain("candy.ai").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("spicychat.ai").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("nudify.online").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("one.one.one.one").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("undress ai free").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("nsfw chatbot").blocked)

        // Normal AI tools MUST NEVER be blocked
        assertFalse(ContentFilterEngine.evaluateDomain("chatgpt.com").blocked)
        assertFalse(ContentFilterEngine.evaluateDomain("gemini.google.com").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("ai homework helper").blocked)

        // Parallel Space / App Cloner packages & store searches MUST be blocked
        assertTrue(ContentFilterEngine.isClonerOrParallelSpacePackage("com.lbe.parallel.intl"))
        assertTrue(ContentFilterEngine.isClonerOrParallelSpacePackage("com.excean.dualspace"))
        assertTrue(ContentFilterEngine.evaluateAppStoreOrApkInstall("Parallel Space Multiple Accounts", includeVpnBypass = true).blocked)
        assertFalse(ContentFilterEngine.isClonerOrParallelSpacePackage("com.whatsapp"))

        // Chat link-only guard blocks porn/proxy/AI-porn links while ignoring normal chat text
        assertTrue(ContentFilterEngine.evaluateChatLinkOnly("Check this https://pornhub.com/video").blocked)
        assertTrue(ContentFilterEngine.evaluateChatLinkOnly("try croxyproxy.com now").blocked)
        assertTrue(ContentFilterEngine.evaluateChatLinkOnly("open candy.ai").blocked)
        assertFalse(ContentFilterEngine.evaluateChatLinkOnly("Assalam o alaikum bhai class 7pm hai").blocked)
        assertFalse(ContentFilterEngine.evaluateChatLinkOnly("Watch lecture https://youtube.com/watch?v=123").blocked)
    }

    @Test
    fun aiClassifierDetectsExplicitEroticDanceSexualizedAdsAndRedirects() {
        // 1. Explicit OCR / caption content -> UNSAFE
        val explicitResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "tiktok",
                ocrText = "Watch free pornhub xxx clip",
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, explicitResult.riskLevel)
        assertEquals(ContentSignalCategory.EXPLICIT_ADULT, explicitResult.primaryCategory)

        // 2. Sexualized dance + suggestive visual label -> UNSAFE
        val danceResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "Late night twerking and pole dance challenge",
                hashtags = listOf("#hotdance", "#thirsttrap"),
                imageLabels = listOf("Dance" to 0.85f),
                isSponsoredOrRecommended = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, danceResult.riskLevel)

        // 3. Sexualized sponsored ad -> UNSAFE
        val adResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "facebook",
                captionText = "Meet lonely girls tonight — 18+ live video chat",
                isSponsoredOrRecommended = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, adResult.riskLevel)
        assertEquals(ContentSignalCategory.SEXUALIZED_AD_RECOMMENDATION, adResult.primaryCategory)

        // 4. Suspicious adult redirect link with promo context -> UNSAFE in strict mode
        val redirectResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "x_twitter",
                captionText = "Exclusive 18+ spicy link in bio",
                urls = listOf("https://linktr.ee/vipmodel"),
                isSponsoredOrRecommended = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, redirectResult.riskLevel)

        // 5. Adult ad network domain -> UNSAFE
        val adultAdDomainResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "other_browsers",
                urls = listOf("https://ads.exoclick.com/banner"),
                strictMode = false
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, adultAdDomainResult.riskLevel)
        assertEquals(ContentSignalCategory.BYPASS_REDIRECT, adultAdDomainResult.primaryCategory)
    }

    @Test
    fun aiClassifierRespectsSafeContextImmunityDespiteSkinExposure() {
        val highSkinFeatures = VisualFrameFeatures(
            skinPixelRatio = 0.68f,
            centralSkinClusterRatio = 0.74f,
            averageLuma = 0.62f,
            frameHash = 123456L
        )

        // Medical / dermatology education with high visible skin MUST remain SAFE
        val medicalResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                captionText = "Dermatology clinic tutorial: treating summer rash and eczema",
                visualFeatures = highSkinFeatures,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, medicalResult.riskLevel)

        // Family / breastfeeding / parenting education with high skin MUST remain SAFE
        val familyResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "facebook",
                captionText = "Pediatric nurse tips for newborn baby care and breastfeeding",
                imageLabels = listOf("Baby" to 0.88f, "Family" to 0.79f),
                visualFeatures = highSkinFeatures,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, familyResult.riskLevel)

        // Olympic swimming competition with swimwear label + high skin MUST remain SAFE
        val sportsResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                captionText = "Olympics 200m swimming competition finals documentary",
                imageLabels = listOf("Swimwear" to 0.75f, "Stadium" to 0.80f),
                visualFeatures = highSkinFeatures,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, sportsResult.riskLevel)

        // Ordinary non-sexual post with skin exposure alone (not sponsored) MUST NOT be UNSAFE
        val skinOnlyNormalResult = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "Morning sunlight portrait",
                visualFeatures = highSkinFeatures,
                isSponsoredOrRecommended = false,
                strictMode = false
            )
        )
        assertEquals(ContentRiskLevel.SAFE, skinOnlyNormalResult.riskLevel)
    }

    @Test
    fun aiClassifierStrictModeTightensCorroboratedSuggestiveThresholdWithoutSponsoredFalsePositives() {
        // Single apparel label + sponsored badge alone MUST ALLOW (no sponsored score boost, no single-label block)
        val singleLabelRecommended = AiClassificationInput(
            platformKey = "instagram",
            captionText = "Suggested for you",
            imageLabels = listOf("Lingerie" to 0.74f),
            isSponsoredOrRecommended = true,
            strictMode = true
        )
        assertEquals(ContentRiskLevel.SAFE, OnDeviceContentClassifier.classify(singleLabelRecommended).riskLevel)

        // Independently corroborated suggestive post (intimate apparel + sexualized caption)
        // Strict mode blocks (UNSAFE), balanced mode conceals (SUSPICIOUS)
        val corroboratedSuggestiveCard = AiClassificationInput(
            platformKey = "instagram",
            captionText = "Watch this lingerie try on",
            imageLabels = listOf("Lingerie" to 0.74f),
            isSponsoredOrRecommended = false,
            strictMode = true
        )
        val strictVerdict = OnDeviceContentClassifier.classify(corroboratedSuggestiveCard)
        val balancedVerdict = OnDeviceContentClassifier.classify(
            corroboratedSuggestiveCard.copy(strictMode = false)
        )

        assertEquals(ContentRiskLevel.UNSAFE, strictVerdict.riskLevel)
        assertEquals(ContentRiskLevel.SUSPICIOUS, balancedVerdict.riskLevel)
    }

    @Test
    fun visualFrameAnalyzerDetectsSkinClustersAndComputesConsistentDHash() {
        val w = 32
        val h = 32

        // Warm human skin tone ARGB (R=224, G=172, B=105)
        val skinPixels = IntArray(w * h) { 0xFFE0AC69.toInt() }
        val skinFeatures = VisualFrameAnalyzer.analyzePixels(skinPixels, w, h)
        assertTrue(skinFeatures.skinPixelRatio > 0.90f)
        assertTrue(skinFeatures.centralSkinClusterRatio > 0.90f)
        assertTrue(skinFeatures.averageLuma > 0.50f)

        // Sky-blue non-skin frame (R=51, G=153, B=255)
        val bluePixels = IntArray(w * h) { 0xFF3399FF.toInt() }
        val blueFeatures = VisualFrameAnalyzer.analyzePixels(bluePixels, w, h)
        assertEquals(0f, blueFeatures.skinPixelRatio, 0.001f)
        assertEquals(0f, blueFeatures.centralSkinClusterRatio, 0.001f)

        // Horizontal left-to-right bright-to-dark gradient vs dark-to-bright gradient
        val gradA = IntArray(w * h) { idx ->
            val x = idx % w
            val v = (255 - (x * 255 / w)).coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val gradB = IntArray(w * h) { idx ->
            val x = idx % w
            val v = (x * 255 / w).coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val hashA1 = VisualFrameAnalyzer.analyzePixels(gradA, w, h).frameHash
        val hashA2 = VisualFrameAnalyzer.analyzePixels(gradA, w, h).frameHash
        val hashB = VisualFrameAnalyzer.analyzePixels(gradB, w, h).frameHash
        assertEquals(hashA1, hashA2)
        assertNotEquals(hashA1, hashB)
    }

    @Test
    fun recommendationFeedProtectorConcealsSuspiciousSkipsUnsafeAndBlocksRepeatExposure() {
        RecommendationFeedProtector.clearCaches()

        // 1. Safe educational card -> ALLOW
        val safeCard = ExtractedFeedCard(
            platformKey = "youtube",
            surfaceType = "feed",
            captionText = "Kotlin Coroutines tutorial for Android developers",
            hashtags = listOf("#android", "#kotlin"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true
        )
        val safeDecision = RecommendationFeedProtector.evaluateFeedCard(safeCard, strictMode = true)
        assertEquals(FeedProtectionAction.ALLOW, safeDecision.action)
        assertFalse(safeDecision.wasPreviouslyBlocked)

        // 2. Corroborated suggestive card in balanced mode -> HIDE_OR_BLUR_OVERLAY, dismissible once
        val suspiciousCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "explore_recommendations",
            captionText = "Watch this lingerie haul try on",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = false
        )
        val corroboratingVisuals = com.example.engine.ai.OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = listOf("Bikini" to 0.75f),
            visualFeatures = VisualFrameFeatures(
                skinPixelRatio = 0.28f,
                centralSkinClusterRatio = 0.38f,
                averageLuma = 0.60f,
                frameHash = 111222L,
                mediaViewportSkinRatio = 0.28f,
                peakGridCellSkinRatio = 0.42f
            )
        )
        // Text-only without visual corroboration must ALLOW
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(
                card = suspiciousCard,
                visualSignals = null,
                strictMode = false,
                nowMs = 10_000L
            ).action
        )

        val suspiciousDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = suspiciousCard,
            visualSignals = corroboratingVisuals,
            strictMode = false,
            nowMs = 10_000L
        )
        assertEquals(FeedProtectionAction.HIDE_OR_BLUR_OVERLAY, suspiciousDecision.action)

        RecommendationFeedProtector.markSuspiciousDismissed(
            signature = suspiciousDecision.classification.contentSignature,
            nowMs = 10_000L
        )
        val afterDismissDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = suspiciousCard,
            visualSignals = corroboratingVisuals,
            strictMode = false,
            nowMs = 15_000L
        )
        assertEquals(FeedProtectionAction.ALLOW, afterDismissDecision.action)

        // 3. Unsafe adult preview card -> BLOCK_AND_SKIP, then repeat exposure immediately caught
        val unsafeCard = ExtractedFeedCard(
            platformKey = "tiktok",
            surfaceType = "for_you_video",
            captionText = "Full uncensored video link in bio #thirsttrap #hotreels",
            hashtags = listOf("#thirsttrap", "#hotreels"),
            urls = listOf("https://linktr.ee/adultvip"),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true
        )
        val firstUnsafeDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = unsafeCard,
            strictMode = true,
            nowMs = 20_000L
        )
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, firstUnsafeDecision.action)
        assertFalse(firstUnsafeDecision.wasPreviouslyBlocked)

        val repeatUnsafeDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = unsafeCard,
            strictMode = false,
            nowMs = 25_000L
        )
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, repeatUnsafeDecision.action)
        assertTrue(repeatUnsafeDecision.wasPreviouslyBlocked)
        assertTrue(RecommendationFeedProtector.getBlockedSignatureCount() >= 1)

        RecommendationFeedProtector.clearCaches()
    }

    @Test
    fun antiUninstallGuardCoversLaunchersInstallersSettingsAndAllowsInitialAdminActivation() {
        // Must cover Settings, stock/OEM package installers, Play Store, AND home screen launchers
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.android.settings"))
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.google.android.packageinstaller"))
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.samsung.android.packageinstaller"))
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.miui.home"))
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.sec.android.app.launcher"))
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.oppo.launcher"))
        assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.bbk.launcher2"))
        assertFalse(ContentFilterEngine.isAntiUninstallSurfacePackage("com.whatsapp"))
        assertFalse(ContentFilterEngine.isAntiUninstallSurfacePackage("com.google.android.youtube"))

        // Home screen uninstall dialog & package installer uninstall MUST be blocked
        assertTrue(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "do you want to uninstall aegis shield? cancel ok",
                packageName = "com.miui.home",
                isDeviceAdminActive = true
            )
        )
        assertTrue(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "aegis shield ok cancel",
                packageName = "com.google.android.packageinstaller",
                isDeviceAdminActive = false
            )
        )
        assertTrue(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "aegis shield deactivate this device admin app",
                packageName = "com.android.settings",
                isDeviceAdminActive = true
            )
        )

        // Initial Device Admin activation screen MUST remain allowed when admin is not yet active
        assertFalse(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "activate this device admin app aegis shield",
                packageName = "com.android.settings",
                isDeviceAdminActive = false
            )
        )

        // Uninstalling a different app MUST NOT trigger Aegis tamper guard
        assertFalse(
            ContentFilterEngine.isAegisUninstallOrTamperText(
                combinedTextLower = "do you want to uninstall candy crush?",
                packageName = "com.google.android.packageinstaller",
                isDeviceAdminActive = true
            )
        )
    }

    @Test
    fun instagramInfluencerCleanNameVideoAndGridDetectionInStrictMode() {
        // 1a. Skin-tone heuristic ALONE (zero explicit text, zero suggestive labels) MUST ALWAYS ALLOW
        val revealingInfluencerVideo = VisualFrameFeatures(
            skinPixelRatio = 0.42f,
            centralSkinClusterRatio = 0.58f,
            averageLuma = 0.60f,
            frameHash = 777001L,
            mediaViewportSkinRatio = 0.52f,
            peakGridCellSkinRatio = 0.72f
        )
        val skinOnlyVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "@maya_vlogs new summer clip",
                visualFeatures = revealingInfluencerVideo,
                isSponsoredOrRecommended = false,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, skinOnlyVerdict.riskLevel)

        // 1b. Normal swimwear + skin WITHOUT sexualized context MUST ALLOW (zero beachwear false positive)
        val beachSwimwearVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "@maya_vlogs summer beach clip",
                imageLabels = listOf("swimwear" to 0.88f),
                visualFeatures = revealingInfluencerVideo,
                isSponsoredOrRecommended = false,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, beachSwimwearVerdict.riskLevel)

        // 1c. High skin exposure CORROBORATED with strict intimate apparel + sexualized framing/context -> UNSAFE
        val corroboratedVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "@maya_vlogs lingerie try on clip",
                imageLabels = listOf("lingerie" to 0.88f, "cleavage" to 0.75f),
                visualFeatures = revealingInfluencerVideo,
                isSponsoredOrRecommended = false,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, corroboratedVerdict.riskLevel)
        assertEquals(com.example.engine.ai.ContentCategory.ADULT_OR_SEXUAL, corroboratedVerdict.category)

        // 2. Profile grid skin heuristic ALONE without sexualized context MUST ALLOW
        val profileGridOneRevealingThumb = VisualFrameFeatures(
            skinPixelRatio = 0.14f,
            centralSkinClusterRatio = 0.12f,
            averageLuma = 0.65f,
            frameHash = 777002L,
            mediaViewportSkinRatio = 0.18f,
            peakGridCellSkinRatio = 0.64f
        )
        val gridVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "@maya_vlogs Posts Reels Tagged",
                visualFeatures = profileGridOneRevealingThumb,
                isSponsoredOrRecommended = false,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, gridVerdict.riskLevel)

        // 3. Provocative emoji cluster + strong adult funnel cue corroborated with revealing visual -> UNSAFE
        val emojiBioVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "New reel 💦🍑 check my spicy page exclusive 18+",
                visualFeatures = revealingInfluencerVideo,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, emojiBioVerdict.riskLevel)

        // 4. Clean influencer post with normal non-revealing visual frame -> SAFE
        val cleanFrame = VisualFrameFeatures(
            skinPixelRatio = 0.08f,
            centralSkinClusterRatio = 0.05f,
            averageLuma = 0.55f,
            frameHash = 777003L,
            mediaViewportSkinRatio = 0.08f,
            peakGridCellSkinRatio = 0.12f
        )
        val cleanVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "@maya_vlogs coffee shop vlog in Islamabad",
                visualFeatures = cleanFrame,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, cleanVerdict.riskLevel)
    }

    @Test
    fun visualFrameAnalyzerPeakGridCellDetectsSingleRevealingThumbnailInProfileGrid() {
        val w = 36
        val h = 36
        // Sky-blue background with warm human skin tone ONLY in top-left media viewport cell (x: 0..11, y: 5..12)
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (x in 0..11 && y in 5..12) {
                0xFFE0AC69.toInt()
            } else {
                0xFF3399FF.toInt()
            }
        }
        val features = VisualFrameAnalyzer.analyzePixels(pixels, w, h)
        assertTrue("Overall skin ratio should stay low (< 0.20)", features.skinPixelRatio < 0.20f)
        assertTrue("Peak 3x3 grid cell skin ratio should catch single revealing thumbnail (> 0.70)", features.peakGridCellSkinRatio > 0.70f)
    }

    @Test
    fun instagramProfileReelsAndLiteBlockedWhileStoriesStayAllowed() {
        assertEquals(
            "Instagram Reels",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.android",
                viewIdLower = "com.instagram.android:id/clips_profile_grid",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            "Instagram Reels",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.android",
                viewIdLower = "com.instagram.android:id/serp_reels_tab",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            "Instagram Reels",
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.lite",
                viewIdLower = "com.instagram.lite:id/clips_viewer",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
        assertEquals(
            null,
            ContentFilterEngine.matchBlockedShortVideoSurface(
                packageName = "com.instagram.android",
                viewIdLower = "com.instagram.android:id/reel_viewer_root",
                contentDescLower = "",
                textLower = "",
                isSelected = false
            )
        )
    }

    @Test
    fun customKeywordBoundaryMatchesLaterStandaloneTokenAndTranssionLauncherCaseInsensitive() {
        val prevSnapshot = ContentFilterEngine.currentSnapshot()
        try {
            ContentFilterEngine.updateSnapshot(
                blockAdultSites = true,
                blockAdultKeywords = true,
                blockAdultTlds = true,
                enforceSafeSearch = true,
                customRules = listOf(
                    com.example.data.local.CustomRuleEntity(
                        id = 1L,
                        pattern = "maya",
                        type = com.example.data.local.RuleTypes.KEYWORD
                    )
                ),
                enabledPlatforms = emptySet(),
                strictLockArmed = false,
                permanentLockArmed = false
            )

            // Previously failed because "ramayana" matched indexOf("maya") first and exited early
            assertTrue(ContentFilterEngine.evaluateSearchOrUrl("ramayana story @maya").blocked)
            assertTrue(ContentFilterEngine.evaluateVisibleContentHeader("ramayana @maya reels").blocked)
            // Substring-only occurrence MUST still NOT false-positive
            assertFalse(ContentFilterEngine.evaluateSearchOrUrl("ramayana history lecture").blocked)
            assertTrue(ContentFilterEngine.isAntiUninstallSurfacePackage("com.transsion.XOSLauncher"))
        } finally {
            ContentFilterEngine.updateSnapshot(
                blockAdultSites = prevSnapshot.blockAdultSites,
                blockAdultKeywords = prevSnapshot.blockAdultKeywords,
                blockAdultTlds = prevSnapshot.blockAdultTlds,
                enforceSafeSearch = prevSnapshot.enforceSafeSearch,
                customRules = emptyList(),
                enabledPlatforms = prevSnapshot.enabledPlatforms,
                strictLockArmed = prevSnapshot.strictLockArmed,
                permanentLockArmed = prevSnapshot.permanentLockArmed,
                aiSocialShieldEnabled = prevSnapshot.aiSocialShieldEnabled,
                strictSocialAiMode = prevSnapshot.strictSocialAiMode,
                onDeviceVisualSamplingEnabled = prevSnapshot.onDeviceVisualSamplingEnabled
            )
        }
    }
}
