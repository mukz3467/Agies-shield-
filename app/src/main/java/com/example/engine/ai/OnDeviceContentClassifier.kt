package com.example.engine.ai

import com.example.engine.ContentFilterEngine
import java.util.Locale

/**
 * Multi-layer on-device content classification engine.
 *
 * Fuses:
 * 1) URL / domain & suspicious redirect link checks
 * 2) Search queries, visible screen text, captions, hashtags & on-device ML Kit OCR text
 * 3) On-device ML Kit general image labels (used ONLY as corroborating scene/apparel context,
 *    never misrepresented as a dedicated adult-content model)
 * 4) Low-RAM visual viewport/grid skin heuristics (never classifies sexual content alone)
 * 5) Safe-context immunity so medical, educational, family, sports, or art content is
 *    not blocked solely due to visible skin.
 * 6) Explicit [ContentCategory]: SAFE, ADULT_OR_SEXUAL, SUGGESTIVE, UNKNOWN.
 */
object OnDeviceContentClassifier {

    fun classify(input: AiClassificationInput): AiClassificationResult {
        val combinedTextRaw = buildString {
            if (input.searchQuery.isNotBlank()) append(input.searchQuery).append(' ')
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

        // Explicit UNKNOWN handling when screen/node content is encrypted, hidden, or carries zero inspectable signals
        val hasAnySignal = combinedTextRaw.isNotEmpty() ||
            input.urls.isNotEmpty() ||
            input.imageLabels.isNotEmpty() ||
            input.visualFeatures != null
        if (input.isContentInaccessible || !hasAnySignal) {
            matchedSignals.add(
                if (input.isContentInaccessible) "inaccessible_or_encrypted_surface" else "insufficient_signals"
            )
            return AiClassificationResult(
                category = ContentCategory.UNKNOWN,
                riskLevel = ContentRiskLevel.SAFE,
                confidenceScore = 0f,
                primaryCategory = ContentSignalCategory.UNKNOWN_UNVERIFIED,
                reason = if (input.isContentInaccessible) {
                    "Content layout inaccessible or protected (unknown)"
                } else {
                    "Insufficient visible signals to classify (unknown)"
                },
                matchedSignals = matchedSignals,
                contentSignature = signature
            )
        }

        var score = 0f
        var primaryCategory = ContentSignalCategory.SAFE_CONTEXT

        // Layer 1: URL, Domain & Suspicious Redirect Link Inspection
        for (rawUrl in input.urls) {
            val domainMatch = ContentFilterEngine.evaluateDomain(rawUrl)
            if (domainMatch.blocked) {
                matchedSignals.add("domain:${domainMatch.matchedRule}")
                return AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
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

        // Layer 1b: Explicit search query check (when search query input is present)
        if (input.searchQuery.trim().length >= 3) {
            val queryMatch = ContentFilterEngine.evaluateSearchOrUrl(input.searchQuery)
            if (queryMatch.blocked) {
                matchedSignals.add("search_query:${queryMatch.matchedRule}")
                return AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
                    riskLevel = ContentRiskLevel.UNSAFE,
                    confidenceScore = 0.98f,
                    primaryCategory = ContentSignalCategory.EXPLICIT_ADULT,
                    reason = "Adult search query (${queryMatch.matchedRule})",
                    matchedSignals = matchedSignals,
                    contentSignature = signature
                )
            }
        }

        // Layer 2: Explicit pornography check over captions, hashtags & OCR text
        if (combinedTextRaw.length >= 3) {
            val explicitMatch = ContentFilterEngine.evaluateVisibleContentHeader(combinedTextRaw)
            if (explicitMatch.blocked) {
                matchedSignals.add("explicit:${explicitMatch.matchedRule}")
                return AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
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

        // Also incorporate curated suggestive hashtag/caption detector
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

        // Layer 4: On-Device ML Kit General Image Labels (corroborating context only — not a dedicated NSFW model)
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

        // Layer 5: On-Device Visual Media-Viewport & 3x3 Grid Skin-Cluster Heuristics.
        // HONEST LIMITATION: Skin detection alone NEVER proves sexual content.
        // Without corroborating text/label/URL cues, elevated skin exposure can at most raise
        // SUGGESTIVE (concealment review) in strict mode — never ADULT_OR_SEXUAL — and safe
        // medical/educational/family/sports contexts always override raw skin ratios.
        val vf = input.visualFeatures
        var skinOnlyWithoutCorroboration = false
        if (vf != null && vf.averageLuma > 0.12f) {
            val isHighRiskSocialApp = input.platformKey in HIGH_RISK_VISUAL_SOCIAL_PLATFORMS
            val hasCorroboratingSignal = hasSexualizedTextSignal || hasHighRiskIntimateLabel || hasModerateBodyOrDanceLabel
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
                        score += 0.0f
                    }
                    hasCorroboratingSignal -> {
                        score += if (input.strictMode) 0.46f else 0.38f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    input.strictMode && (isHighRiskSocialApp || input.isSponsoredOrRecommended) -> {
                        // Conservative strict concealment only (never classified as explicit solely from skin)
                        skinOnlyWithoutCorroboration = true
                        score += 0.34f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    else -> {
                        score += 0.16f
                    }
                }
            } else if (moderateViewportSkin) {
                when {
                    strongSafeContext && !hasSexualizedTextSignal && !hasHighRiskIntimateLabel -> Unit
                    hasCorroboratingSignal -> {
                        matchedSignals.add("skin_moderate:${(vf.mediaViewportSkinRatio * 100).toInt()}%")
                        score += if (input.strictMode) 0.30f else 0.22f
                    }
                    input.strictMode && input.platformKey == "instagram" && vf.peakGridCellSkinRatio >= 0.58f -> {
                        skinOnlyWithoutCorroboration = true
                        matchedSignals.add("ig_grid_exposure:${(vf.peakGridCellSkinRatio * 100).toInt()}%")
                        score += 0.30f
                        primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                    }
                }
            }
        }

        // Slight prioritization boost for unrequested recommended/sponsored cards when already flagged
        if (input.isSponsoredOrRecommended && score >= 0.25f && !skinOnlyWithoutCorroboration) {
            score += if (input.strictMode) 0.12f else 0.06f
        }

        // Safe context dampener when no explicit sexualized text exists
        if (strongSafeContext && !hasSexualizedTextSignal) {
            score *= 0.35f
        }

        val finalScore = score.coerceIn(0f, 0.99f)
        val unsafeThreshold = if (input.strictMode) 0.52f else 0.72f
        val suspiciousThreshold = if (input.strictMode) 0.26f else 0.38f

        // Skin-only heuristics are capped at SUGGESTIVE / SUSPICIOUS — never escalated to ADULT_OR_SEXUAL
        val category: ContentCategory
        val riskLevel: ContentRiskLevel
        when {
            finalScore >= unsafeThreshold && !skinOnlyWithoutCorroboration -> {
                category = ContentCategory.ADULT_OR_SEXUAL
                riskLevel = ContentRiskLevel.UNSAFE
            }
            finalScore >= suspiciousThreshold -> {
                category = ContentCategory.SUGGESTIVE
                riskLevel = ContentRiskLevel.SUSPICIOUS
            }
            matchedSignals.isNotEmpty() && !strongSafeContext && finalScore >= 0.14f -> {
                // Weak/ambiguous signal with no clear safe context -> UNKNOWN
                category = ContentCategory.UNKNOWN
                riskLevel = ContentRiskLevel.SAFE
            }
            else -> {
                category = ContentCategory.SAFE
                riskLevel = ContentRiskLevel.SAFE
            }
        }

        val reason = when (category) {
            ContentCategory.SAFE -> "Safe content"
            ContentCategory.UNKNOWN -> "Uncertain content signals (unknown — allowed)"
            ContentCategory.SUGGESTIVE -> "${primaryCategory.displayName} (Suggestive — concealed)"
            ContentCategory.ADULT_OR_SEXUAL -> "${primaryCategory.displayName} blocked"
        }

        return AiClassificationResult(
            category = category,
            riskLevel = riskLevel,
            confidenceScore = finalScore,
            primaryCategory = when (category) {
                ContentCategory.SAFE -> ContentSignalCategory.SAFE_CONTEXT
                ContentCategory.UNKNOWN -> ContentSignalCategory.UNKNOWN_UNVERIFIED
                else -> primaryCategory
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
