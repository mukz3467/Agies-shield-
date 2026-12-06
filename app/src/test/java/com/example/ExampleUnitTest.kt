package com.example

import com.example.engine.ContentFilterEngine
import com.example.service.DnsPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
