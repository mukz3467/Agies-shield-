package com.example

import com.example.engine.diagnostics.AegisLiveDiagnostics
import com.example.engine.protection.PlatformAlgorithmChecklist
import com.example.engine.social.ShortFormFeedBlocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ShortFormFeedBlockerAndDiagnosticsTest {

    @Before
    fun setUp() {
        AegisLiveDiagnostics.clear()
    }

    @Test
    fun instagramReelsAndExploreAreBlocked_whileDirectMessagesStayOpen() {
        val reelsMatch = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_INSTAGRAM,
            viewIds = listOf("com.instagram.android:id/clips_viewer_view_pager"),
            textsAndDescs = listOf("reels", "original audio"),
            selectedTabLabels = listOf("reels")
        )
        assertTrue(reelsMatch.blocked)
        assertEquals("Instagram Reels", reelsMatch.surfaceLabel)

        val exploreMatch = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_INSTAGRAM,
            viewIds = listOf("com.instagram.android:id/explore_grid_container"),
            textsAndDescs = listOf("search"),
            selectedTabLabels = listOf("search and explore")
        )
        assertTrue(exploreMatch.blocked)
        assertEquals("Instagram Explore", exploreMatch.surfaceLabel)

        val dmSafe = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_INSTAGRAM,
            viewIds = listOf("com.instagram.android:id/direct_thread_content", "com.instagram.android:id/row_thread_composer_edittext"),
            textsAndDescs = listOf("message...", "reels"),
            selectedTabLabels = emptyList()
        )
        assertFalse(dmSafe.blocked)
    }

    @Test
    fun youtubeShortsIsBlocked_whileNormalLongFormVideoPlaysNormally() {
        val shortsMatch = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_YOUTUBE,
            viewIds = listOf("com.google.android.youtube:id/reel_watch_fragment_root"),
            textsAndDescs = listOf("shorts", "remix this short"),
            selectedTabLabels = listOf("shorts")
        )
        assertTrue(shortsMatch.blocked)
        assertEquals("YouTube Shorts", shortsMatch.surfaceLabel)

        val normalVideo = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_YOUTUBE,
            viewIds = listOf("com.google.android.youtube:id/watch_player", "com.google.android.youtube:id/player_view"),
            textsAndDescs = listOf("kotlin tutorial for beginners", "subscribe"),
            selectedTabLabels = listOf("home")
        )
        assertFalse(normalVideo.blocked)
    }

    @Test
    fun facebookReelsBlocked_andTikTokSettingsStayAccessibleForAlgorithmReset() {
        val fbReels = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_FACEBOOK,
            viewIds = listOf("com.facebook.katana:id/fb_shorts_viewer"),
            textsAndDescs = listOf("reels", "add a comment"),
            selectedTabLabels = listOf("reels")
        )
        assertTrue(fbReels.blocked)

        val tiktokFyp = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_TIKTOK_GLOBAL,
            viewIds = listOf("com.zhiliaoapp.musically:id/feed_pager"),
            textsAndDescs = listOf("for you", "following"),
            selectedTabLabels = listOf("for you")
        )
        assertTrue(tiktokFyp.blocked)

        val tiktokSettings = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_TIKTOK_GLOBAL,
            viewIds = listOf("com.zhiliaoapp.musically:id/settings_list"),
            textsAndDescs = listOf("content preferences", "refresh your for you feed", "restricted mode"),
            selectedTabLabels = emptyList()
        )
        assertFalse(tiktokSettings.blocked)
    }

    @Test
    fun snapchatSpotlightBlocked_andTypingNeverInterrupted() {
        val spotlight = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_SNAPCHAT,
            viewIds = listOf("com.snapchat.android:id/spotlight_feed"),
            textsAndDescs = listOf("spotlight", "trending"),
            selectedTabLabels = listOf("spotlight")
        )
        assertTrue(spotlight.blocked)

        val typingInInstagram = ShortFormFeedBlocker.evaluateSignals(
            packageName = ShortFormFeedBlocker.PKG_INSTAGRAM,
            viewIds = listOf("com.instagram.android:id/explore_grid_container"),
            textsAndDescs = listOf("search"),
            selectedTabLabels = listOf("search and explore"),
            hasEditableFocus = true
        )
        assertFalse(typingInInstagram.blocked)
    }

    @Test
    fun liveDiagnosticsLogsDeduplicatesAndExportsCleanly() {
        AegisLiveDiagnostics.log("VPN", "Local DNS Firewall active", nowMs = 1_000L)
        // Duplicate within 2s is ignored
        AegisLiveDiagnostics.log("VPN", "Local DNS Firewall active", nowMs = 1_500L)
        AegisLiveDiagnostics.log("DNS", "Blocked domain: example-adult.xxx", nowMs = 2_000L)

        val entries = AegisLiveDiagnostics.entries.value
        assertEquals(2, entries.size)
        assertTrue(AegisLiveDiagnostics.formatExportText().contains("Blocked domain: example-adult.xxx"))
        assertTrue(PlatformAlgorithmChecklist.PRIVATE_DNS_CLEANBROWSING_ADULT.contains("cleanbrowsing.org"))
        assertTrue(PlatformAlgorithmChecklist.PLATFORM_GUIDES.size >= 4)
    }
}
