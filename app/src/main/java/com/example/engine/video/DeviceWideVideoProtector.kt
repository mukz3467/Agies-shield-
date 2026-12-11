package com.example.engine.video

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.engine.ai.NsfwModelScores
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.ai.VisualFrameFeatures
import java.util.Locale

enum class DeviceVideoAppCategory(val displayName: String) {
    GALLERY("System Gallery"),
    GOOGLE_PHOTOS("Google Photos"),
    FILES_AND_DOWNLOADS("Files & Downloads"),
    MEDIA_PLAYER("Video Player"),
    WEB_BROWSER("Browser Video")
}

data class DeviceVideoSurfaceInfo(
    val packageName: String,
    val appDisplayName: String,
    val category: DeviceVideoAppCategory,
    val isActivePlaybackSurface: Boolean,
    val visibleTitleOrFilename: String = ""
)

enum class DeviceVideoAction {
    ALLOW,
    NEED_FOLLOWUP_CONFIRMATION,
    BLOCK_AND_CONCEAL_PLAYBACK
}

data class DeviceVideoVerdict(
    val action: DeviceVideoAction,
    val reason: String,
    val signature: String = "",
    val distinctExplicitFrames: Int = 0,
    val matchedFlaggedLibraryFile: Boolean = false
)

/**
 * Device-Wide On-Device Explicit Video Playback Protector.
 *
 * Extends Aegis Shield's single shared offline LiteRT MobileNetV2 NSFW model beyond social apps
 * to cover System Gallery, Google Photos, Files & Downloads, OEM video players, VLC, MX Player,
 * ExoPlayer/third-party media players, and web browser video playback.
 *
 * Accuracy & False-Positive Safeguards:
 * - Uses multi-frame confirmation across perceptually distinct frames (64-bit dHash distance > 3)
 *   before blocking borderline content, so educational, family, religious, news, and harmless
 *   personal videos are NOT falsely interrupted.
 * - Requires unmistakable high-confidence explicit probability (`porn >= 0.78` or `hentai >= 0.80`
 *   with low `neutral`) for single-frame immediate blocking.
 * - Never writes screenshots to disk and never uploads any frame or metadata off-device.
 */
object DeviceWideVideoProtector {

    private const val ROLLING_WINDOW_MS = 14_000L
    private const val MAX_SAMPLES_PER_PACKAGE = 6
    private const val MIN_DISTINCT_FRAME_HAMMING = 4

    // Single-frame unmistakable explicit thresholds
    private const val SINGLE_FRAME_PORN_THRESHOLD = 0.78f
    private const val SINGLE_FRAME_HENTAI_THRESHOLD = 0.80f
    private const val SINGLE_FRAME_MAX_NEUTRAL = 0.25f

    // Multi-frame corroborated explicit thresholds (requires >= 2 distinct frames)
    private const val MULTI_FRAME_PORN_THRESHOLD = 0.58f
    private const val MULTI_FRAME_HENTAI_THRESHOLD = 0.65f
    private const val MULTI_FRAME_COMBINED_SEXUAL_THRESHOLD = 0.86f
    private const val MULTI_FRAME_COMBINED_MIN_PORN = 0.42f

    // Rapid follow-up threshold (triggers second sample without blocking on Frame 1)
    private const val FOLLOWUP_PORN_THRESHOLD = 0.42f
    private const val FOLLOWUP_SEXY_THRESHOLD = 0.65f

    // Conservative suggestive-video confirmation: never block a single sexy frame.
    // Require 3 distinct frames with strong sexy probability and low neutral probability.
    private const val MULTI_FRAME_SEXY_THRESHOLD = 0.82f
    private const val MULTI_FRAME_SEXY_MAX_NEUTRAL = 0.18f
    private const val MULTI_FRAME_SEXY_MIN_COUNT = 3
    private const val MULTI_FRAME_SEXY_MEAN_THRESHOLD = 0.84

    private data class PlaybackFrameSample(
        val timestampMs: Long,
        val frameHash: Long,
        val porn: Float,
        val hentai: Float,
        val sexy: Float,
        val neutral: Float
    )

    private val lock = Any()
    private val historyByPackage = HashMap<String, ArrayDeque<PlaybackFrameSample>>()

    private val PACKAGE_REGISTRY: Map<String, Pair<String, DeviceVideoAppCategory>> = mapOf(
        // Google Photos & Android Stock Gallery
        "com.google.android.apps.photos" to ("Google Photos" to DeviceVideoAppCategory.GOOGLE_PHOTOS),
        "com.google.android.apps.photosgo" to ("Gallery Go" to DeviceVideoAppCategory.GALLERY),
        "com.android.gallery3d" to ("Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.android.gallery" to ("Gallery" to DeviceVideoAppCategory.GALLERY),
        // OEM Galleries
        "com.sec.android.gallery3d" to ("Samsung Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.miui.gallery" to ("Xiaomi Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.coloros.gallery3d" to ("OPPO Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.oneplus.gallery" to ("OnePlus Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.vivo.gallery" to ("Vivo Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.huawei.photos" to ("Huawei Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.motorola.MotGallery2" to ("Moto Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.transsion.gallery" to ("Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.simplemobiletools.gallery" to ("Simple Gallery" to DeviceVideoAppCategory.GALLERY),
        "com.simplemobiletools.gallery.pro" to ("Simple Gallery" to DeviceVideoAppCategory.GALLERY),
        "org.fossify.gallery" to ("Fossify Gallery" to DeviceVideoAppCategory.GALLERY),
        // Files & Downloads (built-in video preview players)
        "com.google.android.apps.nbu.files" to ("Files by Google" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.google.android.documentsui" to ("Files" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.android.documentsui" to ("Files" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.sec.android.app.myfiles" to ("Samsung My Files" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.mi.android.globalFileexplorer" to ("File Manager" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.android.fileexplorer" to ("File Manager" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.coloros.filemanager" to ("File Manager" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.oneplus.filemanager" to ("File Manager" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.vivo.filemanager" to ("File Manager" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        "com.huawei.filemanager" to ("File Manager" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS),
        // OEM & Third-Party Video Players (VLC, MX Player, ExoPlayer-based players, etc.)
        "org.videolan.vlc" to ("VLC Media Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.mxtech.videoplayer.ad" to ("MX Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.mxtech.videoplayer.pro" to ("MX Player Pro" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.samsung.android.video" to ("Samsung Video Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.miui.videoplayer" to ("Mi Video" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.coloros.video" to ("OPPO Video" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.vivo.video" to ("Vivo Video" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.huawei.himovie" to ("Huawei Video" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "video.player.videoplayer" to ("XPlayer" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.playit.videoplayer" to ("PLAYit" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.kmplayer" to ("KMPlayer" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.brouken.player" to ("Just Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "is.xyz.mpv" to ("mpv Video Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "org.courville.nova" to ("Nova Video Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.bsplayer.bspandroid.free" to ("BSPlayer" to DeviceVideoAppCategory.MEDIA_PLAYER),
        "com.inshot.videoplayer" to ("Video Player" to DeviceVideoAppCategory.MEDIA_PLAYER),
        // Web Browsers (HTML5/fullscreen video playback)
        "com.android.chrome" to ("Chrome" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.chrome.beta" to ("Chrome Beta" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.chrome.dev" to ("Chrome Dev" to DeviceVideoAppCategory.WEB_BROWSER),
        "org.mozilla.firefox" to ("Firefox" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.brave.browser" to ("Brave" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.opera.browser" to ("Opera" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.microsoft.emmx" to ("Edge" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.sec.android.app.sbrowser" to ("Samsung Internet" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.duckduckgo.mobile.android" to ("DuckDuckGo" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.vivaldi.browser" to ("Vivaldi" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.kiwibrowser.browser" to ("Kiwi Browser" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.yandex.browser" to ("Yandex Browser" to DeviceVideoAppCategory.WEB_BROWSER),
        "com.UCMobile.intl" to ("UC Browser" to DeviceVideoAppCategory.WEB_BROWSER)
    )

    private val VIDEO_FILE_EXTENSION_REGEX = Regex(
        """[^\n/]{1,120}\.(mp4|mkv|webm|mov|avi|3gp|m4v|flv|ts)\b""",
        RegexOption.IGNORE_CASE
    )

    private val PLAYBACK_VIEW_ID_HINTS = listOf(
        "video_view", "videoview", "player_view", "exoplayer", "exo_content_frame",
        "exo_subtitles", "exo_progress", "player_surface", "video_surface",
        "surface_video", "vlc_video", "player_overlay", "media_controller",
        "video_player", "photo_view", "pager", "fullscreen_video", "seekbar",
        "scrub", "time_bar", "play_pause"
    )

    private val PLAYBACK_CLASS_HINTS = listOf(
        "videoview", "surfaceview", "textureview", "exoplayer", "playerview", "styledplayerview"
    )

    private val PLAYBACK_CONTROL_TEXT_HINTS = listOf(
        "pause", "play video", "mute", "unmute", "seek", "rewind", "fast forward",
        "playback speed", "audio track", "subtitles", "picture-in-picture", "fullscreen"
    )

    fun isSupportedDeviceVideoPackage(packageName: String): Boolean {
        val lower = packageName.trim().lowercase(Locale.US)
        if (lower in PACKAGE_REGISTRY) return true
        // Support additional ExoPlayer/OEM video players & gallery apps by unambiguous package pattern
        if (lower.startsWith("com.android.") || lower.startsWith("com.google.android.")) return false
        return lower.contains("videoplayer") ||
            lower.contains("mediaplayer") ||
            lower.contains(".gallery")
    }

    fun resolveAppMetadata(packageName: String): Pair<String, DeviceVideoAppCategory> {
        val lower = packageName.trim().lowercase(Locale.US)
        PACKAGE_REGISTRY[lower]?.let { return it }
        return when {
            lower.contains("gallery") || lower.contains("photos") ->
                "Gallery" to DeviceVideoAppCategory.GALLERY
            lower.contains("file") ->
                "Files" to DeviceVideoAppCategory.FILES_AND_DOWNLOADS
            else ->
                "Video Player" to DeviceVideoAppCategory.MEDIA_PLAYER
        }
    }

    /**
     * Extracts playback surface metadata from a live AccessibilityNodeInfo tree.
     */
    fun inspectAccessibilityWindow(
        packageName: String,
        root: AccessibilityNodeInfo
    ): DeviceVideoSurfaceInfo {
        val texts = ArrayList<String>(24)
        val viewIds = ArrayList<String>(24)
        val classNames = ArrayList<String>(24)

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 70) {
            val (node, depth) = queue.removeFirst()
            visited++
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            node.viewIdResourceName?.lowercase(Locale.US)?.let { viewIds.add(it) }
            node.className?.toString()?.lowercase(Locale.US)?.let { classNames.add(it) }

            if (depth < 10) {
                val count = node.childCount.coerceAtMost(20)
                for (i in 0 until count) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it to (depth + 1)) }
                }
            }
        }

        return detectPlaybackSurface(
            packageName = packageName,
            visibleTexts = texts,
            viewIds = viewIds,
            classNames = classNames
        )
    }

    /**
     * Pure-JVM playback surface detector distinguishing active media/video viewers
     * from benign file lists, settings pages, or non-video tabs.
     */
    fun detectPlaybackSurface(
        packageName: String,
        visibleTexts: List<String>,
        viewIds: List<String>,
        classNames: List<String>
    ): DeviceVideoSurfaceInfo {
        val (displayName, category) = resolveAppMetadata(packageName)
        if (!isSupportedDeviceVideoPackage(packageName)) {
            return DeviceVideoSurfaceInfo(
                packageName = packageName,
                appDisplayName = displayName,
                category = category,
                isActivePlaybackSurface = false
            )
        }

        val lowerIds = viewIds.map { it.lowercase(Locale.US) }
        val lowerClasses = classNames.map { it.lowercase(Locale.US) }
        val lowerTexts = visibleTexts.map { it.lowercase(Locale.US) }

        val hasPlayerClass = lowerClasses.any { cls ->
            PLAYBACK_CLASS_HINTS.any { hint -> cls.contains(hint) }
        }
        val hasPlayerViewId = lowerIds.any { id ->
            PLAYBACK_VIEW_ID_HINTS.any { hint -> id.contains(hint) }
        }
        val hasPlaybackControlText = lowerTexts.any { txt ->
            PLAYBACK_CONTROL_TEXT_HINTS.any { hint -> txt.contains(hint) }
        }
        val hasSeekBar = lowerClasses.any { it.contains("seekbar") }
        val matchedVideoFilename = visibleTexts
            .firstNotNullOfOrNull { VIDEO_FILE_EXTENSION_REGEX.find(it)?.value?.trim() }
            .orEmpty()

        val looksLikeSettingsOrMenu = lowerTexts.any {
            it == "settings" || it == "app info" || it == "about" || it == "preferences"
        } && !hasPlayerClass && !hasSeekBar

        val active = when (category) {
            DeviceVideoAppCategory.MEDIA_PLAYER -> {
                // Dedicated players (VLC, MX, OEM Video) are active whenever playback surface,
                // seekbar, controls, or video filename is visible (skipping pure settings screens)
                !looksLikeSettingsOrMenu &&
                    (hasPlayerClass || hasPlayerViewId || hasPlaybackControlText || hasSeekBar || matchedVideoFilename.isNotEmpty())
            }
            DeviceVideoAppCategory.GALLERY,
            DeviceVideoAppCategory.GOOGLE_PHOTOS -> {
                !looksLikeSettingsOrMenu &&
                    (hasPlayerClass || hasPlayerViewId || hasPlaybackControlText || hasSeekBar || matchedVideoFilename.isNotEmpty())
            }
            DeviceVideoAppCategory.FILES_AND_DOWNLOADS -> {
                // In file managers, require an actual media player / preview surface (not just folder browsing)
                !looksLikeSettingsOrMenu &&
                    (hasPlayerClass || hasSeekBar || hasPlaybackControlText ||
                        (hasPlayerViewId && matchedVideoFilename.isNotEmpty()))
            }
            DeviceVideoAppCategory.WEB_BROWSER -> {
                // In browsers, monitor when HTML5/fullscreen player controls or video surface are present
                !looksLikeSettingsOrMenu &&
                    (hasPlayerClass || hasPlayerViewId || hasPlaybackControlText || hasSeekBar)
            }
        }

        return DeviceVideoSurfaceInfo(
            packageName = packageName,
            appDisplayName = displayName,
            category = category,
            isActivePlaybackSurface = active,
            visibleTitleOrFilename = matchedVideoFilename.ifEmpty {
                visibleTexts.firstOrNull { it.length in 4..90 }.orEmpty()
            }
        )
    }

    /**
     * Evaluates a sampled playback frame using the shared offline LiteRT NSFW CNN scores
     * with multi-frame confirmation across perceptually distinct frames so safe videos
     * (educational, family, religious, news, harmless) are NEVER falsely blocked.
     */
    fun evaluatePlaybackFrame(
        packageName: String,
        frameHash: Long,
        nsfwScores: NsfwModelScores?,
        visualFeatures: VisualFrameFeatures? = null,
        visibleTitleOrFilename: String = "",
        flaggedSavedVideoNames: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): DeviceVideoVerdict {
        val pkgKey = packageName.trim().lowercase(Locale.US)
        val normalizedTitle = visibleTitleOrFilename.trim().lowercase(Locale.ROOT)
        val matchedLibraryFile = normalizedTitle.length >= 4 && flaggedSavedVideoNames.any { flagged ->
            val fLower = flagged.trim().lowercase(Locale.ROOT)
            fLower.length >= 4 && (normalizedTitle.contains(fLower) || fLower.contains(normalizedTitle))
        }

        // If the video was already confirmed explicit by the local MediaStore frame scanner,
        // require either active playback or corroborating non-safe frame before concealing immediately.
        if (matchedLibraryFile) {
            val frameConfirmedSafe = nsfwScores != null && nsfwScores.isModelActive &&
                nsfwScores.neutral >= 0.90f && nsfwScores.porn < 0.05f && nsfwScores.sexy < 0.08f
            if (!frameConfirmedSafe) {
                return DeviceVideoVerdict(
                    action = DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK,
                    reason = "Previously verified explicit saved video blocked during playback",
                    signature = "device_lib_${pkgKey}_${normalizedTitle.hashCode()}",
                    distinctExplicitFrames = 2,
                    matchedFlaggedLibraryFile = true
                )
            }
        }

        if (nsfwScores == null || !nsfwScores.isModelActive) {
            return DeviceVideoVerdict(
                action = DeviceVideoAction.ALLOW,
                reason = "Offline NSFW model scores unavailable for this frame"
            )
        }

        // Rule 1: Single-frame unmistakable sexually explicit frame (nude/pornographic scene)
        if ((nsfwScores.porn >= SINGLE_FRAME_PORN_THRESHOLD || nsfwScores.hentai >= SINGLE_FRAME_HENTAI_THRESHOLD) &&
            nsfwScores.neutral <= SINGLE_FRAME_MAX_NEUTRAL
        ) {
            resetPackageHistory(pkgKey)
            return DeviceVideoVerdict(
                action = DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK,
                reason = "High-confidence explicit video content detected on-device (porn=${"%.2f".format(Locale.US, nsfwScores.porn)}, hentai=${"%.2f".format(Locale.US, nsfwScores.hentai)})",
                signature = "device_exp_${pkgKey}_${frameHash}",
                distinctExplicitFrames = 1
            )
        }

        // Record distinct frame into bounded per-package rolling window
        val distinctFrames = synchronized(lock) {
            val deque = historyByPackage.getOrPut(pkgKey) { ArrayDeque() }
            while (deque.isNotEmpty() && nowMs - deque.first().timestampMs > ROLLING_WINDOW_MS) {
                deque.removeFirst()
            }
            val isDuplicateFrame = frameHash != 0L && deque.any {
                it.frameHash != 0L &&
                    OnDeviceVisionAnalyzer.hammingDistance64(it.frameHash, frameHash) < MIN_DISTINCT_FRAME_HAMMING
            }
            if (!isDuplicateFrame) {
                deque.addLast(
                    PlaybackFrameSample(
                        timestampMs = nowMs,
                        frameHash = frameHash,
                        porn = nsfwScores.porn,
                        hentai = nsfwScores.hentai,
                        sexy = nsfwScores.sexy,
                        neutral = nsfwScores.neutral
                    )
                )
                while (deque.size > MAX_SAMPLES_PER_PACKAGE) {
                    deque.removeFirst()
                }
            }
            deque.toList()
        }

        val confirmedExplicitCount = distinctFrames.count { sample ->
            sample.porn >= MULTI_FRAME_PORN_THRESHOLD ||
                sample.hentai >= MULTI_FRAME_HENTAI_THRESHOLD ||
                ((sample.porn + sample.sexy) >= MULTI_FRAME_COMBINED_SEXUAL_THRESHOLD &&
                    sample.porn >= MULTI_FRAME_COMBINED_MIN_PORN)
        }

        // Rule 2: Multi-frame corroborated explicit playback (>= 2 distinct explicit frames)
        if (confirmedExplicitCount >= 2) {
            val peakPorn = distinctFrames.maxOf { it.porn }
            val peakHentai = distinctFrames.maxOf { it.hentai }
            resetPackageHistory(pkgKey)
            return DeviceVideoVerdict(
                action = DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK,
                reason = "Multi-frame explicit video confirmed across $confirmedExplicitCount frames (peak porn=${"%.2f".format(Locale.US, peakPorn)}, hentai=${"%.2f".format(Locale.US, peakHentai)})",
                signature = "device_mf_${pkgKey}_${frameHash}",
                distinctExplicitFrames = confirmedExplicitCount
            )
        }

        // Rule 3: Sustained suggestive/provocative video evidence.
        // The sexy class alone is noisy, so require 3 perceptually distinct high-confidence frames
        // and a strong mean score across those corroborating frames. Neutral/ordinary frames do not count.
        val confirmedSexyFrames = distinctFrames.filter { sample ->
            sample.sexy >= MULTI_FRAME_SEXY_THRESHOLD &&
                sample.neutral <= MULTI_FRAME_SEXY_MAX_NEUTRAL
        }
        val meanConfirmedSexy = confirmedSexyFrames.map { it.sexy }.average()
        if (confirmedSexyFrames.size >= MULTI_FRAME_SEXY_MIN_COUNT &&
            meanConfirmedSexy >= MULTI_FRAME_SEXY_MEAN_THRESHOLD
        ) {
            resetPackageHistory(pkgKey)
            return DeviceVideoVerdict(
                action = DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK,
                reason = "Sustained sexually suggestive video confirmed across ${confirmedSexyFrames.size} distinct frames (mean sexy=${"%.2f".format(Locale.US, meanConfirmedSexy)})",
                signature = "device_suggestive_${pkgKey}_${frameHash}",
                distinctExplicitFrames = confirmedSexyFrames.size
            )
        }

        // Rule 4: Borderline single frame -> request rapid follow-up frame instead of false-blocking
        val needsFollowUp = nsfwScores.porn >= FOLLOWUP_PORN_THRESHOLD ||
            nsfwScores.hentai >= FOLLOWUP_PORN_THRESHOLD ||
            (nsfwScores.sexy >= FOLLOWUP_SEXY_THRESHOLD && nsfwScores.neutral < 0.35f)
        if (needsFollowUp) {
            return DeviceVideoVerdict(
                action = DeviceVideoAction.NEED_FOLLOWUP_CONFIRMATION,
                reason = "Borderline visual frame — awaiting multi-frame verification",
                distinctExplicitFrames = confirmedExplicitCount
            )
        }

        return DeviceVideoVerdict(
            action = DeviceVideoAction.ALLOW,
            reason = "Safe playback frame"
        )
    }

    /**
     * Uses supported Android media-control APIs to pause active audio/video playback
     * immediately when explicit playback is confirmed, without force-closing innocent apps.
     */
    @Suppress("DEPRECATION")
    fun pauseActivePlaybackSafely(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        var dispatched = false
        runCatching {
            val eventTime = SystemClock.uptimeMillis()
            val down = KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0)
            val up = KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0)
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            dispatched = true
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .build()
                am.requestAudioFocus(request)
                am.abandonAudioFocusRequest(request)
            } else {
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                am.abandonAudioFocus(null)
            }
            dispatched = true
        }
        return dispatched
    }

    fun resetPackageHistory(packageName: String? = null) {
        synchronized(lock) {
            if (packageName == null) {
                historyByPackage.clear()
            } else {
                historyByPackage.remove(packageName.trim().lowercase(Locale.US))
            }
        }
    }
}
