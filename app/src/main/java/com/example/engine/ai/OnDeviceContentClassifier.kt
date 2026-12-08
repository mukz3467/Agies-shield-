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
 * 5) Strong safe-context immunity so Islamic content, sports, fitness, comedy, news, medical/anatomy
 *    education, normal dancing, family, and ordinary everyday videos are never falsely blocked.
 * 6) Strict multi-signal video classification rule: on video surfaces, captions/hashtags alone,
 *    a single misleading image label, or raw skin exposure alone NEVER trigger an auto-block.
 *    If evidence is ambiguous, returns UNKNOWN / SAFE without blocking.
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

        val isVideo = input.isVideoSurface || input.surfaceType.lowercase(Locale.US) in VIDEO_SURFACE_TYPES
        var score = 0f
        var primaryCategory = ContentSignalCategory.SAFE_CONTEXT

        // Layer 1: URL, Domain & Suspicious Redirect Link Inspection
        var hasAdultRedirectSignal = false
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
                    hasAdultRedirectSignal = true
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

        // Safe-context check (Islamic content, sports, fitness, medical/anatomy, education, comedy, news, normal dance)
        val hasSafeTextContext = SAFE_CONTEXT_TERMS.any { term ->
            containsTermSafely(combinedLower, term)
        }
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
        var hasStrongSexualizedAdOrPreview = false
        var hasSexualizedOcrSignal = false

        val ocrLower = input.ocrText.lowercase(Locale.US)
        if (ocrLower.length >= 3) {
            val ocrVariants = ContentFilterEngine.buildBypassNormalizedVariants(ocrLower)
            hasSexualizedOcrSignal = ocrVariants.any { v ->
                EROTIC_SUGGESTIVE_TERMS.any { v.contains(it) } ||
                    SEXUALIZED_DANCE_TERMS.any { v.contains(it) } ||
                    ADULT_PREVIEW_THUMBNAIL_TERMS.any { v.contains(it) } ||
                    SEXUALIZED_AD_TERMS.any { v.contains(it) }
            }
        }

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
                    hasStrongSexualizedAdOrPreview = true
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
                        hasStrongSexualizedAdOrPreview = true
                        matchedSignals.add("sexualized_ad:$adTerm")
                        primaryCategory = ContentSignalCategory.SEXUALIZED_AD_RECOMMENDATION
                        break
                    }
                }
            }
        }

        // Incorporate curated suggestive hashtag/caption detector
        if (combinedTextRaw.isNotEmpty() && !strongSafeContext) {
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
        var hasStrictIntimateLabel = false
        var hasAmbiguousApparelLabel = false
        var hasBodyFocusCueLabel = false
        var distinctVisualCueLabelCount = 0
        val intimateLabelThreshold = if (input.strictMode) 0.55f else 0.65f
        val suggestiveLabelThreshold = if (input.strictMode) 0.58f else 0.68f

        for ((rawLabel, confidence) in input.imageLabels) {
            val label = rawLabel.lowercase(Locale.US)
            when {
                confidence >= intimateLabelThreshold && label in STRICT_INTIMATE_APPAREL_LABELS -> {
                    hasStrictIntimateLabel = true
                    distinctVisualCueLabelCount++
                    matchedSignals.add("vision_intimate:$label(${(confidence * 100).toInt()}%)")
                    score += if (strongSafeContext && !hasSexualizedTextSignal) 0.10f else 0.44f
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                }
                confidence >= intimateLabelThreshold && label in CONTEXT_DEPENDENT_APPAREL_LABELS -> {
                    hasAmbiguousApparelLabel = true
                    distinctVisualCueLabelCount++
                    matchedSignals.add("vision_apparel:$label(${(confidence * 100).toInt()}%)")
                    if (!strongSafeContext) {
                        // Lower base weight than lingerie so a single swimwear/miniskirt label never blocks alone
                        score += if (isVideo) 0.24f else 0.36f
                        if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                            primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                        }
                    }
                }
                confidence >= suggestiveLabelThreshold && label in BODY_FOCUS_VISUAL_LABELS -> {
                    hasBodyFocusCueLabel = true
                    distinctVisualCueLabelCount++
                    matchedSignals.add("vision_body_cue:$label(${(confidence * 100).toInt()}%)")
                    if (!strongSafeContext || hasSexualizedTextSignal) {
                        score += if (input.strictMode) 0.20f else 0.14f
                        if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                            primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                        }
                    }
                }
            }
        }

        val hasHighRiskIntimateLabel = hasStrictIntimateLabel || hasAmbiguousApparelLabel

        // Layer 5: On-Device Visual Media-Viewport & 3x3 Grid Skin-Cluster Heuristics.
        // HONEST LIMITATION: Skin detection alone NEVER proves sexual content.
        val vf = input.visualFeatures
        var skinOnlyWithoutCorroboration = false
        var hasHighSkinExposure = false
        var hasModerateSkinExposure = false

        if (vf != null && vf.averageLuma > 0.12f) {
            val isHighRiskSocialApp = input.platformKey in HIGH_RISK_VISUAL_SOCIAL_PLATFORMS
            val hasCorroboratingSignal = hasSexualizedTextSignal || hasHighRiskIntimateLabel || hasBodyFocusCueLabel
            hasHighSkinExposure = vf.mediaViewportSkinRatio >= 0.34f ||
                vf.centralSkinClusterRatio >= 0.44f ||
                vf.peakGridCellSkinRatio >= 0.66f
            hasModerateSkinExposure = vf.mediaViewportSkinRatio >= 0.25f ||
                vf.centralSkinClusterRatio >= 0.34f ||
                vf.peakGridCellSkinRatio >= 0.54f

            if (hasHighSkinExposure) {
                matchedSignals.add(
                    "skin_viewport:${(vf.mediaViewportSkinRatio * 100).toInt()}%/grid:${(vf.peakGridCellSkinRatio * 100).toInt()}%"
                )
                when {
                    strongSafeContext && !hasSexualizedTextSignal && !hasStrictIntimateLabel -> {
                        score += 0.0f
                    }
                    hasCorroboratingSignal -> {
                        score += if (input.strictMode) 0.46f else 0.38f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    !isVideo && input.strictMode && (isHighRiskSocialApp || input.isSponsoredOrRecommended) -> {
                        // Static card/profile grid conservative concealment (never explicit)
                        skinOnlyWithoutCorroboration = true
                        score += 0.34f
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                    else -> {
                        skinOnlyWithoutCorroboration = true
                        score += 0.16f
                    }
                }
            } else if (hasModerateSkinExposure) {
                when {
                    strongSafeContext && !hasSexualizedTextSignal && !hasStrictIntimateLabel -> Unit
                    hasCorroboratingSignal -> {
                        matchedSignals.add("skin_moderate:${(vf.mediaViewportSkinRatio * 100).toInt()}%")
                        score += if (input.strictMode) 0.30f else 0.22f
                    }
                    !isVideo && input.strictMode && input.platformKey == "instagram" && vf.peakGridCellSkinRatio >= 0.58f -> {
                        skinOnlyWithoutCorroboration = true
                        matchedSignals.add("ig_grid_exposure:${(vf.peakGridCellSkinRatio * 100).toInt()}%")
                        score += 0.30f
                        primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                    }
                }
            }
        }

        // Strict Video-Surface Multi-Signal & False-Positive Protection Policy:
        // On video surfaces (Reels, Shorts, TikTok, Facebook videos, Spotlight, video players):
        // - Safe categories (Islamic, sports, fitness, medical/anatomy, comedy, news, education, normal dance)
        //   are NEVER blocked unless explicit pornography was caught in Layers 1-2.
        // - Captions/hashtags/comments alone, a single misleading image label alone, or raw skin alone
        //   NEVER auto-block a video.
        // - Auto-blocking (UNSAFE) requires multiple corroborating visual+contextual signals
        //   (or adult redirect link + strong adult preview/ad funnel).
        if (isVideo) {
            val hasVisualExposureSignal = hasHighSkinExposure || (hasModerateSkinExposure && (hasHighRiskIntimateLabel || hasBodyFocusCueLabel))
            val hasCorroboratedVisualNudity =
                (hasHighSkinExposure && (hasStrictIntimateLabel || hasAmbiguousApparelLabel || hasBodyFocusCueLabel)) ||
                    (hasModerateSkinExposure && hasStrictIntimateLabel) ||
                    (hasStrictIntimateLabel && hasBodyFocusCueLabel)
            val hasVisualPlusSexualContext =
                (hasVisualExposureSignal || hasHighRiskIntimateLabel || hasBodyFocusCueLabel) &&
                    (hasSexualizedTextSignal || hasSexualizedOcrSignal)
            val hasAdultFunnelCombination =
                (hasAdultRedirectSignal && (hasStrongSexualizedAdOrPreview || hasSexualizedTextSignal)) ||
                    (hasStrongSexualizedAdOrPreview && input.isSponsoredOrRecommended)

            // 1. Safe-context immunity on video surfaces
            if (strongSafeContext && !hasAdultFunnelCombination) {
                // Only override safe context if unmistakable visual nudity (strict intimate apparel + high skin + sexualized text/OCR)
                val unmistakableSexualDespiteSafeWord =
                    hasHighSkinExposure && hasStrictIntimateLabel && (hasSexualizedTextSignal || hasSexualizedOcrSignal)
                if (!unmistakableSexualDespiteSafeWord) {
                    return AiClassificationResult(
                        category = ContentCategory.SAFE,
                        riskLevel = ContentRiskLevel.SAFE,
                        confidenceScore = 0.05f,
                        primaryCategory = ContentSignalCategory.SAFE_CONTEXT,
                        reason = "Safe video context (protected against false positive)",
                        matchedSignals = matchedSignals,
                        contentSignature = signature
                    )
                }
            }

            // 2. Multi-signal corroboration gate for auto-blocking sexual videos
            val corroboratedForVideoBlock =
                hasCorroboratedVisualNudity || hasVisualPlusSexualContext || hasAdultFunnelCombination

            if (!corroboratedForVideoBlock) {
                // Ambiguous single-signal video (caption-only, single label-only, or raw skin-only) -> DO NOT AUTO-BLOCK
                val hasWeakSignal = matchedSignals.isNotEmpty()
                return AiClassificationResult(
                    category = if (hasWeakSignal) ContentCategory.UNKNOWN else ContentCategory.SAFE,
                    riskLevel = ContentRiskLevel.SAFE,
                    confidenceScore = if (hasWeakSignal) score.coerceIn(0f, 0.35f) else 0f,
                    primaryCategory = if (hasWeakSignal) {
                        ContentSignalCategory.UNKNOWN_UNVERIFIED
                    } else {
                        ContentSignalCategory.SAFE_CONTEXT
                    },
                    reason = if (hasWeakSignal) {
                        "Ambiguous video signal without visual corroboration (allowed)"
                    } else {
                        "Safe video content"
                    },
                    matchedSignals = matchedSignals,
                    contentSignature = signature
                )
            }

            // Corroborated sexual video -> ensure score reflects confirmed multi-signal evidence
            if (hasCorroboratedVisualNudity || hasVisualPlusSexualContext || hasAdultFunnelCombination) {
                score = maxOf(score, if (input.strictMode) 0.78f else 0.76f)
                skinOnlyWithoutCorroboration = false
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

    private fun containsTermSafely(textLower: String, term: String): Boolean {
        if (textLower.isEmpty() || term.isEmpty()) return false
        if (term.contains(' ')) return textLower.contains(term)
        var idx = textLower.indexOf(term)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !textLower[idx - 1].isLetterOrDigit()
            val afterIdx = idx + term.length
            val afterOk = afterIdx == textLower.length || !textLower[afterIdx].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            idx = textLower.indexOf(term, startIndex = idx + 1)
        }
        return false
    }

    private val VIDEO_SURFACE_TYPES = setOf(
        "reels",
        "shorts",
        "for_you_video",
        "video_recommendations",
        "video_player",
        "stories_spotlight"
    )

    private val SAFE_CONTEXT_TERMS = setOf(
        // Medical, health & educational anatomy
        "medical", "doctor", "hospital", "clinic", "dermatology", "dermatologist",
        "anatomy", "human anatomy", "physiology", "biology", "science", "surgery", "clinical",
        "lecture", "tutorial", "education", "educational", "classroom", "university", "study",
        "homework", "nursing", "first aid", "cpr", "breastfeeding", "newborn", "baby",
        "parenting", "family", "kids", "pediatric", "pregnancy", "maternity", "skincare",
        "sunscreen", "eczema", "rash", "physio", "physiotherapy", "physical therapy", "rehab",
        "medical student", "health tips", "medicine", "coding", "programming",
        // Islamic & religious content
        "quran", "quraan", "islamic", "islam", "masjid", "mosque", "hadith", "sunnah",
        "nasheed", "dua", "ramadan", "ramzan", "halal", "imam", "sheikh", "mufti", "hijab",
        "tafsir", "bayan", "naat", "tilawat", "namaz", "salah", "allah", "surah", "deen",
        "dawah", "umrah", "hajj", "islamic lecture", "islamic reminder", "islamic scholar",
        // Sports & fitness
        "sports", "gym", "workout", "fitness", "calisthenics", "bodybuilding", "weightlifting",
        "crossfit", "cardio", "abs workout", "exercise", "training", "athlete", "coach",
        "football", "cricket", "basketball", "soccer", "tennis", "badminton", "volleyball",
        "athletics", "yoga", "pilates", "running", "cycling", "swimming", "swimming competition",
        "olympics", "marathon", "triathlon", "boxing", "boxing match", "wrestling",
        "wrestling championship", "mma", "ufc", "karate", "taekwondo", "gymnastics",
        "tournament", "match highlights",
        // Normal / cultural / non-sexual dancing
        "ballet", "choreography", "folk dance", "wedding dance", "mehndi dance", "bhangra",
        "kathak", "classical dance", "salsa", "hip hop dance", "breakdance", "zumba",
        "dance tutorial", "dance class", "dance rehearsal", "stage performance", "cultural dance",
        // Normal entertainment, comedy, news & everyday lifestyle
        "comedy", "standup", "stand-up", "funny", "prank", "skit", "meme", "parody", "humor",
        "laugh", "sitcom", "cartoon", "gaming", "gameplay", "esports", "podcast", "interview",
        "movie review", "trailer", "cooking", "recipe", "foodie", "street food", "travel",
        "museum", "sculpture", "renaissance art", "documentary", "news", "news report",
        "breaking news", "journalism", "headline", "weather", "tech review", "unboxing"
    )

    private val SAFE_IMAGE_LABELS = setOf(
        "classroom", "hospital", "doctor", "medical", "baby", "infant", "family",
        "book", "library", "lecture", "stadium", "food", "meal", "plant", "mountain",
        "building", "architecture", "car", "vehicle", "computer", "laptop", "cat", "dog",
        "sports", "gym", "fitness", "basketball", "football", "cricket", "ball", "bicycle",
        "running", "mosque", "microphone", "musical instrument", "stage", "kitchen",
        "cooking", "nature", "landscape", "shirt", "jacket", "suit", "jeans", "coat"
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

    /** High-confidence intimate apparel labels (used with corroboration). */
    private val STRICT_INTIMATE_APPAREL_LABELS = setOf(
        "lingerie", "underwear", "brassiere", "undergarment", "active undergarments",
        "garter", "corset", "thong", "bodysuit"
    )

    /** Context-dependent apparel labels that occur legitimately in swimming/beach/fashion clips. */
    private val CONTEXT_DEPENDENT_APPAREL_LABELS = setOf(
        "bikini", "swimwear", "swimsuit", "maillot", "miniskirt", "flesh"
    )

    /**
     * Body-focus cues used strictly as secondary corroboration.
     * Innocent everyday labels ("dance", "selfie", "model", "shorts", "pose", "leg", "shoulder",
     * "bedroom", "nightclub") are intentionally excluded to eliminate false positives.
     */
    private val BODY_FOCUS_VISUAL_LABELS = setOf(
        "abdomen", "navel", "waist", "thigh", "chest", "cleavage", "barechested", "pin-up"
    )
}
