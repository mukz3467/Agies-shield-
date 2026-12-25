package com.example.engine.social

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Permitted Accessibility Overlay controller (`TYPE_ACCESSIBILITY_OVERLAY`) used by
 * [com.example.service.AegisAccessibilityService] to:
 * 1) Conceal/blur [com.example.engine.ai.ContentRiskLevel.SUSPICIOUS] cards pending review.
 * 2) Automatically conceal detected sexual videos as a fallback when skipping is unavailable
 *    or cancelled on a platform surface.
 * 3) Display brief non-interactive confirmation banners after verified skips.
 *
 * Uses `TYPE_ACCESSIBILITY_OVERLAY` without requiring `SYSTEM_ALERT_WINDOW` permission.
 */
class FeedShieldOverlayController(private val serviceContext: Context) {

    private val windowManager = serviceContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var suspiciousOverlayView: View? = null
    private var blockedBannerView: View? = null
    private var activeSignature: String? = null

    @Volatile
    private var blockingOverlayVisible: Boolean = false

    @Volatile
    private var activeOverlayIsShortForm: Boolean = false

    fun isSuspiciousOverlayVisible(): Boolean = blockingOverlayVisible

    fun isBlockingOverlayVisible(): Boolean = blockingOverlayVisible

    fun hideShortFormOverlayIfActive() {
        if (!activeOverlayIsShortForm) return
        activeOverlayIsShortForm = false
        blockingOverlayVisible = false
        mainHandler.post {
            removeSuspiciousOverlayInternal()
        }
    }

    /**
     * Instant, non-closing shield overlay for blocked short-form / discovery feeds
     * (Instagram Reels/Explore, YouTube Shorts, Facebook Reels, TikTok For You, Snapchat Spotlight).
     * Conceals the feed immediately so zero thirst-trap frames appear, with a single safe
     * "Leave Feed" button that returns the user to their normal tab without closing the app.
     */
    fun showShortFormFeedBlockedOverlay(
        platformName: String,
        surfaceLabel: String,
        signature: String,
        onLeaveShortFormFeed: () -> Unit
    ) {
        blockingOverlayVisible = true
        activeOverlayIsShortForm = true
        mainHandler.post {
            if (suspiciousOverlayView != null && activeSignature == signature) {
                return@post
            }
            removeSuspiciousOverlayInternal()
            activeSignature = signature

            val root = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(252, 10, 10, 12))
                val pad = dp(24)
                setPadding(pad, pad, pad, pad)
                isClickable = true
                isFocusable = true
            }

            val card = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                val cardPad = dp(22)
                setPadding(cardPad, cardPad, cardPad, cardPad)
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(22).toFloat()
                    setStroke(dp(2), Color.BLACK)
                }
            }

            val badge = TextView(serviceContext).apply {
                text = "AEGIS SHIELD • FOCUS & FEED GUARD"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                val hPad = dp(12)
                val vPad = dp(6)
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(10).toFloat()
                }
            }

            val title = TextView(serviceContext).apply {
                text = "${surfaceLabel.uppercase()} BLOCKED"
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
            }

            val subtitle = TextView(serviceContext).apply {
                text = "Short-form & Explore feeds are blocked to prevent thirst traps and suggestive recommendations.\n\nYour normal $platformName messages, chats, and regular content stay open."
                setTextColor(Color.rgb(42, 42, 48))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }

            val leaveButton = Button(serviceContext).apply {
                text = "GO BACK TO SAFE TAB"
                contentDescription = "Leave blocked short-form feed"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = true
                minHeight = dp(50)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(18) }
                setOnClickListener {
                    activeOverlayIsShortForm = false
                    removeSuspiciousOverlayInternal()
                    onLeaveShortFormFeed()
                }
            }

            card.addView(badge)
            card.addView(title)
            card.addView(subtitle)
            card.addView(leaveButton)

            root.addView(
                card,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val layoutParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            runCatching {
                windowManager.addView(root, layoutParams)
                suspiciousOverlayView = root
                blockingOverlayVisible = true
                activeOverlayIsShortForm = true
            }.onFailure {
                suspiciousOverlayView = null
                activeSignature = null
                blockingOverlayVisible = false
                activeOverlayIsShortForm = false
            }
        }
    }

    private val autoDismissBannerRunnable = Runnable {
        removeBlockedBannerInternal()
    }

    /**
     * Fallback concealment overlay when automatic skipping of a detected sexual video fails
     * or is unavailable on the current platform surface. Returns `true` if attached cleanly
     * (when invoked on the main thread) or scheduled safely.
     */
    fun showBlockedVideoConcealOverlay(
        platformName: String,
        reason: String,
        signature: String,
        onExitVideo: () -> Unit
    ): Boolean {
        val showBlock: () -> Boolean = {
            if (suspiciousOverlayView != null && activeSignature == signature) {
                true
            } else {
                removeSuspiciousOverlayInternal()
                activeSignature = signature

                val root = LinearLayout(serviceContext).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setBackgroundColor(Color.argb(250, 10, 10, 12))
                    val pad = dp(24)
                    setPadding(pad, pad, pad, pad)
                    isClickable = true
                    isFocusable = true
                }

                val card = LinearLayout(serviceContext).apply {
                    orientation = LinearLayout.VERTICAL
                    val cardPad = dp(22)
                    setPadding(cardPad, cardPad, cardPad, cardPad)
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = dp(22).toFloat()
                        setStroke(dp(2), Color.BLACK)
                    }
                }

                val badge = TextView(serviceContext).apply {
                    text = "AEGIS SHIELD • VIDEO CONCEALED"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    val hPad = dp(12)
                    val vPad = dp(6)
                    setPadding(hPad, vPad, hPad, vPad)
                    background = GradientDrawable().apply {
                        setColor(Color.BLACK)
                        cornerRadius = dp(10).toFloat()
                    }
                }

                val title = TextView(serviceContext).apply {
                    text = "INAPPROPRIATE VIDEO BLOCKED ON ${platformName.uppercase()}"
                    setTextColor(Color.BLACK)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = Typeface.DEFAULT_BOLD
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(14) }
                }

                val subtitle = TextView(serviceContext).apply {
                    text = "$reason\n\nAutomatic skip was unavailable on this screen, so Aegis Shield concealed the video."
                    setTextColor(Color.rgb(42, 42, 48))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                }

                val exitButton = Button(serviceContext).apply {
                    text = "EXIT VIDEO"
                    contentDescription = "Exit blocked video safely"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = true
                    minHeight = dp(50)
                    background = GradientDrawable().apply {
                        setColor(Color.BLACK)
                        cornerRadius = dp(14).toFloat()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(18) }
                    setOnClickListener {
                        removeSuspiciousOverlayInternal()
                        onExitVideo()
                    }
                }

                card.addView(badge)
                card.addView(title)
                card.addView(subtitle)
                card.addView(exitButton)

                root.addView(
                    card,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )

                val layoutParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.CENTER
                }

                runCatching {
                    windowManager.addView(root, layoutParams)
                    suspiciousOverlayView = root
                    blockingOverlayVisible = true
                    true
                }.getOrElse {
                    suspiciousOverlayView = null
                    activeSignature = null
                    blockingOverlayVisible = false
                    false
                }
            }
        }

        return if (Looper.myLooper() == Looper.getMainLooper()) {
            showBlock()
        } else {
            blockingOverlayVisible = true
            mainHandler.post { showBlock() }
        }
    }

    /**
     * Non-closing in-app shield overlay for explicit search queries, URLs, incognito banners,
     * NSFW toggles, or explicit links. Keeps the foreground app open cleanly without sending
     * GLOBAL_ACTION_BACK or GLOBAL_ACTION_HOME.
     */
    fun showBlockedContentOverlay(
        platformName: String,
        reason: String,
        signature: String,
        onContinueInApp: () -> Unit = {}
    ) {
        blockingOverlayVisible = true
        mainHandler.post {
            if (suspiciousOverlayView != null && activeSignature == signature) {
                return@post
            }
            removeSuspiciousOverlayInternal()
            activeSignature = signature

            val root = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(246, 10, 10, 12))
                val pad = dp(24)
                setPadding(pad, pad, pad, pad)
                isClickable = true
                isFocusable = true
            }

            val card = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                val cardPad = dp(22)
                setPadding(cardPad, cardPad, cardPad, cardPad)
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(22).toFloat()
                    setStroke(dp(2), Color.BLACK)
                }
            }

            val badge = TextView(serviceContext).apply {
                text = "AEGIS SHIELD • CONTENT BLOCKED"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                val hPad = dp(12)
                val vPad = dp(6)
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(10).toFloat()
                }
            }

            val title = TextView(serviceContext).apply {
                text = "BLOCKED ON ${platformName.uppercase()}"
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
            }

            val subtitle = TextView(serviceContext).apply {
                text = "$reason\n\nAegis Shield blocked this input without closing your app."
                setTextColor(Color.rgb(42, 42, 48))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }

            val continueButton = Button(serviceContext).apply {
                text = "CONTINUE SAFELY"
                contentDescription = "Dismiss warning and stay safely in app"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = true
                minHeight = dp(50)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(18) }
                setOnClickListener {
                    removeSuspiciousOverlayInternal()
                    onContinueInApp()
                }
            }

            card.addView(badge)
            card.addView(title)
            card.addView(subtitle)
            card.addView(continueButton)

            root.addView(
                card,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val layoutParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            runCatching {
                windowManager.addView(root, layoutParams)
                suspiciousOverlayView = root
                blockingOverlayVisible = true
            }.onFailure {
                suspiciousOverlayView = null
                activeSignature = null
                blockingOverlayVisible = false
            }
        }
    }

    /**
     * Conceals the currently visible suspicious feed card behind a matte obsidian privacy veil
     * with immediate "SKIP & HIDE CARD" and "DISMISS" controls.
     */
    fun showSuspiciousOverlay(
        platformName: String,
        categoryLabel: String,
        reason: String,
        signature: String,
        onSkipCard: () -> Unit,
        onDismiss: () -> Unit
    ) {
        blockingOverlayVisible = true
        mainHandler.post {
            if (suspiciousOverlayView != null && activeSignature == signature) {
                return@post
            }
            removeSuspiciousOverlayInternal()
            activeSignature = signature

            val root = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(242, 12, 12, 14))
                val pad = dp(24)
                setPadding(pad, pad, pad, pad)
                isClickable = true
                isFocusable = true
            }

            val card = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                val cardPad = dp(22)
                setPadding(cardPad, cardPad, cardPad, cardPad)
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(22).toFloat()
                    setStroke(dp(2), Color.BLACK)
                }
            }

            val badge = TextView(serviceContext).apply {
                text = "AEGIS AI CONTENT SHIELD • SUSPICIOUS"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                val hPad = dp(12)
                val vPad = dp(6)
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(10).toFloat()
                }
            }

            val title = TextView(serviceContext).apply {
                text = "CONCEALED ON ${platformName.uppercase()}"
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(14) }
                layoutParams = params
            }

            val subtitle = TextView(serviceContext).apply {
                text = "$categoryLabel\n$reason\n\nOn-device AI concealed this card to prevent accidental exposure."
                setTextColor(Color.rgb(42, 42, 48))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
                layoutParams = params
            }

            val skipButton = Button(serviceContext).apply {
                text = "SKIP & BLOCK CONTENT"
                contentDescription = "Skip and block suspicious social media card"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = true
                minHeight = dp(50)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(14).toFloat()
                }
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(18) }
                layoutParams = params
                setOnClickListener {
                    removeSuspiciousOverlayInternal()
                    onSkipCard()
                }
            }

            val dismissButton = Button(serviceContext).apply {
                text = "DISMISS ONCE"
                contentDescription = "Dismiss suspicious content shield for this card"
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = true
                minHeight = dp(48)
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(2), Color.BLACK)
                }
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
                layoutParams = params
                setOnClickListener {
                    removeSuspiciousOverlayInternal()
                    onDismiss()
                }
            }

            card.addView(badge)
            card.addView(title)
            card.addView(subtitle)
            card.addView(skipButton)
            card.addView(dismissButton)

            val cardParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            root.addView(card, cardParams)

            val layoutParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            runCatching {
                windowManager.addView(root, layoutParams)
                suspiciousOverlayView = root
                blockingOverlayVisible = true
            }.onFailure {
                suspiciousOverlayView = null
                activeSignature = null
                blockingOverlayVisible = false
            }
        }
    }

    /**
     * Shows a brief, non-interactive confirmation pill at the top of the screen after
     * a verified skip or exit of an inappropriate card or video.
     */
    fun showBriefBlockedBanner(platformName: String, reason: String) {
        mainHandler.post {
            removeBlockedBannerInternal()

            val banner = LinearLayout(serviceContext).apply {
                orientation = LinearLayout.VERTICAL
                val hPad = dp(18)
                val vPad = dp(12)
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.WHITE)
                }
            }

            val label = TextView(serviceContext).apply {
                text = "AEGIS SHIELD • SKIPPED ON ${platformName.uppercase()}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
            }

            val detail = TextView(serviceContext).apply {
                text = reason
                setTextColor(Color.rgb(220, 220, 224))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
                layoutParams = params
            }

            banner.addView(label)
            banner.addView(detail)

            val layoutParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(56)
            }

            runCatching {
                windowManager.addView(banner, layoutParams)
                blockedBannerView = banner
                mainHandler.removeCallbacks(autoDismissBannerRunnable)
                mainHandler.postDelayed(autoDismissBannerRunnable, 2100L)
            }.onFailure {
                blockedBannerView = null
            }
        }
    }

    fun hideAll() {
        blockingOverlayVisible = false
        mainHandler.post {
            removeSuspiciousOverlayInternal()
            removeBlockedBannerInternal()
        }
    }

    private fun removeSuspiciousOverlayInternal() {
        suspiciousOverlayView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        suspiciousOverlayView = null
        activeSignature = null
        blockingOverlayVisible = false
    }

    private fun removeBlockedBannerInternal() {
        mainHandler.removeCallbacks(autoDismissBannerRunnable)
        blockedBannerView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        blockedBannerView = null
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            serviceContext.resources.displayMetrics
        ).toInt()
    }
}
