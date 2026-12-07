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
 * [com.example.service.AegisAccessibilityService] to conceal/blur [com.example.engine.ai.ContentRiskLevel.SUSPICIOUS]
 * social media recommendations without requiring `SYSTEM_ALERT_WINDOW` permission.
 */
class FeedShieldOverlayController(private val serviceContext: Context) {

    private val windowManager = serviceContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var suspiciousOverlayView: View? = null
    private var blockedBannerView: View? = null
    private var activeSignature: String? = null

    @Volatile
    private var suspiciousOverlayVisible: Boolean = false

    fun isSuspiciousOverlayVisible(): Boolean = suspiciousOverlayVisible

    private val autoDismissBannerRunnable = Runnable {
        removeBlockedBannerInternal()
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
        suspiciousOverlayVisible = true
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
                suspiciousOverlayVisible = true
            }.onFailure {
                suspiciousOverlayView = null
                activeSignature = null
                suspiciousOverlayVisible = false
            }
        }
    }

    /**
     * Shows a brief, non-interactive confirmation pill at the top of the screen when
     * an [com.example.engine.ai.ContentRiskLevel.UNSAFE] card or video is auto-skipped.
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
                text = "AEGIS AI SHIELD • BLOCKED ON ${platformName.uppercase()}"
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
        suspiciousOverlayVisible = false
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
        suspiciousOverlayVisible = false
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
