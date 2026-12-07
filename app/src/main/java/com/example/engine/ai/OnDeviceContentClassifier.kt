package com.example.engine.ai

import com.example.engine.ContentFilterEngine
import java.util.Locale

/**
 * Multi-layer on-device AI content classification engine.
 *
 * Fuses:
 * 1) URL / domain & suspicious redirect link checks
 * 2) Captions, hashtags, metadata & on-device ML Kit OCR text analysis
 * 3) On-device ML Kit image classification labels
 * 4) Low-RAM visual skin-cluster frame features
 * 5) Safe-context immunity so medical, educational, family, sports, or art content is
 *    NEVER flagged solely due to skin exposure.
 */
object OnDeviceContentClassifier {

    fun classify(input: AiClassificationInput): AiClassificationResult {
        val combinedTextRaw = buildString {
            if (input.captionText.isNotBlank()) append(input.captionText).append(' ')
            if (input.hashtags.isNotEmpty()) append(input.hashtags.joinToString(" ")).append(' ')
            if (input.ocrText.isNotBlank()) append(input.ocrText)
        }.trim()

        val combinedLower = combinedTextRaw.lowercase(Locale.US)
        val signature = buildContentSignature(
            platformKey = input.platformKey,
            textLower = combinedLower,
            urls = input.urls,
            frameHash = input.visualFeatures?.frameHash ?: 0L
        )

        val matchedSignals = mutableListOf<String>()
        var score = 0f
        var primaryCategory = ContentSignalCategory.SAFE_CONTEXT

        // Layer 1: URL, Domain & Suspicious Redirect Link Inspection
        for (rawUrl in input.urls) {
            val domainMatch = ContentFilterEngine.evaluateDomain(rawUrl)
            if (domainMatch.blocked) {
                matchedSignals.add("domain:${domainMatch.matchedRule}")
                return AiClassificationResult(
                    riskLevel = ContentRiskLevel.UNSAFE,
                    confidenceScore = 0.99f,
                    primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                    reason = "Blocked adult/proxy domain (${domainMatch.matchedRule})",
                    matchedSignals = matchedSignals,
                    contentSignature = signature
                )
            }
            val urlLower = rawUrl.lowercase(Locale.US)
            if (REDIRECT_LINK_DOMAINS.any { urlLower.contains(it) }) {
                val hasAdultPromoContext = ADULT_PROMO_CONTEXT_TERMS.any { combinedLower.contains(it) } ||
                    input.isSponsoredOrRecommended
                if (hasAdultPromoContext) {
                    score += 0.48f
                    primaryCategory = ContentSignalCategory.BYPASS_REDIRECT
                    matchedSignals.add("adult_redirect_link")
                }
            }
        }

        // Layer 2: Explicit pornography check over captions, hashtags & OCR text
        if (combinedTextRaw.length >= 3) {
            val explicitMatch = ContentFilterEngine.evaluateVisibleContentHeader(combinedTextRaw)
            if (explicitMatch.blocked) {
                matchedSignals.add("explicit:${explicitMatch.matchedRule}")
                return AiClassificationResult(
                    riskLevel = ContentRiskLevel.UNSAFE,
                    confidenceScore = 0.98f,
                    primaryCategory = ContentSignalCategory.EXPLICIT_ADULT,
                    reason = "Sexually explicit signal (${explicitMatch.matchedRule})",
                    matchedSignals = matchedSignals,
                    contentSignature = signature
                )
            }
        }

        // Safe-context check (educational, medical, family, fitness, sports, news)
        val hasSafeTextContext = SAFE_CONTEXT_TERMS.any { combinedLower.contains(it) }
        val hasSafeImageContext = input.imageLabels.any { (label, conf) ->
            conf >= 0.55f && label.lowercase(Locale.US) in SAFE_IMAGE_LABELS
        }
        val strongSafeContext = hasSafeTextContext || hasSafeImageContext

        // Layer 3: Suggestive, erotic, sexualized dance/pose, thumbnail preview & sexualized ad signals
        val variants = if (combinedLower.isNotEmpty()) {
            ContentFilterEngine.buildBypassNormalizedVariants(combinedLower)
        } else {
            emptyList()
        }

        var hasSexualizedTextSignal = false

        for (variant in variants) {
            for (tag in EROTIC_SUGGESTIVE_TERMS) {
                if (variant.contains(tag)) {
                    score += 0.44f
                    hasSexualizedTextSignal = true
                    matchedSignals.add("erotic:$tag")
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                    }
                    break
                }
            }

            for (danceTerm in SEXUALIZED_DANCE_TERMS) {
                if (variant.contains(danceTerm)) {
                    score += 0.42f
                    hasSexualizedTextSignal = true
                    matchedSignals.add("dance:$danceTerm")
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.SEXUALIZED_DANCE_POSE
                    }
                    break
                }
            }

            for (previewTerm in ADULT_PREVIEW_THUMBNAIL_TERMS) {
                if (variant.contains(previewTerm)) {
                    score += 0.46f
                    hasSexualizedTextSignal = true
                    matchedSignals.add("preview:$previewTerm")
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                    }
                    break
                }
            }

            if (input.isSponsoredOrRecommended) {
                for (adTerm in SEXUALIZED_AD_TERMS) {
                    if (variant.contains(adTerm)) {
                        score += 0.52f
                        hasSexualizedTextSignal = true
                        matchedSignals.add("sexualized_ad:$adTerm")
                        primaryCategory = ContentSignalCategory.SEXUALIZED_AD_RECOMMENDATION
                        break
                    }
                }
            }
        }

        // Also incorporate existing curated suggestive hashtag/caption detector
        if (combinedTextRaw.isNotEmpty()) {
            val curatedSuggestive = ContentFilterEngine.evaluateSuggestiveFeedCaption(combinedTextRaw)
            if (curatedSuggestive.blocked) {
                score += 0.45f
                hasSexualizedTextSignal = true
                matchedSignals.add("feed_tag:${curatedSuggestive.matchedRule}")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                }
            }
        }

        // Layer 3b: Influencer thirst-trap bio/caption & provocative emoji signals
        // (Catches influencer profiles/videos searched by clean names where captions avoid explicit words)
        if (combinedTextRaw.isNotEmpty() && !strongSafeContext) {
            val emojiHits = PROVOCATIVE_EMOJIS.count { combinedTextRaw.contains(it) }
            if (emojiHits >= 2) {
                score += 0.34f
                hasSexualizedTextSignal = true
                matchedSignals.add("provocative_emojis:$emojiHits")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                }
            } else if (emojiHits == 1 && (combinedTextRaw.contains("🔞") || combinedTextRaw.contains("👙"))) {
                score += 0.30f
                hasSexualizedTextSignal = true
                matchedSignals.add("adult_emoji")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                }
            }

            for (bioCue in INFLUENCER_THIRST_TRAP_CUES) {
                if (combinedLower.contains(bioCue)) {
                    score += if (input.strictMode) 0.28f else 0.18f
                    hasSexualizedTextSignal = true
                    matchedSignals.add("influencer_cue:$bioCue")
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                    }
                    break
                }
            }
        }

        // Layer 4: On-Device ML Kit Image Labels Fusion
        var hasHighRiskIntimateLabel = false
        var hasModerateBodyOrDanceLabel = false
        val intimateLabelThreshold = if (input.strictMode) 0.50f else 0.60f
        val suggestiveLabelThreshold = if (input.strictMode) 0.52f else 0.62f

        for ((rawLabel, confidence) in input.imageLabels) {
            val label = rawLabel.lowercase(Locale.US)
            if (confidence >= intimateLabelThreshold && label in INTIMATE_APPAREL_IMAGE_LABELS) {
                hasHighRiskIntimateLabel = true
                matchedSignals.add("vision_label:$label(${(confidence * 100).toInt()}%)")
                score += if (strongSafeContext && !hasSexualizedTextSignal) 0.12f else 0.44f
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                }
            } else if (confidence >= suggestiveLabelThreshold && label in SUGGESTIVE_VISUAL_IMAGE_LABELS) {
                hasModerateBodyOrDanceLabel = true
                matchedSignals.add("vision_cue:$label(${(confidence * 100).toInt()}%)")
                if (!strongSafeContext || hasSexualizedTextSignal) {
                    score += if (input.strictMode) 0.24f else 0.18f
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.SEXUALIZED_DANCE_POSE
                    }
                }
            }
        }

        // Layer 5: On-Device Visual Media-Viewport & 3x3 Grid Skin-Cluster Analysis
        // CRITICAL: Never classify educational/medical/family/sports content as UNSAFE solely due to skin exposure.
        val vf = input.visualFeatures
        if (vf != null && vf.averageLuma > 0.12f) {
            val isHighRiskSocialApp = input.platformKey in HIGH_RISK_VISUAL_SOCIAL_PLATFORMS
            val extremeExposure = vf.mediaViewportSkinRatio >= 0.48f && vf.centralSkinClusterRatio >= 0.54f
            val highViewportSkin = vf.mediaViewportSkinRatio >= 0.34f ||
                vf.centralSkinClusterRatio >= 0.44f ||
                vf.peakGridCellSkinRatio >= 0.66f
            val moderateViewportSkin = vf.mediaViewportSkinRatio >= 0.25f ||
                vf.centralSkinClusterRatio >= 0.34f ||
                vf.peakGridCellSkinRatio >= 0.54f

            if (highViewportSkin) {
                matchedSignals.add(
                    "skin_viewport:${(vf.mediaViewportSkinRatio * 100).toInt()}%/grid:${(vf.peakGridCellSkinRatio * 100).toInt()}%"
                )
                when {
                    strongSafeContext && !hasSexualizedTextSignal && !hasHighRiskIntimateLabel -> {
                        // Safe educational/medical/family/sports context overrides raw skin ratio
                        score += 0.0f
                    }
                    hasSexualizedTextSignal || hasHighRiskIntimateLabel || hasModerateBodyOrDanceLabel -> {
                        score += if (input.strictMode) 0.46f else 0.38f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    input.strictMode && extremeExposure && isHighRiskSocialApp -> {
                        // Very high exposed skin inside Instagram/TikTok/social media viewport with zero safe context -> UNSAFE
                        score += 0.54f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    input.strictMode && (isHighRiskSocialApp || input.isSponsoredOrRecommended) -> {
                        // High skin exposure on Instagram/social influencer profile, search grid, or recommendation -> SUSPICIOUS (veil)
                        score += 0.36f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    else -> {
                        // Balanced mode: skin exposure alone without sexualized cues stays below threshold
                        score += 0.18f
                    }
                }
            } else if (moderateViewportSkin) {
                when {
                    strongSafeContext && !hasSexualizedTextSignal && !hasHighRiskIntimateLabel -> Unit
                    hasSexualizedTextSignal || hasHighRiskIntimateLabel || hasModerateBodyOrDanceLabel -> {
                        matchedSignals.add("skin_moderate:${(vf.mediaViewportSkinRatio * 100).toInt()}%")
                        score += if (input.strictMode) 0.30f else 0.22f
                    }
                    input.strictMode && input.platformKey == "instagram" && vf.peakGridCellSkinRatio >= 0.58f -> {
                        // Instagram Ultra-Strict: single revealing thumbnail/video in search or profile grid -> SUSPICIOUS
                        matchedSignals.add("ig_grid_exposure:${(vf.peakGridCellSkinRatio * 100).toInt()}%")
                        score += 0.30f
                        primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                    }
                }
            }
        }

        // Slight prioritization boost for unrequested recommended/sponsored cards when already flagged
        if (input.isSponsoredOrRecommended && score >= 0.25f) {
            score += if (input.strictMode) 0.12f else 0.06f
        }

        // Safe context dampener when no explicit sexualized text exists
        if (strongSafeContext && !hasSexualizedTextSignal) {
            score *= 0.35f
        }

        val finalScore = score.coerceIn(0f, 0.99f)
        val unsafeThreshold = if (input.strictMode) 0.52f else 0.72f
        val suspiciousThreshold = if (input.strictMode) 0.26f else 0.38f

        val riskLevel = when {
            finalScore >= unsafeThreshold -> ContentRiskLevel.UNSAFE
            finalScore >= suspiciousThreshold -> ContentRiskLevel.SUSPICIOUS
            else -> ContentRiskLevel.SAFE
        }

        val reason = when (riskLevel) {
            ContentRiskLevel.SAFE -> "Safe content"
            ContentRiskLevel.SUSPICIOUS -> "${primaryCategory.displayName} (Suspicious — concealed)"
            ContentRiskLevel.UNSAFE -> "${primaryCategory.displayName} blocked"
        }

        return AiClassificationResult(
            riskLevel = riskLevel,
            confidenceScore = finalScore,
            primaryCategory = if (riskLevel == ContentRiskLevel.SAFE) {
                ContentSignalCategory.SAFE_CONTEXT
            } else {
                primaryCategory
            },
            reason = reason,
            matchedSignals = matchedSignals,
            contentSignature = signature
        )
    }

    internal fun buildContentSignature(
        platformKey: String,
        textLower: String,
        urls: List<String>,
        frameHash: Long
    ): String {
        val normalizedText = textLower.replace(Regex("\\s+"), " ").take(96)
        val urlPart = urls.firstOrNull()?.lowercase(Locale.US)?.take(64).orEmpty()
        val raw = "$platformKey|$normalizedText|$urlPart|$frameHash"
        return raw.hashCode().toUInt().toString(16)
    }

    private val SAFE_CONTEXT_TERMS = setOf(
        "medical", "doctor", "hospital", "clinic", "dermatology", "dermatologist",
        "anatomy", "biology", "science", "lecture", "tutorial", "education", "educational",
        "classroom", "university", "study", "homework", "nursing", "first aid", "cpr",
        "breastfeeding", "newborn", "baby", "parenting", "family", "kids", "pediatric",
        "pregnancy", "maternity", "skincare", "sunscreen", "eczema", "rash", "physio",
        "physiotherapy", "physical therapy", "rehab", "swimming competition", "olympics",
        "marathon", "triathlon", "boxing match", "wrestling championship", "museum",
        "sculpture", "renaissance art", "documentary", "news report", "journalism"
    )

    private val SAFE_IMAGE_LABELS = setOf(
        "classroom", "hospital", "doctor", "medical", "baby", "infant", "family",
        "book", "library", "lecture", "stadium", "food", "meal", "plant", "mountain",
        "building", "architecture", "car", "vehicle", "computer", "laptop", "cat", "dog"
    )

    private val EROTIC_SUGGESTIVE_TERMS = setOf(
        "erotic", "sensual", "seductive", "thirsttrap", "thirst trap", "spicy content",
        "spicy link", "exclusive 18+", "18+ only", "adults only", "uncensored link",
        "lingerie try on", "lingerie haul", "bikini try on", "micro bikini", "sheer lingerie",
        "see through try on", "transparent dress hot", "cleavage", "underboob", "sideboob",
        "cameltoe", "hot bhabhi", "sexy bhabhi", "bold video", "bold reels", "hot romantic 18+",
        "naughty girl", "naughty chat", "flirt live 18+", "private show", "vip fans"
    )

    private val SEXUALIZED_DANCE_TERMS = setOf(
        "twerk", "twerking", "booty shake", "ass shake", "pole dance", "lap dance",
        "strip dance", "striptease", "sexy dance", "hot dance", "hot mujra", "mujra dance hot",
        "belly dance hot", "sensual dance", "provocative dance", "grinding dance", "body roll sexy"
    )

    private val ADULT_PREVIEW_THUMBNAIL_TERMS = setOf(
        "full uncensored video", "watch full video in bio", "full video link in bio",
        "uncensored clip", "leaked video link", "viral leaked clip", "private video link",
        "18+ preview", "adult preview", "watch without clothes", "no bra challenge",
        "braless try on", "nude illusion", "body paint nude"
    )

    private val SEXUALIZED_AD_TERMS = setOf(
        "meet lonely girls", "hot singles near you", "18+ live video chat", "live cam girls",
        "spicy ai girlfriend", "ai girlfriend uncensored", "undress any photo", "nudify app",
        "hot girls waiting", "adult live stream", "naughty singles", "secret hookup",
        "date hot women tonight", "sexy chat live"
    )

    private val REDIRECT_LINK_DOMAINS = setOf(
        "linktr.ee", "beacons.ai", "allmylinks.com", "hoo.be", "bit.ly",
        "tinyurl.com", "t.co", "rb.gy", "cutt.ly", "snipfeed.co", "solo.to"
    )

    private val ADULT_PROMO_CONTEXT_TERMS = setOf(
        "18+", "spicy", "vip", "exclusive", "uncensored", "private", "naughty",
        "dm for", "secret link", "blue site", "fan page", "subscribe", "check bio"
    )

    private val HIGH_RISK_VISUAL_SOCIAL_PLATFORMS = setOf(
        "instagram", "tiktok", "snapchat", "facebook", "x_twitter", "reddit"
    )

    private val PROVOCATIVE_EMOJIS = setOf(
        "💦", "🍑", "👙", "🔞", "🥵", "🤤", "💋", "😈", "🍒", "🔥"
    )

    private val INFLUENCER_THIRST_TRAP_CUES = setOf(
        "link in bio", "all my links", "exclusive content", "subscribe for more",
        "fanvue", "fansly", "onlyf", "vip content", "vip page", "spicy page",
        "private story", "backup account", "glamour model", "bikini model",
        "lingerie model", "exclusive reels", "dm for paid", "check my bio",
        "blue link", "my secret link", "uncut video"
    )

    private val INTIMATE_APPAREL_IMAGE_LABELS = setOf(
        "lingerie", "underwear", "brassiere", "bikini", "swimwear", "swimsuit",
        "undergarment", "active undergarments", "garter", "corset", "thong",
        "bodysuit", "flesh", "maillot", "miniskirt"
    )

    private val SUGGESTIVE_VISUAL_IMAGE_LABELS = setOf(
        "abdomen", "navel", "waist", "thigh", "leg", "chest", "cleavage",
        "shoulder", "back", "skin", "dance", "nightclub", "bedroom", "bed",
        "barechested", "pin-up", "selfie", "model", "shorts", "pose"
    )
}
