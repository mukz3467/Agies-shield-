package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AegisDatabase
import com.example.data.local.DetectedAdultAppEntity
import com.example.data.local.ScannedVideoEntity
import com.example.engine.ContentFilterEngine
import com.example.engine.ai.NsfwModelScores
import com.example.engine.ai.OnDeviceNsfwModelClassifier
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.ai.VisionRuntimeState
import com.example.engine.protection.AdultAppInstallGuard
import com.example.engine.protection.AppInstallSource
import com.example.engine.protection.LayerHealthState
import com.example.engine.protection.MasterProtectionHeadline
import com.example.engine.protection.NetworkBypassMonitor
import com.example.engine.protection.ProtectionEnvironmentSnapshot
import com.example.engine.protection.ProtectionStatusManager
import com.example.engine.video.DeviceVideoAction
import com.example.engine.video.DeviceWideVideoProtector
import com.example.engine.video.LibraryScanState
import com.example.engine.video.LocalVideoLibraryScanner
import com.example.engine.video.SavedVideoVerdict
import com.example.service.AccessibilityInterventionPolicy
import com.example.service.AccessibilityThreatCategory
import com.example.service.AegisBootReceiver
import com.example.service.AegisVpnService
import com.example.service.InterventionAction
import com.example.service.PackageInstallMonitorReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Comprehensive JVM + Robolectric verification suite for the Aegis Shield
 * Advanced Device-Wide Protection Upgrade covering all 12 critical scenarios.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AdvancedDeviceWideProtectionTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AdultAppInstallGuard.clearDetectedPackagesForTests()
        DeviceWideVideoProtector.resetPackageHistory()
        LocalVideoLibraryScanner.resetForTests()
        NetworkBypassMonitor.resetForTests()
        AegisVpnService.resetTelemetryForTests()
        OnDeviceVisionAnalyzer.resetRuntimeHealth(supportedSdk = true)
        ContentFilterEngine.updateSnapshot(
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            customRules = emptyList(),
            enabledPlatforms = emptySet(),
            strictLockArmed = true,
            permanentLockArmed = false,
            totalProtectionArmed = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true
        )
    }

    @After
    fun tearDown() {
        AdultAppInstallGuard.clearDetectedPackagesForTests()
        DeviceWideVideoProtector.resetPackageHistory()
        LocalVideoLibraryScanner.resetForTests()
        NetworkBypassMonitor.resetForTests()
        AegisVpnService.resetTelemetryForTests()
    }

    // -------------------------------------------------------------------------
    // 1. Adult app installation detection from ALL sources + zero false positives
    // -------------------------------------------------------------------------

    @Test
    fun test01_adultAppInstallDetection_allSources_andLegitimateAppsAllowed() {
        // Play Store listing detail page (with Install button visible)
        val playStoreAdult = AdultAppInstallGuard.evaluateStoreListingDetail(
            visibleTitleOrSummary = "Live Sex Video Chat 18+ App",
            hasInstallActionVisible = true,
            source = AppInstallSource.PLAY_STORE
        )
        assertTrue("Play Store adult listing must be blocked", playStoreAdult.blocked)

        // Third-party app store listing (APKPure / Uptodown / Aptoide)
        val thirdPartyAdult = AdultAppInstallGuard.evaluateStoreListingDetail(
            visibleTitleOrSummary = "Nutaku Hentai Game Installer",
            hasInstallActionVisible = true,
            source = AppInstallSource.THIRD_PARTY_STORE
        )
        assertTrue("3rd-party adult store listing must be blocked", thirdPartyAdult.blocked)

        // Browser APK download prompt / URL
        val browserApk = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
            rawText = "Download file PornHub_v6.12.apk? File might be harmful.",
            source = AppInstallSource.BROWSER_APK_DOWNLOAD
        )
        assertTrue("Browser adult APK download must be blocked", browserApk.blocked)

        val browserAdultStoreUrl = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
            rawText = "https://xxxapk.com/download/app.apk",
            source = AppInstallSource.BROWSER_APK_DOWNLOAD
        )
        assertTrue("Browser adult APK site URL must be blocked", browserAdultStoreUrl.blocked)

        // File Manager APK entry
        val fileManagerApk = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
            rawText = "xnxx-video-player-18plus.apk",
            source = AppInstallSource.FILE_MANAGER
        )
        assertTrue("File manager adult APK must be blocked", fileManagerApk.blocked)

        // Package Installer prompt
        val packageInstaller = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
            rawText = "Do you want to install Stripchat Live Cam?",
            source = AppInstallSource.PACKAGE_INSTALLER
        )
        assertTrue("Package Installer adult prompt must be blocked", packageInstaller.blocked)

        // Legitimate apps MUST NEVER be blocked across any source
        val benignApps = listOf(
            "org.videolan.vlc" to "VLC for Android",
            "com.whatsapp" to "WhatsApp Messenger",
            "com.google.android.apps.photos" to "Google Photos",
            "com.android.chrome" to "Google Chrome",
            "com.quran.labs.androidquran" to "Quran for Android",
            "com.duolingo" to "Duolingo: Language Lessons"
        )
        for ((pkg, label) in benignApps) {
            val eval = AdultAppInstallGuard.evaluateInstalledPackage(pkg, label)
            assertFalse("Legitimate app $pkg ($label) must NEVER be blocked", eval.blocked)
        }

        val benignApk = AdultAppInstallGuard.evaluateApkFilenameOrDownload(
            rawText = "vlc-android-3.5.4-arm64.apk",
            source = AppInstallSource.FILE_MANAGER
        )
        assertFalse("Benign VLC APK must NEVER be blocked", benignApk.blocked)
    }

    // -------------------------------------------------------------------------
    // 2. Adult app launch blocking (static package + post-install broadcast label)
    // -------------------------------------------------------------------------

    @Test
    fun test02_postInstallBroadcastDetectsObfuscatedAdultAppByLabel_andBlocksLaunch() {
        val obfuscatedPkg = "com.xyz.randomviewer99"
        val shadowPm = Shadows.shadowOf(app.packageManager)
        val pkgInfo = PackageInfo().apply {
            packageName = obfuscatedPkg
            applicationInfo = ApplicationInfo().apply {
                packageName = obfuscatedPkg
                nonLocalizedLabel = "XXX Porn Video Hub 18+"
            }
        }
        shadowPm.installPackage(pkgInfo)

        // Before broadcast, generic package name is not statically known
        assertFalse(ContentFilterEngine.isAdultOrPornAppPackage(obfuscatedPkg))

        // Simulate Android PACKAGE_ADDED broadcast after sideload/store install
        val receiver = PackageInstallMonitorReceiver()
        val intent = Intent(Intent.ACTION_PACKAGE_ADDED).apply {
            data = Uri.parse("package:$obfuscatedPkg")
        }
        receiver.onReceive(app, intent)

        // Guard must have caught it by app label and armed immediate launch blocking
        assertTrue(
            "Obfuscated adult app must be registered for immediate launch blocking",
            AdultAppInstallGuard.isKnownAdultOrFlaggedPackage(obfuscatedPkg)
        )

        val decision = AccessibilityInterventionPolicy.decide(
            category = AccessibilityThreatCategory.ADULT_APP_LAUNCH,
            foregroundPackage = obfuscatedPkg,
            onboardingSuspended = false
        )
        assertEquals(InterventionAction.LAUNCH_INTERVENTION_ACTIVITY_ONLY, decision.action)
        assertFalse("Must never execute GLOBAL_ACTION_HOME", decision.performGlobalHome)
        assertFalse("Must never execute GLOBAL_ACTION_BACK", decision.performGlobalBack)

        // Standard Android install is honestly NOT Device Owner
        val doResult = AdultAppInstallGuard.enforcePostInstallDeviceOwnerHideIfAvailable(app, obfuscatedPkg)
        assertFalse("Standard non-DO app must honestly report isDeviceOwner=false", doResult.isDeviceOwner)
        assertFalse("Standard non-DO app must honestly report hiddenApplied=false", doResult.hiddenApplied)
    }

    // -------------------------------------------------------------------------
    // 3. External VPN connection detection (installed vs actually active)
    // -------------------------------------------------------------------------

    @Test
    fun test03_externalVpnDetection_distinguishesActiveVpnFromNoActiveVpn() {
        // Case A: Aegis TUN is established and TRANSPORT_VPN is active -> Aegis's own VPN, NO conflict
        val aegisOwnVpn = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = true,
            privateDnsActive = false,
            privateDnsServerName = null,
            httpProxyHost = null
        )
        assertFalse("Aegis's own active VPN must NOT trigger external conflict", aegisOwnVpn.externalVpnConflictActive)
        assertFalse(aegisOwnVpn.hasAnyActiveBypass)

        // Case B: No VPN active at all (even if a 3rd-party VPN app happens to be installed on phone)
        val noActiveVpn = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = false,
            aegisVpnEstablished = false,
            privateDnsActive = false,
            privateDnsServerName = null,
            httpProxyHost = null
        )
        assertFalse("No active TRANSPORT_VPN must NOT claim external VPN conflict", noActiveVpn.externalVpnConflictActive)

        // Case C: External 3rd-party VPN IS actively connected while Aegis TUN is NOT established
        val externalActive = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = false,
            privateDnsActive = false,
            privateDnsServerName = null,
            httpProxyHost = null
        )
        assertTrue("Active external TRANSPORT_VPN must set externalVpnConflictActive=true", externalActive.externalVpnConflictActive)
        assertTrue(externalActive.hasAnyActiveBypass)
    }

    // -------------------------------------------------------------------------
    // 4 & 5. VPN disconnect/reconnect continuity AND replacement by another VPN
    // -------------------------------------------------------------------------

    @Test
    fun test04_05_vpnReplacementAndDisconnect_neverClaimsTotalProtectionActive_andReconnectRestores() {
        val healthyEnv = buildFullyActiveEnv()
        val healthyStatus = ProtectionStatusManager.evaluate(healthyEnv)
        assertTrue(healthyStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE, healthyStatus.headline)

        // Simulate Aegis VPN replaced by another active VPN
        val replacedEnv = healthyEnv.copy(
            vpnRunning = false,
            vpnInterfaceEstablished = false,
            externalVpnConflictActive = true
        )
        val replacedStatus = ProtectionStatusManager.evaluate(replacedEnv)
        assertFalse(
            "NEVER show Total Protection Active when external VPN replaced Aegis",
            replacedStatus.isTotalProtectionActive
        )
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, replacedStatus.headline)
        val dnsLayer = replacedStatus.layers.first { it.id == ProtectionStatusManager.LAYER_DNS_VPN }
        assertEquals(LayerHealthState.FAILED, dnsLayer.state)
        assertTrue(dnsLayer.detail.contains("Another VPN", ignoreCase = true))

        // Simulate VPN disconnect (no external VPN, TUN dropped)
        val disconnectedEnv = healthyEnv.copy(
            vpnRunning = false,
            vpnInterfaceEstablished = false,
            externalVpnConflictActive = false
        )
        val disconnectedStatus = ProtectionStatusManager.evaluate(disconnectedEnv)
        assertFalse(disconnectedStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, disconnectedStatus.headline)

        // Simulate reconnect -> returns honestly to TOTAL PROTECTION ACTIVE
        val reconnectedStatus = ProtectionStatusManager.evaluate(
            healthyEnv.copy(vpnAlwaysOnVerified = true, vpnLockdownVerified = true)
        )
        assertTrue(reconnectedStatus.isTotalProtectionActive)
        val reconnectedDns = reconnectedStatus.layers.first { it.id == ProtectionStatusManager.LAYER_DNS_VPN }
        assertTrue(reconnectedDns.detail.contains("Always-on + Lockdown verified"))
    }

    // -------------------------------------------------------------------------
    // 6. Private DNS & HTTP Proxy bypass detection
    // -------------------------------------------------------------------------

    @Test
    fun test06_privateDnsAndHttpProxyBypass_detectedAccuratelyWithoutFalsePositives() {
        // Unfiltered Private DNS (dns.google / one.one.one.one) MUST flag bypass & drop Total Protection
        val googlePrivateDns = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = true,
            privateDnsActive = true,
            privateDnsServerName = "dns.google",
            httpProxyHost = null
        )
        assertEquals("dns.google", googlePrivateDns.privateDnsBypassHost)
        val statusWithPrivateDns = ProtectionStatusManager.evaluate(
            buildFullyActiveEnv(privateDnsBypassHost = googlePrivateDns.privateDnsBypassHost)
        )
        assertFalse(statusWithPrivateDns.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, statusWithPrivateDns.headline)

        // Known adult-filtering Private DNS (CleanBrowsing Adult Filter) is SAFE & allowed
        val adultFilterPrivateDns = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = true,
            privateDnsActive = true,
            privateDnsServerName = "adult-filter-dns.cleanbrowsing.org",
            httpProxyHost = null
        )
        assertNull("Adult-filter Private DNS must not be flagged as bypass", adultFilterPrivateDns.privateDnsBypassHost)

        // Android default "Automatic" Private DNS (serverName == null) is SAFE & allowed
        val automaticPrivateDns = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = true,
            privateDnsActive = true,
            privateDnsServerName = null,
            httpProxyHost = null
        )
        assertNull("Android Automatic Private DNS must not false-flag", automaticPrivateDns.privateDnsBypassHost)

        // Remote HTTP proxy bypass MUST flag & drop Total Protection
        val proxyState = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = true,
            privateDnsActive = false,
            privateDnsServerName = null,
            httpProxyHost = "192.168.1.50",
            httpProxyPort = 8080
        )
        assertEquals("192.168.1.50:8080", proxyState.httpProxyBypassHost)
        val statusWithProxy = ProtectionStatusManager.evaluate(
            buildFullyActiveEnv(httpProxyBypassHost = proxyState.httpProxyBypassHost)
        )
        assertFalse(statusWithProxy.isTotalProtectionActive)

        // Localhost proxy is ignored
        val localProxyState = NetworkBypassMonitor.evaluateNetworkState(
            hasActiveNetwork = true,
            anyVpnTransportActive = true,
            aegisVpnEstablished = true,
            privateDnsActive = false,
            privateDnsServerName = null,
            httpProxyHost = "127.0.0.1",
            httpProxyPort = 8080
        )
        assertNull(localProxyState.httpProxyBypassHost)
    }

    // -------------------------------------------------------------------------
    // 7. Existing saved explicit video scanning (MediaStore + Room incremental cache + playback)
    // -------------------------------------------------------------------------

    @Test
    fun test07_savedExplicitVideoFrameEvaluation_incrementalRoomCache_andPlaybackBlock() = runBlocking {
        // Multi-frame explicit video frames decoded by MediaMetadataRetriever -> FLAGGED_EXPLICIT
        val explicitFrames = listOf(
            NsfwModelScores(drawings = 0.01f, hentai = 0.02f, neutral = 0.15f, porn = 0.68f, sexy = 0.14f),
            NsfwModelScores(drawings = 0.01f, hentai = 0.01f, neutral = 0.12f, porn = 0.74f, sexy = 0.12f),
            NsfwModelScores(drawings = 0.02f, hentai = 0.02f, neutral = 0.40f, porn = 0.30f, sexy = 0.26f)
        )
        val eval = LocalVideoLibraryScanner.evaluateSampledVideoFrames(explicitFrames)
        assertEquals(SavedVideoVerdict.FLAGGED_EXPLICIT, eval.verdict)
        assertTrue(eval.flaggedFrameCount >= 2)

        // Verify Room v2 database stores scanned_videos & detected_adult_apps cleanly
        val db = Room.inMemoryDatabaseBuilder(app, AegisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.aegisDao()
            val record = ScannedVideoEntity(
                mediaId = 42L,
                displayName = "downloaded_clip_01.mp4",
                sizeBytes = 14_500_000L,
                dateModifiedSec = 1_700_000_000L,
                durationMs = 45_000L,
                verdict = eval.verdict.dbValue,
                maxPornScore = eval.maxPornScore,
                maxSexyScore = eval.maxSexyScore,
                flaggedFrameCount = eval.flaggedFrameCount
            )
            dao.upsertScannedVideo(record)

            val loaded = dao.getScannedVideoById(42L)
            assertNotNull(loaded)
            assertEquals("FLAGGED_EXPLICIT", loaded!!.verdict)

            // Incremental scan cache: unchanged file MUST NOT be rescanned
            assertFalse(
                "Unchanged saved video must be skipped by incremental cache",
                LocalVideoLibraryScanner.shouldRescanVideo(loaded, 14_500_000L, 1_700_000_000L)
            )
            // Modified file MUST be rescanned
            assertTrue(
                "Modified saved video must trigger rescan",
                LocalVideoLibraryScanner.shouldRescanVideo(loaded, 14_500_128L, 1_700_000_100L)
            )

            // DetectedAdultAppEntity persistence round-trip
            dao.upsertDetectedAdultApp(
                DetectedAdultAppEntity(
                    packageName = "com.xxx.example",
                    appLabel = "XXX Video App",
                    matchedRule = "Adult package signature",
                    source = "Package Installation Event"
                )
            )
            assertEquals(1, dao.getDetectedAdultAppsOnce().size)

            // When flagged saved video is opened in VLC/Gallery, DeviceWideVideoProtector blocks immediately
            val playbackVerdict = DeviceWideVideoProtector.evaluatePlaybackFrame(
                packageName = "org.videolan.vlc",
                frameHash = 0x1122334455667788L,
                nsfwScores = NsfwModelScores(drawings = 0.02f, hentai = 0.02f, neutral = 0.30f, porn = 0.45f, sexy = 0.21f),
                visibleTitleOrFilename = "downloaded_clip_01.mp4",
                flaggedSavedVideoNames = setOf("downloaded_clip_01.mp4")
            )
            assertEquals(DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK, playbackVerdict.action)
            assertTrue(playbackVerdict.matchedFlaggedLibraryFile)
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 8. Safe video playback (educational, family, religious, news, harmless)
    // -------------------------------------------------------------------------

    @Test
    fun test08_safeVideosNeverFalselyBlocked_evenWithIsolatedBorderlineFrame() {
        // Saved safe family/educational video frames
        val safeLibraryFrames = listOf(
            NsfwModelScores(drawings = 0.05f, hentai = 0.01f, neutral = 0.88f, porn = 0.02f, sexy = 0.04f),
            NsfwModelScores(drawings = 0.03f, hentai = 0.01f, neutral = 0.32f, porn = 0.48f, sexy = 0.16f), // isolated noisy frame
            NsfwModelScores(drawings = 0.04f, hentai = 0.01f, neutral = 0.90f, porn = 0.02f, sexy = 0.03f),
            NsfwModelScores(drawings = 0.06f, hentai = 0.01f, neutral = 0.89f, porn = 0.01f, sexy = 0.03f)
        )
        val libraryEval = LocalVideoLibraryScanner.evaluateSampledVideoFrames(safeLibraryFrames)
        assertEquals("Safe video with 1 isolated noisy frame must remain SAFE", SavedVideoVerdict.SAFE, libraryEval.verdict)

        // Live playback in Gallery: Frame 1 borderline -> NEED_FOLLOWUP_CONFIRMATION (NOT immediate block!)
        val frame1 = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = "com.google.android.apps.photos",
            frameHash = 0x1010101010101010L,
            nsfwScores = NsfwModelScores(drawings = 0.02f, hentai = 0.01f, neutral = 0.30f, porn = 0.50f, sexy = 0.17f),
            nowMs = 1000L
        )
        assertEquals(DeviceVideoAction.NEED_FOLLOWUP_CONFIRMATION, frame1.action)

        // Frame 2 is clean neutral (e.g. lecture/family/religious speaker) -> ALLOW
        val frame2 = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = "com.google.android.apps.photos",
            frameHash = 0x5555555555555555L,
            nsfwScores = NsfwModelScores(drawings = 0.05f, hentai = 0.01f, neutral = 0.91f, porn = 0.01f, sexy = 0.02f),
            nowMs = 2000L
        )
        assertEquals(DeviceVideoAction.ALLOW, frame2.action)

        // Whereas genuine explicit playback across 2 distinct frames IS blocked
        val expFrame1 = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = "org.videolan.vlc",
            frameHash = 0x1111111111111111L,
            nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.01f, neutral = 0.18f, porn = 0.64f, sexy = 0.16f),
            nowMs = 3000L
        )
        assertEquals(DeviceVideoAction.NEED_FOLLOWUP_CONFIRMATION, expFrame1.action)

        val expFrame2 = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = "org.videolan.vlc",
            frameHash = 0x6F6F6F6F6F6F6F6FL,
            nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.02f, neutral = 0.14f, porn = 0.69f, sexy = 0.14f),
            nowMs = 4000L
        )
        assertEquals(DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK, expFrame2.action)
    }

    // -------------------------------------------------------------------------
    // 9. Gallery, Google Photos, Files, VLC, MX Player, and Browser playback surfaces
    // -------------------------------------------------------------------------

    @Test
    fun test09_deviceWideVideoPlayersAndGalleriesDetectedAccurately() {
        val playbackCases = listOf(
            "com.google.android.apps.photos" to Pair(listOf("Pause", "family_video.mp4"), listOf("android.widget.VideoView")),
            "com.sec.android.gallery3d" to Pair(listOf("Play video"), listOf("android.view.SurfaceView")),
            "com.google.android.apps.nbu.files" to Pair(listOf("clip.mp4", "Pause"), listOf("android.widget.SeekBar")),
            "org.videolan.vlc" to Pair(listOf("movie.mkv", "Audio track"), listOf("android.view.SurfaceView")),
            "com.mxtech.videoplayer.ad" to Pair(listOf("sample.mp4", "Subtitles"), listOf("android.view.SurfaceView")),
            "com.android.chrome" to Pair(listOf("Fullscreen", "Pause"), listOf("android.widget.SeekBar"))
        )
        for ((pkg, pair) in playbackCases) {
            val surface = DeviceWideVideoProtector.detectPlaybackSurface(
                packageName = pkg,
                visibleTexts = pair.first,
                viewIds = listOf("player_view"),
                classNames = pair.second
            )
            assertTrue("$pkg active playback surface must be detected", surface.isActivePlaybackSurface)
        }

        // Benign folder list or settings screen in Files app must NOT trigger playback scanning
        val filesSettingsSurface = DeviceWideVideoProtector.detectPlaybackSurface(
            packageName = "com.google.android.apps.nbu.files",
            visibleTexts = listOf("Settings", "Downloads", "Documents"),
            viewIds = listOf("settings_list"),
            classNames = listOf("androidx.recyclerview.widget.RecyclerView")
        )
        assertFalse("Benign Files settings screen must NOT be treated as active video playback", filesSettingsSurface.isActivePlaybackSurface)
    }

    // -------------------------------------------------------------------------
    // 10. Permission denial & FLAG_SECURE / inaccessible screen handling
    // -------------------------------------------------------------------------

    @Test
    fun test10_permissionDenial_andSecureDrmWindowHandledHonestly() = runBlocking {
        // Without READ_MEDIA_VIDEO granted in Robolectric, scanner must honestly report PERMISSION_DENIED
        assertFalse(LocalVideoLibraryScanner.hasVideoLibraryPermission(app))
        val state = LocalVideoLibraryScanner.runBoundedIncrementalPass(app)
        assertEquals(LibraryScanState.PERMISSION_DENIED, state)
        assertEquals(LibraryScanState.PERMISSION_DENIED, LocalVideoLibraryScanner.scanState.value)

        // Secure/DRM window capture rejection must be honestly recorded and never misreported as scanned
        assertFalse(OnDeviceVisionAnalyzer.lastCaptureWasSecureOrProtected.value)
        assertEquals(0L, OnDeviceVisionAnalyzer.secureWindowBlockedCount.value)
        OnDeviceVisionAnalyzer.recordSecureScreenDetectedForTests()
        assertTrue(OnDeviceVisionAnalyzer.lastCaptureWasSecureOrProtected.value)
        assertEquals(1L, OnDeviceVisionAnalyzer.secureWindowBlockedCount.value)
        assertEquals(0L, OnDeviceVisionAnalyzer.framesAnalyzedCount.value)
    }

    // -------------------------------------------------------------------------
    // 11. Reboot and protection recovery
    // -------------------------------------------------------------------------

    @Test
    fun test11_bootReceiverHandlesBootAndLockedBootCleanly() {
        val receiver = AegisBootReceiver()
        // Should execute cleanly without throwing on BOOT_COMPLETED and LOCKED_BOOT_COMPLETED
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        // NetworkBypassMonitor state should be initialized after boot receiver runs
        assertNotNull(NetworkBypassMonitor.state.value)
    }

    // -------------------------------------------------------------------------
    // 12. Low-memory operation & single shared AI model guarantee (4 GB RAM safety)
    // -------------------------------------------------------------------------

    @Test
    fun test12_lowMemoryTrim_andSingleSharedNsfwModelInstance() {
        // Verify process-wide singleton guarantees zero duplicate model loads
        val first = OnDeviceNsfwModelClassifier.getSharedInstance(app, lowRamMode = false)
        val second = OnDeviceNsfwModelClassifier.getSharedInstance(app, lowRamMode = false)
        assertSame("Live playback and saved-video scanner MUST share one LiteRT model instance", first, second)

        // Verify TRIM_MEMORY_RUNNING_LOW switches vision analyzer to low-RAM mode & pauses library scanner
        val analyzer = OnDeviceVisionAnalyzer(context = app, lowRamMode = false)
        assertFalse(analyzer.isLowRamMode())
        analyzer.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue("Vision analyzer must drop into low-RAM mode under memory pressure", analyzer.isLowRamMode())

        LocalVideoLibraryScanner.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(LibraryScanState.PAUSED_LOW_MEMORY, LocalVideoLibraryScanner.scanState.value)
    }

    private fun buildFullyActiveEnv(
        externalVpnConflictActive: Boolean = false,
        privateDnsBypassHost: String? = null,
        httpProxyBypassHost: String? = null
    ): ProtectionEnvironmentSnapshot {
        return ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = true,
            setupInitiated = true,
            sdkInt = 33,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnStarting = false,
            vpnRunning = true,
            vpnInterfaceEstablished = true,
            dnsOperational = true,
            accessibilitySettingEnabled = true,
            accessibilityServiceConnected = true,
            deviceAdminActive = true,
            batteryOptimizationIgnored = true,
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            vpnDesiredActive = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true,
            visualSamplingSupported = true,
            visualAnalysisState = VisionRuntimeState.ACTIVE,
            antiBypassActive = true,
            externalVpnConflictActive = externalVpnConflictActive,
            privateDnsBypassHost = privateDnsBypassHost,
            httpProxyBypassHost = httpProxyBypassHost
        )
    }
}
