package com.example.engine.ai

import com.example.engine.ContentFilterEngine
import com.example.engine.GlobalMultilingualRules
import java.util.Locale

/**
 * Multi-layer on-device content classification engine for personal social-feed protection.
 *
 * All processing happens strictly on-device with zero external uploads.
 *
 * Design principles:
 * 1) High-confidence explicit sexual evidence (blocked adult domains, explicit pornography
 *    text/OCR, explicit sexualized ad copy, or adult redirect links paired with explicit
 *    adult promo text) qualifies for immediate UNSAFE classification.
 * 2) Suggestive / provocative / thirst-trap / sexualized-dance / sexualized-framing content
 *    requires independent multi-signal corroboration (preferring visual evidence + sexualized
 *    context). Skin exposure alone, body shape, normal apparel/swimwear labels, a single emoji,
 *    a single hashtag, or a sponsored/recommended badge NEVER independently triggers a block
 *    or intrusive concealment overlay.
 * 3) Strong safe-context immunity protects sports, fitness, gym, medical/anatomy, educational,
 *    Islamic, family, fashion, portrait, news, comedy, and ordinary dance content unless
 *    unmistakable explicit or strongly corroborated sexual evidence is present.
 * 4) If card association is unreliable or content is inaccessible/encrypted, returns
 *    UNKNOWN / SAFE (ALLOW) rather than inventing a classification.
 */
object OnDeviceContentClassifier {

    /**
     * Fast pre-vision check that returns a non-null UNSAFE result ONLY for unmistakable
     * explicit adult domains, explicit pornography queries/captions, explicit sexualized
     * ad funnels, or adult redirect URLs paired with explicit adult promo text.
     *
     * Weak text-only, hashtag-only, or suggestive captions return null so local OCR and
     * visual analysis run first before any blocking decision is made.
     */
    fun classifyImmediateExplicitMetadataOnly(input: AiClassificationInput): AiClassificationResult? {
        val combinedTextRaw = buildCombinedText(input)
        val combinedLower = combinedTextRaw.lowercase(Locale.US)
        val signature = buildContentSignature(
            platformKey = input.platformKey,
            textLower = combinedLower,
            urls = input.urls,
            frameHash = input.visualFeatures?.frameHash ?: 0L
        )
        return evaluateTier0Explicit(input, combinedTextRaw, combinedLower, signature)
    }

    fun classify(input: AiClassificationInput): AiClassificationResult {
        val combinedTextRaw = buildCombinedText(input)
        val combinedLower = combinedTextRaw.lowercase(Locale.US)
        val signature = buildContentSignature(
            platformKey = input.platformKey,
            textLower = combinedLower,
            urls = input.urls,
            frameHash = input.visualFeatures?.frameHash ?: 0L
        )

        val matchedSignals = mutableListOf<String>()
        val nsfw = input.nsfwScores?.takeIf { it.isModelActive }
        val multiFrame = input.multiFrameEvidence?.takeIf { it.distinctFramesAnalyzed > 0 }

        // Explicit UNKNOWN handling when screen/node content is encrypted, hidden, or carries zero inspectable signals
        val hasAnySignal = combinedTextRaw.isNotEmpty() ||
            input.urls.isNotEmpty() ||
            input.imageLabels.isNotEmpty() ||
            input.visualFeatures != null ||
            nsfw != null ||
            multiFrame != null
        if (input.isContentInaccessible || !hasAnySignal) {
            matchedSignals.add(
                if (input.isContentInaccessible) "inaccessible_or_encrypted_surface" else "insufficient_signals"
            )
            return unknownAllowedResult(
                reason = if (input.isContentInaccessible) {
                    "Content layout inaccessible or protected (unknown)"
                } else {
                    "Insufficient visible signals to classify (unknown)"
                },
                matchedSignals = matchedSignals,
                signature = signature
            )
        }

        // If per-card text association failed (common on deep Instagram/Facebook Litho layouts),
        // NEVER block from unrelated screen text — ONLY evaluate direct adult URLs and
        // visual offline NSFW CNN scores captured from the visible media viewport.
        if (!input.hasReliableCardAssociation) {
            for (rawUrl in input.urls) {
                val domainMatch = ContentFilterEngine.evaluateDomain(rawUrl)
                if (domainMatch.blocked) {
                    return AiClassificationResult(
                        category = ContentCategory.ADULT_OR_SEXUAL,
                        riskLevel = ContentRiskLevel.UNSAFE,
                        confidenceScore = 0.99f,
                        primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                        reason = "Blocked adult/proxy domain (${domainMatch.matchedRule})",
                        matchedSignals = listOf("domain:${domainMatch.matchedRule}"),
                        contentSignature = signature
                    )
                }
            }
            evaluateVisualOnlyNsfw(
                nsfw = nsfw,
                multiFrame = multiFrame,
                strictMode = input.strictMode,
                signature = signature
            )?.let { return it }

            return unknownAllowedResult(
                reason = "Unreliable per-card association; refusing to block from unrelated screen text",
                matchedSignals = listOf("unassociated_screen_text"),
                signature = signature
            )
        }

        // Tier 0: Unmistakable explicit sexual domains, pornography text/OCR, explicit ads, or adult redirect funnels
        evaluateTier0Explicit(input, combinedTextRaw, combinedLower, signature)?.let { return it }

        // Tier 0b: Unmistakable offline NSFW CNN visual nudity / explicit sexual imagery.
        // Works with ZERO captions, ZERO hashtags, ZERO OCR text, in any language, and CANNOT
        // be overridden by a single safe-context keyword (e.g. a nude video tagged #fashion or #gym).
        evaluateUnmistakableExplicitVisualNsfw(
            nsfw = nsfw,
            multiFrame = multiFrame,
            signature = signature
        )?.let { return it }

        // Safe-context check across English + worldwide languages (Islamic, sports, fitness, gym,
        // medical/anatomy, education, family, fashion, portrait, comedy, news, ordinary dance)
        val globalNormalized = GlobalMultilingualRules.normalizeForGlobalMatching(combinedTextRaw)
        val hasSafeTextContext = SAFE_CONTEXT_TERMS.any { term ->
            containsTermSafely(combinedLower, term)
        } || GlobalMultilingualRules.hasMultilingualSafeContext(globalNormalized)
        val hasSafeImageContext = input.imageLabels.any { (label, conf) ->
            conf >= 0.55f && label.lowercase(Locale.US) in SAFE_IMAGE_LABELS
        }
        val strongSafeContext = hasSafeTextContext || hasSafeImageContext

        // Layer 3: Text & OCR suggestive/provocative/sexualized-dance/thirst-trap signals
        // (Worldwide coverage: English, Arabic, Urdu, Hindi, Bengali, Persian, Turkish, Spanish,
        // Portuguese, French, German, Russian, Indonesian, Chinese, Japanese, Korean, Vietnamese, Thai, etc.)
        val variants = if (combinedLower.isNotEmpty()) {
            ContentFilterEngine.buildBypassNormalizedVariants(combinedLower)
        } else {
            emptyList()
        }

        var textScore = 0f
        var primaryCategory = ContentSignalCategory.SAFE_CONTEXT
        var hasEroticText = false
        var hasSexualizedDanceText = false
        var hasAdultPreviewText = false
        var hasSexualizedOcr = false
        var hasStrongInfluencerFunnel = false
        var hasUrduSuggestiveText = false
        var hasGlobalSuggestiveText = false

        val ocrNormalizedGlobal = GlobalMultilingualRules.normalizeForGlobalMatching(input.ocrText)
        val ocrLower = input.ocrText.lowercase(Locale.ROOT)
        if (ocrNormalizedGlobal.length >= 2) {
            val ocrVariants = ContentFilterEngine.buildBypassNormalizedVariants(ocrLower)
            hasSexualizedOcr = ocrVariants.any { v ->
                EROTIC_SUGGESTIVE_TERMS.any { v.contains(it) } ||
                    SEXUALIZED_DANCE_TERMS.any { v.contains(it) } ||
                    ADULT_PREVIEW_THUMBNAIL_TERMS.any { v.contains(it) } ||
                    SEXUALIZED_AD_TERMS.any { v.contains(it) }
            } || URDU_SUGGESTIVE_TERMS.any { input.ocrText.contains(it) } ||
                GlobalMultilingualRules.matchSuggestiveMultilingual(ocrNormalizedGlobal) != null ||
                GlobalMultilingualRules.matchSexualizedDanceMultilingual(ocrNormalizedGlobal) != null
            if (hasSexualizedOcr) {
                matchedSignals.add("ocr_sexualized")
                textScore += 0.36f
            }
        }

        GlobalMultilingualRules.matchSexualizedDanceMultilingual(globalNormalized)?.let { danceHit ->
            hasSexualizedDanceText = true
            hasGlobalSuggestiveText = true
            textScore += 0.40f
            matchedSignals.add("global_dance:$danceHit")
            if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                primaryCategory = ContentSignalCategory.SEXUALIZED_DANCE_POSE
            }
        }

        GlobalMultilingualRules.matchSuggestiveMultilingual(globalNormalized)?.let { suggestiveHit ->
            hasGlobalSuggestiveText = true
            textScore += 0.38f
            matchedSignals.add("global_suggestive:$suggestiveHit")
            if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
            }
        }

        val hasUniversalAdultMarker = GlobalMultilingualRules.hasUniversalAdultMarker(globalNormalized)
        if (hasUniversalAdultMarker) {
            matchedSignals.add("universal_adult_marker")
        }

        for (urduTerm in URDU_SUGGESTIVE_TERMS) {
            if (combinedTextRaw.contains(urduTerm)) {
                hasUrduSuggestiveText = true
                if (!hasGlobalSuggestiveText) {
                    textScore += 0.36f
                }
                matchedSignals.add("urdu_suggestive:$urduTerm")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                }
                break
            }
        }

        for (variant in variants) {
            if (!hasEroticText) {
                for (tag in EROTIC_SUGGESTIVE_TERMS) {
                    if (variant.contains(tag)) {
                        hasEroticText = true
                        textScore += 0.38f
                        matchedSignals.add("erotic:$tag")
                        if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                            primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                        }
                        break
                    }
                }
            }

            if (!hasSexualizedDanceText) {
                for (danceTerm in SEXUALIZED_DANCE_TERMS) {
                    if (variant.contains(danceTerm)) {
                        hasSexualizedDanceText = true
                        textScore += 0.40f
                        matchedSignals.add("dance:$danceTerm")
                        if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                            primaryCategory = ContentSignalCategory.SEXUALIZED_DANCE_POSE
                        }
                        break
                    }
                }
            }

            if (!hasAdultPreviewText) {
                for (previewTerm in ADULT_PREVIEW_THUMBNAIL_TERMS) {
                    if (variant.contains(previewTerm)) {
                        hasAdultPreviewText = true
                        textScore += 0.40f
                        matchedSignals.add("preview:$previewTerm")
                        if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                            primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                        }
                        break
                    }
                }
            }
        }

        // Multi-word suggestive feed phrases (never single weak hashtags)
        if (!hasEroticText && !hasSexualizedDanceText && combinedTextRaw.isNotEmpty() && !strongSafeContext) {
            val matchedPhrase = ContentFilterEngine.matchSuggestiveFeedPhrase(combinedTextRaw)
            if (matchedPhrase != null) {
                hasEroticText = true
                textScore += 0.36f
                matchedSignals.add("feed_phrase:$matchedPhrase")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE
                }
            }
        }

        // Weak text cues: hashtags, emojis, and adult-platform bio cues.
        // A single emoji, single hashtag, or generic bio cue NEVER blocks on its own.
        val suggestiveHashtagCount = ContentFilterEngine.countSuggestiveFeedHashtags(combinedTextRaw)
        if (suggestiveHashtagCount > 0) {
            matchedSignals.add("suggestive_hashtags:$suggestiveHashtagCount")
            if (suggestiveHashtagCount >= 2) {
                textScore += 0.22f
            }
        }

        val strongEmojiHits = STRONG_PROVOCATIVE_EMOJIS.count { combinedTextRaw.contains(it) }
        if (strongEmojiHits > 0) {
            matchedSignals.add("provocative_emojis:$strongEmojiHits")
            if (strongEmojiHits >= 2) {
                textScore += 0.20f
            }
        }

        for (bioCue in STRONG_ADULT_FUNNEL_CUES) {
            if (combinedLower.contains(bioCue)) {
                hasStrongInfluencerFunnel = true
                textScore += 0.26f
                matchedSignals.add("adult_funnel_cue:$bioCue")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                }
                break
            }
        }

        val hasStrongSexualizedContext =
            hasEroticText ||
                hasSexualizedDanceText ||
                hasAdultPreviewText ||
                hasSexualizedOcr ||
                hasUrduSuggestiveText ||
                hasGlobalSuggestiveText ||
                (hasStrongInfluencerFunnel && (strongEmojiHits >= 2 || suggestiveHashtagCount >= 2))

        // Layer 4: On-Device ML Kit Image Labels (corroborating context only — never standalone proof)
        var hasStrictIntimateApparel = false
        var maxStrictIntimateConf = 0f
        var hasContextApparel = false
        var hasStrictBodyFocus = false
        var hasGeneralBodyFocus = false
        var hasDanceVisualCue = false

        val strictIntimateThreshold = if (input.strictMode) 0.62f else 0.70f
        val contextApparelThreshold = 0.65f
        val bodyFocusThreshold = if (input.strictMode) 0.64f else 0.72f

        for ((rawLabel, confidence) in input.imageLabels) {
            val label = rawLabel.lowercase(Locale.US)
            when {
                confidence >= strictIntimateThreshold && label in STRICT_INTIMATE_APPAREL_LABELS -> {
                    hasStrictIntimateApparel = true
                    if (confidence > maxStrictIntimateConf) maxStrictIntimateConf = confidence
                    matchedSignals.add("vision_intimate:$label(${(confidence * 100).toInt()}%)")
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                }
                confidence >= contextApparelThreshold && label in CONTEXT_DEPENDENT_APPAREL_LABELS -> {
                    hasContextApparel = true
                    matchedSignals.add("vision_apparel:$label(${(confidence * 100).toInt()}%)")
                }
                confidence >= bodyFocusThreshold && label in STRICT_BODY_FOCUS_LABELS -> {
                    hasStrictBodyFocus = true
                    matchedSignals.add("vision_focus:$label(${(confidence * 100).toInt()}%)")
                    if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                        primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
                    }
                }
                confidence >= bodyFocusThreshold && label in GENERAL_BODY_FOCUS_LABELS -> {
                    hasGeneralBodyFocus = true
                    matchedSignals.add("vision_body_cue:$label(${(confidence * 100).toInt()}%)")
                }
                confidence >= 0.65f && label in DANCE_VISUAL_LABELS -> {
                    hasDanceVisualCue = true
                }
            }
        }

        // Layer 5: On-Device Visual Skin-Cluster Heuristics.
        // CRITICAL: Skin exposure alone NEVER proves sexual content and NEVER triggers block or concealment.
        val vf = input.visualFeatures
        var hasHighSkinExposure = false
        var hasModerateSkinExposure = false
        if (vf != null && vf.averageLuma > 0.12f) {
            hasHighSkinExposure = vf.mediaViewportSkinRatio >= 0.36f ||
                vf.centralSkinClusterRatio >= 0.46f ||
                vf.peakGridCellSkinRatio >= 0.68f
            hasModerateSkinExposure = vf.mediaViewportSkinRatio >= 0.26f ||
                vf.centralSkinClusterRatio >= 0.36f ||
                vf.peakGridCellSkinRatio >= 0.56f
            if (hasHighSkinExposure) {
                matchedSignals.add(
                    "skin_viewport:${(vf.mediaViewportSkinRatio * 100).toInt()}%/grid:${(vf.peakGridCellSkinRatio * 100).toInt()}%"
                )
            } else if (hasModerateSkinExposure) {
                matchedSignals.add("skin_moderate:${(vf.mediaViewportSkinRatio * 100).toInt()}%")
            }
        }

        // Layer 5b: On-Device Offline NSFW CNN Provocative / Revealing Clothing / Sexualized Framing Signals
        var hasUnmistakableProvocativeNsfw = false
        var hasMultiFrameProvocativeNsfw = false
        var hasModerateNsfwVisual = false
        if (nsfw != null) {
            if (nsfw.porn >= 0.35f || nsfw.hentai >= 0.45f || nsfw.sexy >= 0.52f) {
                matchedSignals.add(
                    "nsfw_cnn:porn=${(nsfw.porn * 100).toInt()}%/sexy=${(nsfw.sexy * 100).toInt()}%/hentai=${(nsfw.hentai * 100).toInt()}%"
                )
            }
            val singleFrameSexyThreshold = if (input.strictMode) 0.84f else 0.90f
            hasUnmistakableProvocativeNsfw =
                nsfw.sexy >= singleFrameSexyThreshold ||
                    (nsfw.sexy >= 0.76f && nsfw.porn >= 0.14f) ||
                    (nsfw.porn >= 0.58f && nsfw.sexy >= 0.20f)
            hasModerateNsfwVisual =
                nsfw.sexy >= 0.54f ||
                    nsfw.porn >= 0.38f ||
                    (nsfw.sexy + nsfw.porn + nsfw.hentai) >= 0.58f
        }
        if (multiFrame != null && multiFrame.distinctFramesAnalyzed >= 2) {
            val requiredMean = if (input.strictMode) 0.60f else 0.70f
            if (multiFrame.confirmedProvocativeFrames >= 2 || multiFrame.meanSexyAndPornScore >= requiredMean) {
                hasMultiFrameProvocativeNsfw = true
                matchedSignals.add(
                    "multiframe_nsfw:${multiFrame.distinctFramesAnalyzed}f/prov=${multiFrame.confirmedProvocativeFrames}/mean=${(multiFrame.meanSexyAndPornScore * 100).toInt()}%"
                )
            }
        }

        val hasAnyVisualCorroboration =
            hasHighSkinExposure ||
                hasModerateSkinExposure ||
                hasStrictIntimateApparel ||
                hasContextApparel ||
                hasStrictBodyFocus ||
                hasGeneralBodyFocus ||
                hasModerateNsfwVisual ||
                hasUnmistakableProvocativeNsfw ||
                hasMultiFrameProvocativeNsfw ||
                (hasSexualizedDanceText && hasDanceVisualCue)

        // Safe-Context Immunity (applies uniformly across posts, thumbnails, Reels, Shorts, TikTok, Spotlight).
        // Note: Unmistakable visual nudity/pornography already returned in Tier 0b above and CANNOT be
        // bypassed by a single safe keyword. Safe fashion, beachwear without sexual context, fitness/gym,
        // sports, medical/educational, Islamic, family, news, and normal dance remain protected here.
        if (strongSafeContext) {
            val unmistakableSexualOverride =
                (hasHighSkinExposure && hasStrictIntimateApparel && (hasStrongSexualizedContext || hasSexualizedOcr)) ||
                    (hasSexualizedDanceText && (hasHighSkinExposure || hasStrictIntimateApparel || hasStrictBodyFocus || hasModerateNsfwVisual)) ||
                    (hasUnmistakableProvocativeNsfw && (hasStrongSexualizedContext || hasSexualizedOcr || hasStrictIntimateApparel)) ||
                    (hasMultiFrameProvocativeNsfw && (hasStrongSexualizedContext || hasSexualizedOcr || hasStrictIntimateApparel))
            if (!unmistakableSexualOverride) {
                return AiClassificationResult(
                    category = ContentCategory.SAFE,
                    riskLevel = ContentRiskLevel.SAFE,
                    confidenceScore = 0.05f,
                    primaryCategory = ContentSignalCategory.SAFE_CONTEXT,
                    reason = "Safe context protected against false positive",
                    matchedSignals = matchedSignals,
                    contentSignature = signature
                )
            }
        }

        // Independent Multi-Signal Corroboration Gate (applies to ALL feed items — videos and posts alike):
        // 0) Offline NSFW CNN visual provocative detection (works with ZERO captions/hashtags/OCR!)
        val hasNsfwVisualProvocative =
            hasUnmistakableProvocativeNsfw ||
                hasMultiFrameProvocativeNsfw ||
                (hasModerateNsfwVisual && (
                    hasStrongSexualizedContext ||
                        hasSexualizedOcr ||
                        hasStrictIntimateApparel ||
                        hasStrictBodyFocus ||
                        hasUniversalAdultMarker ||
                        (hasDanceVisualCue && (nsfw?.sexy ?: 0f) >= 0.64f) ||
                        (hasHighSkinExposure && ((nsfw?.sexy ?: 0f) >= 0.66f || (nsfw?.porn ?: 0f) >= 0.35f))
                    ))

        // 1) Language-independent corroborated visual intimate exposure (works even with ZERO text or any unknown language)
        //    Note: beachwear/swimwear + skin exposure WITHOUT sexualized context does NOT pass!
        val intimateConfGate = if (input.strictMode) 0.80f else 0.85f
        val hasCorroboratedIntimateVisual =
            (hasStrictIntimateApparel && hasStrictBodyFocus && (hasHighSkinExposure || hasModerateSkinExposure)) ||
                (hasStrictIntimateApparel && maxStrictIntimateConf >= intimateConfGate && hasHighSkinExposure) ||
                (hasStrictIntimateApparel && (hasStrongSexualizedContext || hasSexualizedOcr))

        // 2) Corroborated visual + sexualized context (thirst traps, sexualized dance, sexualized thumbnails in any language)
        val hasVisualPlusSexualContext =
            hasStrongSexualizedContext && hasAnyVisualCorroboration

        // 3) Language-independent universal adult marker (18+, +18, 🔞, 18禁, 19금) + visual intimate/high-exposure evidence
        val hasUniversalMarkerPlusVisual =
            hasUniversalAdultMarker && (
                hasStrictIntimateApparel ||
                    hasStrictBodyFocus ||
                    hasHighSkinExposure ||
                    hasModerateNsfwVisual ||
                    (hasContextApparel && hasModerateSkinExposure)
                )

        // 4) Corroborated high-confidence adult preview/funnel (multi-cue adult preview + funnel/tags)
        val hasCorroboratedAdultFunnel =
            hasAdultPreviewText && (hasStrongInfluencerFunnel || suggestiveHashtagCount >= 2 || hasSexualizedOcr)

        val isCorroborated =
            hasNsfwVisualProvocative ||
                hasCorroboratedIntimateVisual ||
                hasVisualPlusSexualContext ||
                hasUniversalMarkerPlusVisual ||
                hasCorroboratedAdultFunnel

        if (!isCorroborated) {
            // Weak, single-signal, skin-only, swimwear-only, apparel-only, single-emoji, or single-hashtag
            // content MUST ALWAYS resolve to ALLOW (never intrusive overlay or skip).
            val hasWeakOnlySignal = matchedSignals.isNotEmpty()
            return AiClassificationResult(
                category = if (hasWeakOnlySignal) ContentCategory.UNKNOWN else ContentCategory.SAFE,
                riskLevel = ContentRiskLevel.SAFE,
                confidenceScore = 0f,
                primaryCategory = if (hasWeakOnlySignal) {
                    ContentSignalCategory.UNKNOWN_UNVERIFIED
                } else {
                    ContentSignalCategory.SAFE_CONTEXT
                },
                reason = if (hasWeakOnlySignal) {
                    "Uncorroborated or weak signal (allowed)"
                } else {
                    "Safe content"
                },
                matchedSignals = matchedSignals,
                contentSignature = signature
            )
        }

        // Compute corroborated confidence score (NO sponsored/recommended boost!)
        var visualScore = 0f
        if (hasUnmistakableProvocativeNsfw) {
            visualScore = maxOf(visualScore, nsfw?.combinedSexualScore ?: 0.86f)
        } else if (hasMultiFrameProvocativeNsfw) {
            visualScore = maxOf(visualScore, multiFrame?.meanSexyAndPornScore ?: 0.76f)
        } else if (hasModerateNsfwVisual) {
            visualScore += 0.44f
        }
        if (hasStrictIntimateApparel) visualScore += 0.34f
        if (hasContextApparel && hasStrongSexualizedContext) visualScore += 0.24f
        if (hasStrictBodyFocus) visualScore += 0.26f
        if (hasGeneralBodyFocus && (hasStrongSexualizedContext || hasStrictIntimateApparel)) visualScore += 0.18f
        if (hasSexualizedDanceText && hasDanceVisualCue) visualScore += 0.30f
        if (hasDanceVisualCue && hasModerateNsfwVisual) visualScore += 0.22f
        if (hasHighSkinExposure) {
            visualScore += 0.38f
        } else if (hasModerateSkinExposure) {
            visualScore += 0.18f
        }

        var combinedScore = textScore.coerceAtMost(0.62f) + visualScore.coerceAtMost(0.92f)
        if (hasUnmistakableProvocativeNsfw) {
            combinedScore = maxOf(combinedScore, 0.88f)
        } else if (hasMultiFrameProvocativeNsfw) {
            combinedScore = maxOf(combinedScore, if (input.strictMode) 0.78f else 0.72f)
        } else if (hasNsfwVisualProvocative) {
            combinedScore = maxOf(combinedScore, 0.76f)
        }
        if (hasCorroboratedIntimateVisual || hasVisualPlusSexualContext || hasUniversalMarkerPlusVisual) {
            combinedScore = maxOf(combinedScore, 0.72f)
        }
        if (hasCorroboratedAdultFunnel) {
            combinedScore = maxOf(combinedScore, 0.74f)
        }

        val finalScore = combinedScore.coerceIn(0f, 0.99f)
        val unsafeThreshold = if (input.strictMode) 0.68f else 0.86f
        val suspiciousThreshold = if (input.strictMode) 0.68f else 0.60f

        val category: ContentCategory
        val riskLevel: ContentRiskLevel
        when {
            finalScore >= unsafeThreshold -> {
                category = ContentCategory.ADULT_OR_SEXUAL
                riskLevel = ContentRiskLevel.UNSAFE
            }
            finalScore >= suspiciousThreshold -> {
                category = ContentCategory.SUGGESTIVE
                riskLevel = ContentRiskLevel.SUSPICIOUS
            }
            else -> {
                category = ContentCategory.UNKNOWN
                riskLevel = ContentRiskLevel.SAFE
            }
        }

        val resolvedCategory = when {
            category == ContentCategory.SAFE -> ContentSignalCategory.SAFE_CONTEXT
            category == ContentCategory.UNKNOWN -> ContentSignalCategory.UNKNOWN_UNVERIFIED
            primaryCategory != ContentSignalCategory.SAFE_CONTEXT -> primaryCategory
            hasSexualizedDanceText || (hasDanceVisualCue && hasModerateNsfwVisual) ->
                ContentSignalCategory.SEXUALIZED_DANCE_POSE
            hasAdultPreviewText -> ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
            hasStrictIntimateApparel || hasStrictBodyFocus || (nsfw?.porn ?: 0f) >= 0.45f ->
                ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
            else -> ContentSignalCategory.EROTIC_SUGGESTIVE
        }

        val reason = when (category) {
            ContentCategory.SAFE -> "Safe content"
            ContentCategory.UNKNOWN -> "Uncertain content signals (unknown — allowed)"
            ContentCategory.SUGGESTIVE -> "${resolvedCategory.displayName} (Corroborated suggestive)"
            ContentCategory.ADULT_OR_SEXUAL -> "${resolvedCategory.displayName} blocked"
        }

        return AiClassificationResult(
            category = category,
            riskLevel = riskLevel,
            confidenceScore = finalScore,
            primaryCategory = resolvedCategory,
            reason = reason,
            matchedSignals = matchedSignals,
            contentSignature = signature
        )
    }

    private fun evaluateTier0Explicit(
        input: AiClassificationInput,
        combinedTextRaw: String,
        combinedLower: String,
        signature: String
    ): AiClassificationResult? {
        // 1. Blocked adult/porn/nudify/proxy/ad-network URLs
        for (rawUrl in input.urls) {
            val domainMatch = ContentFilterEngine.evaluateDomain(rawUrl)
            if (domainMatch.blocked) {
                return AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
                    riskLevel = ContentRiskLevel.UNSAFE,
                    confidenceScore = 0.99f,
                    primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                    reason = "Blocked adult/proxy domain (${domainMatch.matchedRule})",
                    matchedSignals = listOf("domain:${domainMatch.matchedRule}"),
                    contentSignature = signature
                )
            }
            // Adult redirect domain paired strictly with explicit adult promo text (NOT sponsored badge!)
            val urlLower = rawUrl.lowercase(Locale.US)
            if (REDIRECT_LINK_DOMAINS.any { urlLower.contains(it) }) {
                val explicitPromoHit = EXPLICIT_ADULT_REDIRECT_CONTEXT.firstOrNull { combinedLower.contains(it) }
                if (explicitPromoHit != null) {
                    return AiClassificationResult(
                        category = ContentCategory.ADULT_OR_SEXUAL,
                        riskLevel = ContentRiskLevel.UNSAFE,
                        confidenceScore = 0.94f,
                        primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                        reason = "Adult redirect promotion ($explicitPromoHit)",
                        matchedSignals = listOf("adult_redirect_link", "promo:$explicitPromoHit"),
                        contentSignature = signature
                    )
                }
            }
        }

        // 2. Explicit search query (allow 2-char non-ASCII explicit CJK/Hangul terms)
        val queryTrimmed = input.searchQuery.trim()
        val queryHasNonAscii = queryTrimmed.any { it.code > 127 }
        if (queryTrimmed.length >= 3 || (queryHasNonAscii && queryTrimmed.length >= 2)) {
            val queryMatch = ContentFilterEngine.evaluateSearchOrUrl(queryTrimmed)
            if (queryMatch.blocked) {
                return AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
                    riskLevel = ContentRiskLevel.UNSAFE,
                    confidenceScore = 0.98f,
                    primaryCategory = ContentSignalCategory.EXPLICIT_ADULT,
                    reason = "Adult search query (${queryMatch.matchedRule})",
                    matchedSignals = listOf("search_query:${queryMatch.matchedRule}"),
                    contentSignature = signature
                )
            }
        }

        // 3. Explicit pornography text/OCR/caption (checked per segment so long captions aren't truncated)
        val segmentsToCheck = listOf(input.captionText, input.ocrText, input.hashtags.joinToString(" "))
            .map { it.trim() }
            .filter { seg -> seg.length >= 3 || (seg.length >= 2 && seg.any { it.code > 127 }) }
        for (segment in segmentsToCheck) {
            val explicitMatch = ContentFilterEngine.evaluateVisibleContentHeader(segment)
            if (explicitMatch.blocked) {
                return AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
                    riskLevel = ContentRiskLevel.UNSAFE,
                    confidenceScore = 0.98f,
                    primaryCategory = ContentSignalCategory.EXPLICIT_ADULT,
                    reason = "Sexually explicit signal (${explicitMatch.matchedRule})",
                    matchedSignals = listOf("explicit:${explicitMatch.matchedRule}"),
                    contentSignature = signature
                )
            }
        }

        // 4. Unambiguous explicit sexualized ad copy (independent of sponsored badge)
        if (combinedLower.length >= 6) {
            val variants = ContentFilterEngine.buildBypassNormalizedVariants(combinedLower)
            for (variant in variants) {
                for (adTerm in SEXUALIZED_AD_TERMS) {
                    if (variant.contains(adTerm)) {
                        return AiClassificationResult(
                            category = ContentCategory.ADULT_OR_SEXUAL,
                            riskLevel = ContentRiskLevel.UNSAFE,
                            confidenceScore = 0.95f,
                            primaryCategory = ContentSignalCategory.SEXUALIZED_AD_RECOMMENDATION,
                            reason = "Explicit sexualized advertisement ($adTerm)",
                            matchedSignals = listOf("sexualized_ad:$adTerm"),
                            contentSignature = signature
                        )
                    }
                }
            }
        }

        return null
    }

    /**
     * Tier 0b: Unmistakable explicit nudity or pornographic imagery detected by the offline
     * LiteRT MobileNetV2 NSFW CNN. Runs before safe-context keyword checks so a nude or
     * sexually explicit video cannot bypass protection via a single safe hashtag/word.
     */
    private fun evaluateUnmistakableExplicitVisualNsfw(
        nsfw: NsfwModelScores?,
        multiFrame: MultiFrameVisualEvidence?,
        signature: String
    ): AiClassificationResult? {
        if (nsfw == null && multiFrame == null) return null

        val pornScore = nsfw?.porn ?: 0f
        val hentaiScore = nsfw?.hentai ?: 0f
        val explicitSum = pornScore + hentaiScore

        val isSingleFrameExplicit =
            pornScore >= 0.72f ||
                hentaiScore >= 0.78f ||
                explicitSum >= 0.80f

        val isMultiFrameExplicit =
            multiFrame != null &&
                multiFrame.distinctFramesAnalyzed >= 2 &&
                multiFrame.confirmedExplicitFrames >= 2 &&
                (multiFrame.maxPornScore >= 0.62f || multiFrame.maxHentaiScore >= 0.70f)

        if (!isSingleFrameExplicit && !isMultiFrameExplicit) return null

        val peakConfidence = maxOf(
            pornScore,
            hentaiScore,
            multiFrame?.maxPornScore ?: 0f,
            multiFrame?.maxHentaiScore ?: 0f,
            0.90f
        ).coerceIn(0f, 0.99f)

        val signalCategory = if (pornScore >= 0.62f || (multiFrame?.maxPornScore ?: 0f) >= 0.62f) {
            ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
        } else {
            ContentSignalCategory.EXPLICIT_ADULT
        }
        val signals = buildList {
            if (nsfw != null) {
                add("nsfw_explicit:porn=${(pornScore * 100).toInt()}%/hentai=${(hentaiScore * 100).toInt()}%")
            }
            if (isMultiFrameExplicit) {
                add("multiframe_explicit:${multiFrame.confirmedExplicitFrames}/${multiFrame.distinctFramesAnalyzed}f")
            }
        }

        return AiClassificationResult(
            category = ContentCategory.ADULT_OR_SEXUAL,
            riskLevel = ContentRiskLevel.UNSAFE,
            confidenceScore = peakConfidence,
            primaryCategory = signalCategory,
            reason = "On-device visual nudity / explicit sexual content detected",
            matchedSignals = signals,
            contentSignature = signature
        )
    }

    /**
     * Visual-only NSFW evaluation used when Accessibility per-card text association failed
     * (e.g., deep Instagram/Facebook Litho view hierarchies). Ignores all unassociated screen
     * text and decides strictly from the media viewport's offline NSFW CNN scores.
     */
    private fun evaluateVisualOnlyNsfw(
        nsfw: NsfwModelScores?,
        multiFrame: MultiFrameVisualEvidence?,
        strictMode: Boolean,
        signature: String
    ): AiClassificationResult? {
        evaluateUnmistakableExplicitVisualNsfw(nsfw, multiFrame, signature)?.let { return it }
        if (nsfw == null && multiFrame == null) return null

        val sexyThreshold = if (strictMode) 0.84f else 0.90f
        val singleFrameProvocative = nsfw != null && (
            nsfw.sexy >= sexyThreshold ||
                (nsfw.sexy >= 0.76f && nsfw.porn >= 0.14f) ||
                (nsfw.porn >= 0.58f && nsfw.sexy >= 0.20f)
            )
        val multiFrameProvocative = multiFrame != null &&
            multiFrame.distinctFramesAnalyzed >= 2 &&
            (multiFrame.confirmedProvocativeFrames >= 2 || multiFrame.meanSexyAndPornScore >= if (strictMode) 0.60f else 0.70f)

        if (!singleFrameProvocative && !multiFrameProvocative) return null

        val score = maxOf(
            nsfw?.combinedSexualScore ?: 0f,
            multiFrame?.meanSexyAndPornScore ?: 0f,
            if (singleFrameProvocative) 0.88f else 0.78f
        ).coerceIn(0f, 0.99f)

        val risk = if (strictMode || singleFrameProvocative || score >= 0.86f) {
            ContentRiskLevel.UNSAFE
        } else {
            ContentRiskLevel.SUSPICIOUS
        }
        val category = if (risk == ContentRiskLevel.UNSAFE) {
            ContentCategory.ADULT_OR_SEXUAL
        } else {
            ContentCategory.SUGGESTIVE
        }
        val signals = buildList {
            if (nsfw != null) add("nsfw_viewport_only:porn=${(nsfw.porn * 100).toInt()}%/sexy=${(nsfw.sexy * 100).toInt()}%")
            if (multiFrameProvocative) {
                add("multiframe_viewport:${multiFrame.confirmedProvocativeFrames}/${multiFrame.distinctFramesAnalyzed}f")
            }
        }
        return AiClassificationResult(
            category = category,
            riskLevel = risk,
            confidenceScore = score,
            primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE,
            reason = "On-device visual sexually provocative content detected",
            matchedSignals = signals,
            contentSignature = signature
        )
    }

    private fun buildCombinedText(input: AiClassificationInput): String {
        return buildString {
            if (input.searchQuery.isNotBlank()) append(input.searchQuery).append(' ')
            if (input.captionText.isNotBlank()) append(input.captionText).append(' ')
            if (input.hashtags.isNotEmpty()) append(input.hashtags.joinToString(" ")).append(' ')
            if (input.ocrText.isNotBlank()) append(input.ocrText)
        }.trim()
    }

    private fun unknownAllowedResult(
        reason: String,
        matchedSignals: List<String>,
        signature: String
    ): AiClassificationResult {
        return AiClassificationResult(
            category = ContentCategory.UNKNOWN,
            riskLevel = ContentRiskLevel.SAFE,
            confidenceScore = 0f,
            primaryCategory = ContentSignalCategory.UNKNOWN_UNVERIFIED,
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
        "traditional dance",
        // Normal fashion, portraits & everyday clothing
        "fashion", "lookbook", "ootd", "streetwear", "portrait", "studio portrait",
        "makeup", "makeup tutorial", "hairstyle", "wardrobe", "modest fashion",
        "summer outfit", "casual outfit", "saree", "kurta", "shalwar", "kameez",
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
        "naughty girl", "naughty chat", "flirt live 18+", "private show", "vip fans",
        "private video call 18+", "paid video call 18+", "raat ko video call", "gandi larki"
    )

    private val SEXUALIZED_DANCE_TERMS = setOf(
        "twerk", "twerking", "booty shake", "ass shake", "pole dance", "lap dance",
        "strip dance", "striptease", "sexy dance", "hot dance", "hot mujra", "ganda mujra",
        "sexy mujra", "bold mujra", "mujra dance hot", "belly dance hot", "sensual dance",
        "provocative dance", "grinding dance", "body roll sexy"
    )

    private val URDU_SUGGESTIVE_TERMS = setOf(
        "ہوٹ مجرا", "سیکسی ڈانس", "گندا ڈانس", "بولڈ ویڈیو", "پرائیویٹ ویڈیو کال",
        "سیکسی لڑکی", "گندی لڑکی", "گرم مجرا"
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

    /** Explicit adult promo terms required before treating a bio redirect link as an adult funnel. */
    private val EXPLICIT_ADULT_REDIRECT_CONTEXT = setOf(
        "18+", "spicy link", "spicy content", "exclusive 18+", "uncensored", "onlyf",
        "fansly", "fanvue", "vip fans", "private show", "adult content", "nsfw",
        "naughty", "blue site", "full uncensored"
    )

    /** Strong sexual/provocative emojis (excludes generic fire/heart emojis to prevent false positives). */
    private val STRONG_PROVOCATIVE_EMOJIS = setOf(
        "💦", "🍑", "👙", "🔞", "🥵", "🤤", "😈", "🍒"
    )

    /** Adult-platform & adult-funnel cues (excludes generic "link in bio" / "subscribe for more"). */
    private val STRONG_ADULT_FUNNEL_CUES = setOf(
        "fanvue", "fansly", "onlyf", "vip page", "spicy page", "spicy content",
        "exclusive 18+", "18+ link", "bikini model", "lingerie model",
        "dm for paid", "my secret link", "uncut video", "blue link", "private show"
    )

    /** High-confidence intimate undergarment labels (always require corroboration). */
    private val STRICT_INTIMATE_APPAREL_LABELS = setOf(
        "lingerie", "underwear", "brassiere", "undergarment", "active undergarments",
        "garter", "corset", "thong", "bodysuit"
    )

    /** Context-dependent apparel labels common in normal beach/swim/fashion posts (never block with skin alone). */
    private val CONTEXT_DEPENDENT_APPAREL_LABELS = setOf(
        "bikini", "swimwear", "swimsuit", "maillot", "miniskirt"
    )

    /** High-specificity sexualized framing labels (secondary corroboration only). */
    private val STRICT_BODY_FOCUS_LABELS = setOf(
        "cleavage", "pin-up"
    )

    /** General body-area labels (common in fitness/anatomy; ONLY corroborate explicit sexualized text). */
    private val GENERAL_BODY_FOCUS_LABELS = setOf(
        "abdomen", "navel", "waist", "thigh", "chest", "barechested"
    )

    /** Visual dance cues used strictly to corroborate explicit sexualized-dance text. */
    private val DANCE_VISUAL_LABELS = setOf(
        "dance", "pole", "performing arts"
    )
}
