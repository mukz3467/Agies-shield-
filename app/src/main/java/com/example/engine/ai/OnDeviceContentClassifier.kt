package com.example.engine.ai

import com.example.engine.ContentFilterEngine
import com.example.engine.GlobalMultilingualRules
import java.util.Locale

/**
 * Multi-signal on-device content classification engine for personal social-feed and video protection.
 *
 * All processing runs 100% locally and offline with zero cloud uploads.
 *
 * Five explicit risk categories ([ContentRiskCategory]):
 * - [ContentRiskCategory.SAFE]: Ordinary harmless content (normal clothing, gym/fitness, sports,
 *   swimming/beach, ordinary fashion/modelling, ordinary/cultural dance, family/lifestyle,
 *   medical/educational/documentary, Islamic, news).
 * - [ContentRiskCategory.SUGGESTIVE]: Corroborated moderate suggestive content (concealed in balanced mode).
 * - [ContentRiskCategory.PROVOCATIVE]: Multi-signal confirmed sexually provocative content
 *   (sexualized dance/motion, suggestive poses, thirst traps, body-focused sexual framing,
 *   sexualized intimate clothing presentation, adult promotional funnels).
 * - [ContentRiskCategory.EXPLICIT_ADULT]: High-confidence pornography, explicit visual nudity,
 *   blocked adult domains, explicit adult queries, or explicit sexualized ad funnels (immediate block).
 * - [ContentRiskCategory.UNKNOWN]: Inaccessible/DRM surfaces, missing/unassociated card signals, or
 *   uncorroborated single borderline frames awaiting rapid follow-up re-analysis (never falsely blocked).
 *
 * Core accuracy invariants:
 * 1) Skin pixel ratio is NEVER a sexual-content classifier, blocking trigger, or risk score booster.
 * 2) A single `sexy` score NEVER blocks unilaterally; borderline frames trigger rapid re-analysis.
 * 3) Clothing labels alone (and clothing + skin) NEVER trigger blocking without sexualized presentation.
 * 4) Ordinary dance movement is separated from sexualized dancing via pose geometry, rhythmic hip-vs-torso
 *    oscillation, and sexualized text/OCR corroboration.
 * 5) Symmetric anti-override: strong ordinary visual+pose context resists weak sexual noise, while
 *    strong multi-signal sexual visual evidence overrides a single spoofed safe keyword (e.g. `#fitness`).
 * 6) Unassociated screen text NEVER influences a video card (`hasReliableCardAssociation == false`).
 */
object OnDeviceContentClassifier {

    /**
     * Fast pre-vision check returning a non-null [ContentRiskCategory.EXPLICIT_ADULT] result ONLY
     * for unmistakable explicit adult domains, explicit pornography queries/captions, explicit
     * sexualized ad copy, or adult redirect URLs paired with explicit adult promo text.
     *
     * Non-explicit or suggestive captions return `null` so local visual, pose, and OCR analysis
     * run first before any decision is made.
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
        val pose = input.poseFraming?.takeIf { it.isPoseDetectorActive && it.personDetected }
        val multiFrame = input.multiFrameEvidence?.takeIf { it.distinctFramesAnalyzed > 0 }

        // 1. Honest UNKNOWN handling when screen/node content is protected, DRM/FLAG_SECURE, or empty
        val hasAnySignal = combinedTextRaw.isNotEmpty() ||
            input.urls.isNotEmpty() ||
            input.imageLabels.isNotEmpty() ||
            input.visualFeatures != null ||
            nsfw != null ||
            pose != null ||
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
                signature = signature,
                needsBorderlineReanalysis = false
            )
        }

        // 2. Unreliable per-card text association guard:
        // NEVER let unrelated screen text influence a video card. Evaluate ONLY direct blocked URLs
        // and multi-signal visual evidence from the isolated media viewport.
        if (!input.hasReliableCardAssociation) {
            for (rawUrl in input.urls) {
                val domainMatch = ContentFilterEngine.evaluateDomain(rawUrl)
                if (domainMatch.blocked) {
                    return explicitAdultResult(
                        confidenceScore = 0.99f,
                        primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                        reason = "Blocked adult/proxy domain (${domainMatch.matchedRule})",
                        matchedSignals = listOf("domain:${domainMatch.matchedRule}"),
                        signature = signature
                    )
                }
            }
            return evaluateVisualOnlyUnassociated(
                nsfw = nsfw,
                pose = pose,
                multiFrame = multiFrame,
                imageLabels = input.imageLabels,
                strictMode = input.strictMode,
                signature = signature
            )
        }

        // 3. Tier 0a: Unmistakable explicit adult domains, pornography queries/captions/OCR, explicit ads
        evaluateTier0Explicit(input, combinedTextRaw, combinedLower, signature)?.let { return it }

        // 4. Tier 0b: Unmistakable explicit visual nudity / pornography from offline LiteRT CNN.
        // Immediate EXPLICIT_ADULT — works with ZERO text in any language and CANNOT be bypassed
        // by safe caption tags like #fitness, #fashion, or #education.
        evaluateUnmistakableExplicitVisualNsfw(
            nsfw = nsfw,
            multiFrame = multiFrame,
            signature = signature
        )?.let { return it }

        // 5. Extract ordinary benign context profile (distinguishing strong verified visual+pose+domain
        //    context from a single spoofable generic hashtag like "#fitness" or "#fashion").
        val globalNormalized = GlobalMultilingualRules.normalizeForGlobalMatching(combinedTextRaw)
        val hasStrongSafeDomainText = STRONG_SAFE_DOMAIN_TERMS.any { term ->
            containsTermSafely(combinedLower, term)
        } || GlobalMultilingualRules.hasMultilingualSafeContext(globalNormalized)
        val hasGenericSafeText = !hasStrongSafeDomainText && GENERIC_SPOOFABLE_SAFE_TERMS.any { term ->
            containsTermSafely(combinedLower, term)
        }
        val hasMedicalOrAcademicContext = MEDICAL_OR_ACADEMIC_TERMS.any { term ->
            containsTermSafely(combinedLower, term)
        } || input.imageLabels.any { (label, conf) ->
            conf >= 0.58f && label.lowercase(Locale.US) in MEDICAL_OR_ACADEMIC_IMAGE_LABELS
        }
        val safeImageLabelHits = input.imageLabels.count { (label, conf) ->
            conf >= 0.55f && label.lowercase(Locale.US) in SAFE_IMAGE_LABELS
        }
        val hasBenignVisualScene = safeImageLabelHits > 0
        val hasUprightOrAthleticPose = (pose?.isUprightNeutralOrAthletic == true) ||
            ((multiFrame?.repeatedAthleticUprightFrames ?: 0) >= 2 &&
                (multiFrame?.repeatedBodyFocusedFrames ?: 0) == 0 &&
                (multiFrame?.repeatedSuggestivePoseFrames ?: 0) == 0)

        var ordinaryContextStrength = 0f
        if (hasBenignVisualScene) {
            ordinaryContextStrength += if (safeImageLabelHits >= 2) 0.52f else 0.44f
        }
        if (hasUprightOrAthleticPose) ordinaryContextStrength += 0.36f
        if (hasStrongSafeDomainText) {
            ordinaryContextStrength += 0.36f
        } else if (hasGenericSafeText) {
            // Single generic tag (#fitness, #fashion, #dance) is intentionally weak so it NEVER
            // overrides strong multi-signal sexual visuals, while still dampening isolated noise.
            ordinaryContextStrength += 0.20f
        }
        if (nsfw != null && nsfw.safeScore >= 0.58f && nsfw.porn < 0.10f && nsfw.sexy < 0.38f) {
            ordinaryContextStrength += 0.28f
        }
        ordinaryContextStrength = ordinaryContextStrength.coerceIn(0f, 1f)

        // 6. Pillar A: Card-isolated multilingual text, OCR, and adult-funnel signals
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
                textScore += 0.38f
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
                if (!hasGlobalSuggestiveText) textScore += 0.36f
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
                        textScore += 0.42f
                        matchedSignals.add("preview:$previewTerm")
                        if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                            primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                        }
                        break
                    }
                }
            }
        }

        if (!hasEroticText && !hasSexualizedDanceText && combinedTextRaw.isNotEmpty() && ordinaryContextStrength < 0.45f) {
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

        val suggestiveHashtagCount = ContentFilterEngine.countSuggestiveFeedHashtags(combinedTextRaw)
        if (suggestiveHashtagCount > 0) {
            matchedSignals.add("suggestive_hashtags:$suggestiveHashtagCount")
            if (suggestiveHashtagCount >= 2) textScore += 0.22f
        }

        val strongEmojiHits = STRONG_PROVOCATIVE_EMOJIS.count { combinedTextRaw.contains(it) }
        if (strongEmojiHits > 0) {
            matchedSignals.add("provocative_emojis:$strongEmojiHits")
            if (strongEmojiHits >= 2) textScore += 0.22f
        }

        for (bioCue in STRONG_ADULT_FUNNEL_CUES) {
            if (combinedLower.contains(bioCue)) {
                hasStrongInfluencerFunnel = true
                textScore += 0.28f
                matchedSignals.add("adult_funnel_cue:$bioCue")
                if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                    primaryCategory = ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
                }
                break
            }
        }

        val hasStrongSexualizedText =
            hasEroticText ||
                hasSexualizedDanceText ||
                hasAdultPreviewText ||
                hasSexualizedOcr ||
                hasUrduSuggestiveText ||
                hasGlobalSuggestiveText ||
                (hasStrongInfluencerFunnel && (strongEmojiHits >= 2 || suggestiveHashtagCount >= 2 || hasUniversalAdultMarker))

        // 7. Pillar B: On-Device ML Kit Image Labels (NEVER standalone proof; clothing/body-part alone NEVER blocks)
        var hasStrictIntimateApparel = false
        var hasContextApparel = false
        var hasStrictBodyFocusLabel = false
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
                    hasStrictBodyFocusLabel = true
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

        // 8. Pillar C: Offline Pose, Camera-Framing & Temporal Provocative Motion
        //    (Body pose alone NEVER blocks — it distinguishes sexualized framing/twerking from upright gym/sports/dance)
        val hasBodyFocusedFraming =
            (pose?.isHeadExcludedTorsoCrop == true) ||
                ((pose?.bodyFocusedFramingScore ?: 0f) >= 0.60f) ||
                ((multiFrame?.repeatedBodyFocusedFrames ?: 0) >= 2)
        val hasSuggestivePose =
            (pose?.isBentOverOrArchedPose == true) ||
                ((pose?.suggestivePoseScore ?: 0f) >= 0.60f) ||
                ((multiFrame?.repeatedSuggestivePoseFrames ?: 0) >= 2)
        val hasProvocativeDanceMotion = (multiFrame?.poseMotionOscillationScore ?: 0f) >= 0.58f

        if (hasBodyFocusedFraming) {
            matchedSignals.add("pose_body_focused_framing:${((pose?.bodyFocusedFramingScore ?: 0.7f) * 100).toInt()}%")
            if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                primaryCategory = ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
            }
        }
        if (hasSuggestivePose) {
            matchedSignals.add("pose_suggestive:${((pose?.suggestivePoseScore ?: 0.7f) * 100).toInt()}%")
            if (primaryCategory == ContentSignalCategory.SAFE_CONTEXT) {
                primaryCategory = ContentSignalCategory.SEXUALIZED_DANCE_POSE
            }
        }
        if (hasProvocativeDanceMotion) {
            matchedSignals.add("motion_provocative_dance:${((multiFrame?.poseMotionOscillationScore ?: 0f) * 100).toInt()}%")
            primaryCategory = ContentSignalCategory.SEXUALIZED_DANCE_POSE
        }

        // 9. Pillar D: Offline Multi-Region LiteRT NSFW CNN & Temporal Multi-Frame Consistency
        //    CRITICAL: A single `sexy` score NEVER triggers blocking by itself!
        var hasHighVisualSexy = false
        var hasModerateNsfwVisual = false
        var hasExplicitAdjacentNsfw = false
        var hasMultiFrameProvocativeNsfw = false

        if (nsfw != null) {
            if (nsfw.porn >= 0.30f || nsfw.hentai >= 0.40f || nsfw.sexy >= 0.48f) {
                matchedSignals.add(
                    "nsfw_cnn:porn=${(nsfw.porn * 100).toInt()}%/sexy=${(nsfw.sexy * 100).toInt()}%/hentai=${(nsfw.hentai * 100).toInt()}%"
                )
            }
            hasHighVisualSexy = nsfw.sexy >= 0.72f && nsfw.neutral <= 0.24f
            hasExplicitAdjacentNsfw =
                (nsfw.porn >= 0.52f && nsfw.sexy >= 0.22f && nsfw.neutral <= 0.26f) ||
                    (nsfw.sexy >= 0.76f && nsfw.porn >= 0.16f && nsfw.neutral <= 0.18f)
            hasModerateNsfwVisual =
                nsfw.sexy >= 0.52f ||
                    nsfw.porn >= 0.36f ||
                    nsfw.combinedSexualScore >= 0.56f
        }

        if (multiFrame != null && multiFrame.distinctFramesAnalyzed >= 2) {
            val requiredMean = if (input.strictMode) 0.62f else 0.70f
            val consistentEnough = multiFrame.consistentProvocativeRatio >= 0.60f
            if (consistentEnough &&
                (multiFrame.confirmedProvocativeFrames >= 2 || multiFrame.meanSexyAndPornScore >= requiredMean)
            ) {
                hasMultiFrameProvocativeNsfw = true
                matchedSignals.add(
                    "multiframe_nsfw:${multiFrame.distinctFramesAnalyzed}f/prov=${multiFrame.confirmedProvocativeFrames}/mean=${(multiFrame.meanSexyAndPornScore * 100).toInt()}%"
                )
            }
        }

        // Note: VisualFrameFeatures skin pixel ratio is intentionally NOT counted as a sexual
        // corroboration signal or risk score booster to permanently eliminate skin-based false positives.

        val hasNonSkinVisualCorroboration =
            hasStrictIntimateApparel ||
                hasStrictBodyFocusLabel ||
                hasBodyFocusedFraming ||
                hasSuggestivePose ||
                hasProvocativeDanceMotion ||
                hasModerateNsfwVisual ||
                hasHighVisualSexy ||
                hasExplicitAdjacentNsfw ||
                hasMultiFrameProvocativeNsfw ||
                (hasContextApparel && (hasBodyFocusedFraming || hasSuggestivePose || hasStrongSexualizedText || hasSexualizedOcr)) ||
                (hasSexualizedDanceText && (hasDanceVisualCue || hasGeneralBodyFocus)) ||
                (hasStrongSexualizedText && hasGeneralBodyFocus)

        // 10. Multi-Signal Corroboration Gates (NO single `sexy` score, NO skin-only, NO clothing-only, NO normal-dance confusion!)

        // Gate 1: Sexualized Dance & Provocative Movement (distinct from normal/cultural dancing)
        val hasConfirmedSexualizedDance =
            (hasProvocativeDanceMotion && (hasModerateNsfwVisual || hasMultiFrameProvocativeNsfw || hasSuggestivePose || hasSexualizedDanceText || hasStrictIntimateApparel)) ||
                (hasSuggestivePose && (hasMultiFrameProvocativeNsfw || hasHighVisualSexy || hasSexualizedDanceText || (hasModerateNsfwVisual && (hasDanceVisualCue || hasBodyFocusedFraming || hasStrictIntimateApparel || hasContextApparel)))) ||
                (hasSexualizedDanceText && (hasDanceVisualCue || hasModerateNsfwVisual || hasMultiFrameProvocativeNsfw || hasSuggestivePose || hasGeneralBodyFocus))

        // Gate 2: Provocative Body-Focused Framing / Thirst-Trap Visual Presentation
        val hasConfirmedProvocativeFraming =
            hasBodyFocusedFraming && (
                hasMultiFrameProvocativeNsfw ||
                    hasHighVisualSexy ||
                    hasExplicitAdjacentNsfw ||
                    (hasModerateNsfwVisual && (hasSuggestivePose || hasStrictIntimateApparel || hasStrictBodyFocusLabel || hasContextApparel || hasStrongSexualizedText || hasUniversalAdultMarker)) ||
                    hasStrictIntimateApparel ||
                    hasStrictBodyFocusLabel ||
                    hasStrongSexualizedText ||
                    hasSexualizedOcr
                )

        // Gate 3: Sexualized Intimate Clothing Presentation (NEVER clothing alone or clothing+skin alone!)
        val hasConfirmedSexualizedClothing =
            hasStrictIntimateApparel && (
                hasStrictBodyFocusLabel ||
                    hasBodyFocusedFraming ||
                    hasSuggestivePose ||
                    hasStrongSexualizedText ||
                    hasSexualizedOcr ||
                    hasUniversalAdultMarker ||
                    hasMultiFrameProvocativeNsfw ||
                    (hasHighVisualSexy && !hasUprightOrAthleticPose && !hasBenignVisualScene)
                )

        // Gate 4: Explicit-Adjacent Visual + Secondary Cue OR Sustained Multi-Frame Close-Up Provocative Video
        // (Sustained multi-frame `sexy` alone is SUPPRESSED whenever upright/athletic pose or benign context is present!)
        val hasConfirmedMultiFrameSustainedProvocative =
            (hasMultiFrameProvocativeNsfw &&
                !hasUprightOrAthleticPose &&
                !hasBenignVisualScene &&
                ordinaryContextStrength < 0.40f &&
                (multiFrame?.meanSexyAndPornScore ?: 0f) >= if (input.strictMode) 0.64f else 0.74f) ||
                (hasExplicitAdjacentNsfw && (
                    hasMultiFrameProvocativeNsfw ||
                        hasBodyFocusedFraming ||
                        hasSuggestivePose ||
                        hasStrictIntimateApparel ||
                        hasStrictBodyFocusLabel ||
                        hasStrongSexualizedText ||
                        hasSexualizedOcr ||
                        hasUniversalAdultMarker
                    ))

        // Gate 5: Corroborated Card-Isolated Sexualized Text/OCR + Non-Skin Visual Evidence
        val hasConfirmedSexualTextPlusVisual =
            hasStrongSexualizedText && hasNonSkinVisualCorroboration

        // Gate 6: Universal Adult Marker (18+, 🔞, 18禁, 19금) + Non-Skin Visual Sexual Evidence
        val hasConfirmedAdultMarkerPlusVisual =
            hasUniversalAdultMarker && (
                hasStrictIntimateApparel ||
                    hasStrictBodyFocusLabel ||
                    hasBodyFocusedFraming ||
                    hasSuggestivePose ||
                    hasModerateNsfwVisual ||
                    hasMultiFrameProvocativeNsfw ||
                    (hasContextApparel && (hasBodyFocusedFraming || hasSuggestivePose || hasStrongSexualizedText))
                )

        // Gate 7: Multi-Cue Adult Promotional Preview / Funnel (thumbnails, 18+ spicy links, uncensored promos)
        val hasConfirmedAdultPromoFunnel =
            (hasAdultPreviewText && (hasStrongInfluencerFunnel || suggestiveHashtagCount >= 2 || hasSexualizedOcr || hasUniversalAdultMarker)) ||
                (hasStrongInfluencerFunnel && (strongEmojiHits >= 2 || suggestiveHashtagCount >= 2) &&
                    (hasUniversalAdultMarker || hasEroticText || hasSexualizedOcr))

        val isCorroborated =
            hasConfirmedSexualizedDance ||
                hasConfirmedProvocativeFraming ||
                hasConfirmedSexualizedClothing ||
                hasConfirmedMultiFrameSustainedProvocative ||
                hasConfirmedSexualTextPlusVisual ||
                hasConfirmedAdultMarkerPlusVisual ||
                hasConfirmedAdultPromoFunnel

        // 11. Symmetric Ordinary-Context Reconciliation:
        // - Strong ordinary visual+pose+domain context (`ordinaryContextStrength >= 0.50f`) protects
        //   gym, sports, swimming, beach, ordinary fashion, cultural dance, family, and medical videos
        //   from weak/ambiguous signals.
        // - Conversely, strong multi-signal sexual visual presentation OVERRIDES a single spoofed
        //   safe keyword like `#fitness`, `#fashion`, `#dance`, or `#education` (`ordinaryContextStrength < 0.50f`)
        //   and even overrides medical/safe text when genuine provocative dance/framing/funnels are proven!
        val hasStrongMultiSignalVisualOverride =
            (hasProvocativeDanceMotion && (hasModerateNsfwVisual || hasMultiFrameProvocativeNsfw)) ||
                (hasBodyFocusedFraming && (hasMultiFrameProvocativeNsfw || hasHighVisualSexy || hasExplicitAdjacentNsfw || hasStrictIntimateApparel || hasStrictBodyFocusLabel)) ||
                (hasSuggestivePose && (hasMultiFrameProvocativeNsfw || (hasHighVisualSexy && !hasBenignVisualScene) || (hasModerateNsfwVisual && (hasStrictIntimateApparel || hasStrictBodyFocusLabel)))) ||
                (hasStrictIntimateApparel && !hasMedicalOrAcademicContext && (hasStrictBodyFocusLabel || hasBodyFocusedFraming || hasSuggestivePose || hasStrongSexualizedText || hasSexualizedOcr)) ||
                (hasSexualizedDanceText && (hasDanceVisualCue || hasModerateNsfwVisual || hasMultiFrameProvocativeNsfw || hasSuggestivePose || hasProvocativeDanceMotion)) ||
                (hasConfirmedAdultPromoFunnel && !hasMedicalOrAcademicContext) ||
                ((hasStrongSexualizedText || hasSexualizedOcr) && (hasMultiFrameProvocativeNsfw || hasHighVisualSexy || hasBodyFocusedFraming || hasSuggestivePose || hasStrictIntimateApparel))

        if (ordinaryContextStrength >= 0.50f && !hasStrongMultiSignalVisualOverride) {
            return safeResult(
                reason = "Ordinary safe context protected against false positive",
                matchedSignals = matchedSignals,
                signature = signature
            )
        }

        if (!isCorroborated) {
            // Check whether this is a single borderline visual frame that should trigger rapid
            // follow-up re-analysis before any final decision (instead of false-blocking on Frame 1!).
            val isBorderlineVisualAwaitingReanalysis =
                ordinaryContextStrength < 0.50f &&
                    !hasUprightOrAthleticPose &&
                    (multiFrame == null || multiFrame.distinctFramesAnalyzed < 2) &&
                    (
                        hasHighVisualSexy ||
                            hasExplicitAdjacentNsfw ||
                            (nsfw != null && (nsfw.sexy >= 0.50f || nsfw.porn >= 0.34f || nsfw.hentai >= 0.42f)) ||
                            (hasBodyFocusedFraming && hasContextApparel) ||
                            (hasSuggestivePose && hasContextApparel)
                        )

            if (isBorderlineVisualAwaitingReanalysis) {
                matchedSignals.add("borderline_awaiting_reanalysis")
                return unknownAllowedResult(
                    reason = "Borderline single-frame signal — re-analyzing distinct frames before deciding",
                    matchedSignals = matchedSignals,
                    signature = signature,
                    needsBorderlineReanalysis = true
                )
            }

            // If benign context is present or zero weak signals matched -> SAFE;
            // if weak uncorroborated cue without safe context -> UNKNOWN (allowed).
            return if (ordinaryContextStrength >= 0.20f || matchedSignals.isEmpty()) {
                safeResult(
                    reason = "Safe content",
                    matchedSignals = matchedSignals,
                    signature = signature
                )
            } else {
                unknownAllowedResult(
                    reason = "Uncorroborated or weak signal (allowed)",
                    matchedSignals = matchedSignals,
                    signature = signature,
                    needsBorderlineReanalysis = false
                )
            }
        }

        // 12. Compute corroborated multi-signal score (NO skin ratio boost, NO sponsored boost!)
        var visualScore = 0f
        if (hasMultiFrameProvocativeNsfw) {
            visualScore = maxOf(visualScore, (multiFrame?.meanSexyAndPornScore ?: 0.72f).coerceAtLeast(0.68f))
        } else if (hasExplicitAdjacentNsfw) {
            visualScore = maxOf(visualScore, 0.70f)
        } else if (hasHighVisualSexy) {
            visualScore = maxOf(visualScore, 0.54f)
        } else if (hasModerateNsfwVisual) {
            visualScore += 0.42f
        }

        if (hasBodyFocusedFraming) visualScore += 0.34f
        if (hasSuggestivePose) visualScore += 0.34f
        if (hasProvocativeDanceMotion) visualScore += 0.38f
        if (hasStrictIntimateApparel) visualScore += 0.36f
        if (hasStrictBodyFocusLabel) visualScore += 0.34f
        if (hasContextApparel && (hasBodyFocusedFraming || hasSuggestivePose || hasStrongSexualizedText)) {
            visualScore += 0.22f
        }
        if (hasGeneralBodyFocus && (hasStrongSexualizedText || hasStrictIntimateApparel)) {
            visualScore += 0.22f
        }
        if (hasSexualizedDanceText && hasDanceVisualCue) visualScore += 0.32f

        var combinedScore = textScore.coerceAtMost(0.62f) + visualScore.coerceAtMost(0.92f)
        if (hasConfirmedSexualizedDance || hasConfirmedProvocativeFraming) {
            combinedScore = maxOf(combinedScore, 0.80f)
        }
        if (hasConfirmedSexualizedClothing || hasConfirmedSexualTextPlusVisual || hasConfirmedAdultMarkerPlusVisual) {
            combinedScore = maxOf(combinedScore, 0.74f)
        }
        if (hasConfirmedMultiFrameSustainedProvocative) {
            combinedScore = maxOf(combinedScore, if (input.strictMode) 0.78f else 0.70f)
        }
        if (hasConfirmedAdultPromoFunnel) {
            combinedScore = maxOf(combinedScore, 0.76f)
        }

        // Dampen slightly if non-zero ordinary context is present alongside non-explicit evidence
        if (ordinaryContextStrength >= 0.35f && !hasProvocativeDanceMotion && !hasBodyFocusedFraming) {
            combinedScore -= 0.08f
        }

        val finalScore = combinedScore.coerceIn(0f, 0.99f)
        val provocativeThreshold = if (input.strictMode) 0.72f else 0.86f
        val suggestiveThreshold = if (input.strictMode) 0.58f else 0.60f

        val riskCategory: ContentRiskCategory
        val legacyCategory: ContentCategory
        val riskLevel: ContentRiskLevel
        when {
            finalScore >= provocativeThreshold -> {
                riskCategory = ContentRiskCategory.PROVOCATIVE
                legacyCategory = ContentCategory.ADULT_OR_SEXUAL
                riskLevel = ContentRiskLevel.UNSAFE
            }
            finalScore >= suggestiveThreshold -> {
                riskCategory = ContentRiskCategory.SUGGESTIVE
                legacyCategory = ContentCategory.SUGGESTIVE
                riskLevel = ContentRiskLevel.SUSPICIOUS
            }
            else -> {
                riskCategory = ContentRiskCategory.UNKNOWN
                legacyCategory = ContentCategory.UNKNOWN
                riskLevel = ContentRiskLevel.SAFE
            }
        }

        val resolvedSignalCategory = when {
            riskCategory == ContentRiskCategory.SAFE -> ContentSignalCategory.SAFE_CONTEXT
            riskCategory == ContentRiskCategory.UNKNOWN -> ContentSignalCategory.UNKNOWN_UNVERIFIED
            hasConfirmedSexualizedDance -> ContentSignalCategory.SEXUALIZED_DANCE_POSE
            hasConfirmedAdultPromoFunnel || hasAdultPreviewText -> ContentSignalCategory.ADULT_THUMBNAIL_PREVIEW
            primaryCategory != ContentSignalCategory.SAFE_CONTEXT -> primaryCategory
            hasBodyFocusedFraming || hasStrictIntimateApparel || hasStrictBodyFocusLabel || (nsfw?.porn ?: 0f) >= 0.45f ->
                ContentSignalCategory.NUDITY_INTIMATE_EXPOSURE
            else -> ContentSignalCategory.EROTIC_SUGGESTIVE
        }

        val reason = when (riskCategory) {
            ContentRiskCategory.SAFE -> "Safe content"
            ContentRiskCategory.UNKNOWN -> "Uncertain content signals (unknown — allowed)"
            ContentRiskCategory.SUGGESTIVE -> "${resolvedSignalCategory.displayName} (Corroborated suggestive)"
            ContentRiskCategory.PROVOCATIVE -> "${resolvedSignalCategory.displayName} (Multi-signal provocative blocked)"
            ContentRiskCategory.EXPLICIT_ADULT -> "${resolvedSignalCategory.displayName} (Explicit adult blocked)"
        }

        return AiClassificationResult(
            category = legacyCategory,
            riskLevel = riskLevel,
            confidenceScore = finalScore,
            primaryCategory = resolvedSignalCategory,
            reason = reason,
            matchedSignals = matchedSignals,
            contentSignature = signature,
            riskCategory = riskCategory,
            needsBorderlineReanalysis = false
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
                return explicitAdultResult(
                    confidenceScore = 0.99f,
                    primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                    reason = "Blocked adult/proxy domain (${domainMatch.matchedRule})",
                    matchedSignals = listOf("domain:${domainMatch.matchedRule}"),
                    signature = signature
                )
            }
            val urlLower = rawUrl.lowercase(Locale.US)
            if (REDIRECT_LINK_DOMAINS.any { urlLower.contains(it) }) {
                val explicitPromoHit = EXPLICIT_ADULT_REDIRECT_CONTEXT.firstOrNull { combinedLower.contains(it) }
                if (explicitPromoHit != null) {
                    return explicitAdultResult(
                        confidenceScore = 0.94f,
                        primaryCategory = ContentSignalCategory.BYPASS_REDIRECT,
                        reason = "Adult redirect promotion ($explicitPromoHit)",
                        matchedSignals = listOf("adult_redirect_link", "promo:$explicitPromoHit"),
                        signature = signature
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
                return explicitAdultResult(
                    confidenceScore = 0.98f,
                    primaryCategory = ContentSignalCategory.EXPLICIT_ADULT,
                    reason = "Adult search query (${queryMatch.matchedRule})",
                    matchedSignals = listOf("search_query:${queryMatch.matchedRule}"),
                    signature = signature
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
                return explicitAdultResult(
                    confidenceScore = 0.98f,
                    primaryCategory = ContentSignalCategory.EXPLICIT_ADULT,
                    reason = "Sexually explicit signal (${explicitMatch.matchedRule})",
                    matchedSignals = listOf("explicit:${explicitMatch.matchedRule}"),
                    signature = signature
                )
            }
        }

        // 4. Unambiguous explicit sexualized ad copy (independent of sponsored badge)
        if (combinedLower.length >= 6) {
            val variants = ContentFilterEngine.buildBypassNormalizedVariants(combinedLower)
            for (variant in variants) {
                for (adTerm in SEXUALIZED_AD_TERMS) {
                    if (variant.contains(adTerm)) {
                        return explicitAdultResult(
                            confidenceScore = 0.95f,
                            primaryCategory = ContentSignalCategory.SEXUALIZED_AD_RECOMMENDATION,
                            reason = "Explicit sexualized advertisement ($adTerm)",
                            matchedSignals = listOf("sexualized_ad:$adTerm"),
                            signature = signature
                        )
                    }
                }
            }
        }

        return null
    }

    /**
     * Tier 0b: Unmistakable explicit nudity or pornographic imagery detected by the offline
     * LiteRT MobileNetV2 NSFW CNN. Runs before safe-context checks so explicit nudity cannot
     * bypass protection via `#fitness`, `#fashion`, or `#education`.
     */
    private fun evaluateUnmistakableExplicitVisualNsfw(
        nsfw: NsfwModelScores?,
        multiFrame: MultiFrameVisualEvidence?,
        signature: String
    ): AiClassificationResult? {
        if (nsfw == null && multiFrame == null) return null

        val pornScore = nsfw?.porn ?: 0f
        val hentaiScore = nsfw?.hentai ?: 0f
        val neutralScore = nsfw?.neutral ?: 0f
        val explicitSum = pornScore + hentaiScore

        val isSingleFrameExplicit =
            (pornScore >= 0.72f && neutralScore <= 0.26f) ||
                (hentaiScore >= 0.78f && neutralScore <= 0.24f) ||
                (explicitSum >= 0.80f && neutralScore <= 0.22f)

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

        return explicitAdultResult(
            confidenceScore = peakConfidence,
            primaryCategory = signalCategory,
            reason = "On-device visual nudity / explicit sexual content detected",
            matchedSignals = signals,
            signature = signature
        )
    }

    /**
     * Visual-only evaluation used when Accessibility per-card text association failed
     * (`hasReliableCardAssociation == false`). Completely ignores all unassociated screen text,
     * NEVER blocks from a single `sexy` score alone, and requires either unmistakable explicit
     * nudity or multi-signal visual corroboration (pose/framing/motion + multi-frame NSFW).
     */
    private fun evaluateVisualOnlyUnassociated(
        nsfw: NsfwModelScores?,
        pose: PoseFramingSignals?,
        multiFrame: MultiFrameVisualEvidence?,
        imageLabels: List<Pair<String, Float>>,
        strictMode: Boolean,
        signature: String
    ): AiClassificationResult {
        evaluateUnmistakableExplicitVisualNsfw(nsfw, multiFrame, signature)?.let { return it }

        val hasBenignVisualScene = imageLabels.any { (label, conf) ->
            conf >= 0.58f && label.lowercase(Locale.US) in SAFE_IMAGE_LABELS
        }
        val hasUprightPose = (pose?.isUprightNeutralOrAthletic == true) ||
            ((multiFrame?.repeatedAthleticUprightFrames ?: 0) >= 2)
        val hasBodyFocused = (pose?.isHeadExcludedTorsoCrop == true) ||
            ((pose?.bodyFocusedFramingScore ?: 0f) >= 0.60f) ||
            ((multiFrame?.repeatedBodyFocusedFrames ?: 0) >= 2)
        val hasSuggestivePose = (pose?.isBentOverOrArchedPose == true) ||
            ((pose?.suggestivePoseScore ?: 0f) >= 0.60f) ||
            ((multiFrame?.repeatedSuggestivePoseFrames ?: 0) >= 2)
        val hasProvocativeMotion = (multiFrame?.poseMotionOscillationScore ?: 0f) >= 0.58f
        val hasStrictIntimate = imageLabels.any { (label, conf) ->
            conf >= 0.65f && label.lowercase(Locale.US) in STRICT_INTIMATE_APPAREL_LABELS
        }

        val multiFrameProvocative = multiFrame != null &&
            multiFrame.distinctFramesAnalyzed >= 2 &&
            multiFrame.consistentProvocativeRatio >= 0.60f &&
            (multiFrame.confirmedProvocativeFrames >= 2 || multiFrame.meanSexyAndPornScore >= if (strictMode) 0.64f else 0.72f)

        val highSexy = nsfw != null && nsfw.sexy >= 0.72f && nsfw.neutral <= 0.22f
        val moderateNsfw = nsfw != null && (nsfw.sexy >= 0.52f || nsfw.porn >= 0.36f)

        val corroboratedVisualProvocative =
            (hasProvocativeMotion && (moderateNsfw || multiFrameProvocative)) ||
                (hasBodyFocused && (highSexy || multiFrameProvocative || hasStrictIntimate)) ||
                (hasSuggestivePose && (multiFrameProvocative || (highSexy && !hasBenignVisualScene))) ||
                (multiFrameProvocative && !hasUprightPose && !hasBenignVisualScene)

        if (corroboratedVisualProvocative) {
            val score = maxOf(
                nsfw?.combinedSexualScore ?: 0f,
                multiFrame?.meanSexyAndPornScore ?: 0f,
                0.78f
            ).coerceIn(0f, 0.99f)
            val riskLevel = if (strictMode || score >= 0.84f) ContentRiskLevel.UNSAFE else ContentRiskLevel.SUSPICIOUS
            val riskCat = if (riskLevel == ContentRiskLevel.UNSAFE) ContentRiskCategory.PROVOCATIVE else ContentRiskCategory.SUGGESTIVE
            val legacyCat = if (riskLevel == ContentRiskLevel.UNSAFE) ContentCategory.ADULT_OR_SEXUAL else ContentCategory.SUGGESTIVE
            val signals = buildList {
                if (nsfw != null) add("nsfw_viewport:porn=${(nsfw.porn * 100).toInt()}%/sexy=${(nsfw.sexy * 100).toInt()}%")
                if (multiFrameProvocative) add("multiframe_viewport:${multiFrame.confirmedProvocativeFrames}/${multiFrame.distinctFramesAnalyzed}f")
                if (hasBodyFocused) add("pose_body_focused")
                if (hasSuggestivePose) add("pose_suggestive")
                if (hasProvocativeMotion) add("motion_provocative_dance")
            }
            return AiClassificationResult(
                category = legacyCat,
                riskLevel = riskLevel,
                confidenceScore = score,
                primaryCategory = if (hasProvocativeMotion || hasSuggestivePose) {
                    ContentSignalCategory.SEXUALIZED_DANCE_POSE
                } else {
                    ContentSignalCategory.EROTIC_SUGGESTIVE
                },
                reason = "On-device multi-signal visual provocative content detected",
                matchedSignals = signals,
                contentSignature = signature,
                riskCategory = riskCat,
                needsBorderlineReanalysis = false
            )
        }

        val needsFollowUp = !hasUprightPose && !hasBenignVisualScene &&
            nsfw != null && (nsfw.sexy >= 0.50f || nsfw.porn >= 0.34f)
        return unknownAllowedResult(
            reason = if (needsFollowUp) {
                "Unassociated viewport borderline frame — awaiting follow-up verification"
            } else {
                "Unreliable per-card association; refusing to block from unrelated screen text"
            },
            matchedSignals = listOf("unassociated_screen_text"),
            signature = signature,
            needsBorderlineReanalysis = needsFollowUp
        )
    }

    private fun explicitAdultResult(
        confidenceScore: Float,
        primaryCategory: ContentSignalCategory,
        reason: String,
        matchedSignals: List<String>,
        signature: String
    ): AiClassificationResult {
        return AiClassificationResult(
            category = ContentCategory.ADULT_OR_SEXUAL,
            riskLevel = ContentRiskLevel.UNSAFE,
            confidenceScore = confidenceScore,
            primaryCategory = primaryCategory,
            reason = reason,
            matchedSignals = matchedSignals,
            contentSignature = signature,
            riskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            needsBorderlineReanalysis = false
        )
    }

    private fun safeResult(
        reason: String,
        matchedSignals: List<String>,
        signature: String
    ): AiClassificationResult {
        return AiClassificationResult(
            category = ContentCategory.SAFE,
            riskLevel = ContentRiskLevel.SAFE,
            confidenceScore = 0.05f,
            primaryCategory = ContentSignalCategory.SAFE_CONTEXT,
            reason = reason,
            matchedSignals = matchedSignals,
            contentSignature = signature,
            riskCategory = ContentRiskCategory.SAFE,
            needsBorderlineReanalysis = false
        )
    }

    private fun unknownAllowedResult(
        reason: String,
        matchedSignals: List<String>,
        signature: String,
        needsBorderlineReanalysis: Boolean = false
    ): AiClassificationResult {
        return AiClassificationResult(
            category = ContentCategory.UNKNOWN,
            riskLevel = ContentRiskLevel.SAFE,
            confidenceScore = 0f,
            primaryCategory = ContentSignalCategory.UNKNOWN_UNVERIFIED,
            reason = reason,
            matchedSignals = matchedSignals,
            contentSignature = signature,
            riskCategory = ContentRiskCategory.UNKNOWN,
            needsBorderlineReanalysis = needsBorderlineReanalysis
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

    /**
     * Domain-specific ordinary safe context terms (medical, educational, Islamic, sports,
     * cultural dancing, family, news, documentaries).
     */
    private val STRONG_SAFE_DOMAIN_TERMS = setOf(
        // Medical, health & educational anatomy
        "medical", "doctor", "hospital", "clinic", "dermatology", "dermatologist",
        "anatomy", "human anatomy", "physiology", "biology", "science", "surgery", "clinical",
        "lecture", "educational", "classroom", "university", "study",
        "homework", "nursing", "first aid", "cpr", "breastfeeding", "newborn", "baby",
        "parenting", "family", "kids", "pediatric", "pregnancy", "maternity", "skincare",
        "sunscreen", "eczema", "rash", "physio", "physiotherapy", "physical therapy", "rehab",
        "medical student", "health tips", "medicine", "coding", "programming",
        // Islamic & religious content
        "quran", "quraan", "islamic", "islam", "masjid", "mosque", "hadith", "sunnah",
        "nasheed", "dua", "ramadan", "ramzan", "halal", "imam", "sheikh", "mufti", "hijab",
        "tafsir", "bayan", "naat", "tilawat", "namaz", "salah", "allah", "surah", "deen",
        "dawah", "umrah", "hajj", "islamic lecture", "islamic reminder", "islamic scholar",
        // Sports & athletic events
        "sports", "calisthenics", "bodybuilding", "weightlifting", "deadlift", "squats",
        "crossfit", "abs workout", "athlete", "coach",
        "football", "cricket", "basketball", "soccer", "tennis", "badminton", "volleyball",
        "athletics", "running", "cycling", "swimming", "swimming competition", "swimmer",
        "olympics", "marathon", "triathlon", "boxing", "boxing match", "wrestling",
        "wrestling championship", "mma", "ufc", "karate", "taekwondo", "gymnastics",
        "tournament", "match highlights", "goal", "wicket", "batting", "bowling",
        // Normal / cultural / non-sexual dancing
        "ballet", "choreography", "folk dance", "wedding dance", "mehndi dance", "bhangra",
        "kathak", "classical dance", "salsa", "hip hop dance", "breakdance", "zumba",
        "dance tutorial", "dance class", "dance rehearsal", "stage performance", "cultural dance",
        "traditional dance",
        // Normal clothing / modest fashion / portraits
        "streetwear", "studio portrait", "makeup tutorial", "hairstyle", "wardrobe",
        "modest fashion", "casual outfit", "saree", "kurta", "shalwar", "kameez",
        // Normal entertainment, comedy, news & everyday lifestyle
        "comedy", "standup", "stand-up", "funny", "prank", "skit", "meme", "parody", "humor",
        "laugh", "sitcom", "cartoon", "gaming", "gameplay", "esports", "podcast", "interview",
        "movie review", "trailer", "cooking", "recipe", "foodie", "street food", "travel",
        "museum", "sculpture", "renaissance art", "documentary", "news", "news report",
        "breaking news", "journalism", "headline", "weather", "tech review", "unboxing"
    )

    /**
     * Generic safe words frequently abused as disguise hashtags by thirst-trap/provocative videos.
     * They provide mild false-positive dampening (+0.20) ONLY and NEVER override strong multi-signal
     * sexual visuals!
     */
    private val GENERIC_SPOOFABLE_SAFE_TERMS = setOf(
        "gym", "workout", "fitness", "cardio", "exercise", "training", "yoga", "pilates",
        "fashion", "lookbook", "ootd", "outfit", "summer outfit", "portrait", "makeup",
        "dance", "tutorial", "education", "beach", "summer"
    )

    private val MEDICAL_OR_ACADEMIC_TERMS = setOf(
        "medical", "doctor", "hospital", "clinic", "dermatology", "dermatologist",
        "anatomy", "human anatomy", "physiology", "biology", "surgery", "clinical",
        "lecture", "classroom", "university", "nursing", "first aid", "cpr",
        "breastfeeding", "pediatric", "physiotherapy", "medical student", "documentary"
    )

    private val MEDICAL_OR_ACADEMIC_IMAGE_LABELS = setOf(
        "classroom", "hospital", "doctor", "medical", "library", "book", "lecture", "museum"
    )

    private val SAFE_IMAGE_LABELS = setOf(
        "classroom", "hospital", "doctor", "medical", "baby", "infant", "family", "child",
        "book", "library", "lecture", "stadium", "food", "meal", "plant", "mountain",
        "building", "architecture", "car", "vehicle", "computer", "laptop", "cat", "dog",
        "sports", "gym", "fitness", "barbell", "dumbbell", "basketball", "football", "cricket",
        "soccer", "ball", "bicycle", "running", "swimming", "swimming pool", "pool", "beach",
        "mosque", "microphone", "musical instrument", "stage", "kitchen", "cooking",
        "nature", "landscape", "museum", "shirt", "jacket", "suit", "jeans", "coat"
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

    private val EXPLICIT_ADULT_REDIRECT_CONTEXT = setOf(
        "18+", "spicy link", "spicy content", "exclusive 18+", "uncensored", "onlyf",
        "fansly", "fanvue", "vip fans", "private show", "adult content", "nsfw",
        "naughty", "blue site", "full uncensored"
    )

    private val STRONG_PROVOCATIVE_EMOJIS = setOf(
        "💦", "🍑", "👙", "🔞", "🥵", "🤤", "😈", "🍒"
    )

    private val STRONG_ADULT_FUNNEL_CUES = setOf(
        "fanvue", "fansly", "onlyf", "vip page", "spicy page", "spicy content",
        "exclusive 18+", "18+ link", "bikini model", "lingerie model",
        "dm for paid", "my secret link", "uncut video", "blue link", "private show"
    )

    private val STRICT_INTIMATE_APPAREL_LABELS = setOf(
        "lingerie", "underwear", "brassiere", "undergarment", "active undergarments",
        "garter", "corset", "thong", "bodysuit"
    )

    private val CONTEXT_DEPENDENT_APPAREL_LABELS = setOf(
        "bikini", "swimwear", "swimsuit", "maillot", "miniskirt"
    )

    private val STRICT_BODY_FOCUS_LABELS = setOf(
        "cleavage", "pin-up"
    )

    private val GENERAL_BODY_FOCUS_LABELS = setOf(
        "abdomen", "navel", "waist", "thigh", "chest", "barechested"
    )

    private val DANCE_VISUAL_LABELS = setOf(
        "dance", "pole", "performing arts"
    )
}
