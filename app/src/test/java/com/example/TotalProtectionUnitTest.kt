package com.example

import com.example.engine.ContentFilterEngine
import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.ContentCategory
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.VisionRuntimeState
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.protection.LayerHealthState
import com.example.engine.protection.MasterProtectionHeadline
import com.example.engine.protection.PermissionStep
import com.example.engine.protection.ProtectionCooldownManager
import com.example.engine.protection.ProtectionEnvironmentSnapshot
import com.example.engine.protection.ProtectionStatusManager
import com.example.engine.protection.RepairAction
import com.example.service.AegisVpnService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class TotalProtectionUnitTest {

    @Before
    fun resetTestState() {
        AegisVpnService.resetTelemetryForTests()
        ContentFilterEngine.updateSnapshot(
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            customRules = emptyList(),
            enabledPlatforms = setOf("instagram", "facebook", "tiktok", "youtube", "snapchat", "reddit", "x", "chrome"),
            strictLockArmed = false,
            permanentLockArmed = false,
            totalProtectionArmed = false,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true
        )
    }

    private fun baseAllReadyEnv(sdkInt: Int = 34): ProtectionEnvironmentSnapshot {
        return ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = true,
            setupInitiated = true,
            sdkInt = sdkInt,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnStarting = false,
            vpnRunning = true,
            vpnInterfaceEstablished = true,
            dnsOperational = true,
            lastVpnError = null,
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
            visualSamplingSupported = sdkInt >= 30,
            visualAnalysisState = if (sdkInt >= 30) VisionRuntimeState.ACTIVE else VisionRuntimeState.UNAVAILABLE,
            lastVisualAnalysisError = null,
            antiBypassActive = true
        )
    }

    @Test
    fun verifiedTotalProtectionActiveOnlyWhenEveryPermissionAndServiceIsWorking() {
        val status = ProtectionStatusManager.evaluate(baseAllReadyEnv())
        assertEquals(MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE, status.headline)
        assertTrue(status.isTotalProtectionActive)
        assertTrue(status.missingPermissions.isEmpty())
        assertTrue(status.failedLayers.isEmpty())
        assertEquals(5, status.activeLayerCount)
        assertTrue(status.layers.all { it.state == LayerHealthState.ACTIVE })
    }

    @Test
    fun sequentialMissingPermissionsOrderAndNeverRepeatsGrantedSteps() {
        val zeroPermEnv = baseAllReadyEnv(sdkInt = 34).copy(
            totalProtectionEnabled = false,
            setupInitiated = false,
            notificationGranted = false,
            vpnConsentGranted = false,
            vpnRunning = false,
            vpnInterfaceEstablished = false,
            accessibilitySettingEnabled = false,
            accessibilityServiceConnected = false,
            deviceAdminActive = false,
            batteryOptimizationIgnored = false,
            mediaLibraryPermissionGranted = false,
            vpnDesiredActive = false
        )
        assertEquals(
            listOf(
                PermissionStep.NOTIFICATIONS,
                PermissionStep.VPN_CONSENT,
                PermissionStep.ACCESSIBILITY,
                PermissionStep.DEVICE_ADMIN,
                PermissionStep.BATTERY_OPTIMIZATION,
                PermissionStep.MEDIA_LIBRARY
            ),
            ProtectionStatusManager.computeMissingPermissions(zeroPermEnv)
        )
        val initialStatus = ProtectionStatusManager.evaluate(zeroPermEnv)
        assertEquals(MasterProtectionHeadline.READY_TO_PROTECT, initialStatus.headline)
        assertEquals("ONE-TAP TOTAL PROTECTION", initialStatus.primaryCtaLabel)
        assertFalse(initialStatus.isTotalProtectionActive)

        // Grant Notifications + VPN -> next step jumps straight to ACCESSIBILITY, never repeating Notifications/VPN
        val afterTwoGranted = zeroPermEnv.copy(
            setupInitiated = true,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnRunning = true,
            vpnInterfaceEstablished = true,
            vpnDesiredActive = true
        )
        val missingAfterTwo = ProtectionStatusManager.computeMissingPermissions(afterTwoGranted)
        assertEquals(
            listOf(
                PermissionStep.ACCESSIBILITY,
                PermissionStep.DEVICE_ADMIN,
                PermissionStep.BATTERY_OPTIMIZATION,
                PermissionStep.MEDIA_LIBRARY
            ),
            missingAfterTwo
        )
        val midStatus = ProtectionStatusManager.evaluate(afterTwoGranted)
        assertEquals(MasterProtectionHeadline.COMPLETE_PROTECTION_SETUP, midStatus.headline)
        assertEquals(PermissionStep.ACCESSIBILITY, midStatus.nextMissingPermission)
        assertFalse(midStatus.isTotalProtectionActive)

        // Android 12 (API 32) skips POST_NOTIFICATIONS cleanly
        val api32Missing = ProtectionStatusManager.computeMissingPermissions(
            zeroPermEnv.copy(sdkInt = 32)
        )
        assertFalse(PermissionStep.NOTIFICATIONS in api32Missing)
        assertEquals(PermissionStep.VPN_CONSENT, api32Missing.first())
    }

    @Test
    fun savedVideoLibraryPermissionIsExplicitlyReportedAsMissing() {
        val status = ProtectionStatusManager.computeMissingPermissions(
            baseAllReadyEnv().copy(mediaLibraryPermissionGranted = false)
        )
        assertEquals(listOf(PermissionStep.MEDIA_LIBRARY), status)
    }

    @Test
    fun statusManagerReportsAllFiveExactStatesAndNeverFakesActiveOnFailureOrUnavailable() {
        // 1. STARTING: VPN service is launching TUN interface
        val startingStatus = ProtectionStatusManager.evaluate(
            baseAllReadyEnv().copy(
                vpnStarting = true,
                vpnRunning = false,
                vpnInterfaceEstablished = false
            )
        )
        assertFalse(startingStatus.isTotalProtectionActive)
        assertEquals(
            LayerHealthState.STARTING,
            startingStatus.layers.first { it.id == ProtectionStatusManager.LAYER_DNS_VPN }.state
        )
        assertEquals("STARTING PROTECTION...", startingStatus.primaryCtaLabel)

        // 2. FAILED: VPN service stopped OR interface not established
        val vpnStoppedStatus = ProtectionStatusManager.evaluate(
            baseAllReadyEnv().copy(vpnRunning = false, vpnInterfaceEstablished = false)
        )
        assertFalse(vpnStoppedStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, vpnStoppedStatus.headline)
        assertEquals(RepairAction.RESTART_VPN, vpnStoppedStatus.firstRepairAction)
        assertEquals(
            LayerHealthState.FAILED,
            vpnStoppedStatus.layers.first { it.id == ProtectionStatusManager.LAYER_DNS_VPN }.state
        )

        // 3. FAILED: Upstream DNS failing despite VPN interface established
        val dnsBrokenStatus = ProtectionStatusManager.evaluate(
            baseAllReadyEnv().copy(
                dnsOperational = false,
                lastVpnError = "Upstream DNS queries failing"
            )
        )
        assertFalse(dnsBrokenStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, dnsBrokenStatus.headline)
        assertEquals(
            LayerHealthState.FAILED,
            dnsBrokenStatus.layers.first { it.id == ProtectionStatusManager.LAYER_DNS_VPN }.state
        )

        // 4. FAILED: Accessibility enabled in Settings, but OS killed/unbound the service
        val accUnboundStatus = ProtectionStatusManager.evaluate(
            baseAllReadyEnv().copy(accessibilityServiceConnected = false)
        )
        assertFalse(accUnboundStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, accUnboundStatus.headline)
        assertEquals(
            LayerHealthState.FAILED,
            accUnboundStatus.layers.first { it.id == ProtectionStatusManager.LAYER_ACCESSIBILITY }.state
        )
        assertEquals(
            LayerHealthState.FAILED,
            accUnboundStatus.layers.first { it.id == ProtectionStatusManager.LAYER_AI_SOCIAL }.state
        )

        // 5. FAILED: On-device Visual Analyzer runtime failures reported honestly
        val visionFailedStatus = ProtectionStatusManager.evaluate(
            baseAllReadyEnv().copy(
                visualAnalysisState = VisionRuntimeState.FAILED,
                lastVisualAnalysisError = "ML Kit OCR and Image Labeling both failed"
            )
        )
        assertFalse(visionFailedStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, visionFailedStatus.headline)
        assertEquals(
            LayerHealthState.FAILED,
            visionFailedStatus.layers.first { it.id == ProtectionStatusManager.LAYER_AI_SOCIAL }.state
        )

        // 6. UNAVAILABLE: API < 30 or screenshot capability unavailable -> never falsely ACTIVE
        val visionUnavailableStatus = ProtectionStatusManager.evaluate(
            baseAllReadyEnv(sdkInt = 29)
        )
        assertFalse(visionUnavailableStatus.isTotalProtectionActive)
        assertEquals(MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION, visionUnavailableStatus.headline)
        assertEquals(
            LayerHealthState.UNAVAILABLE,
            visionUnavailableStatus.layers.first { it.id == ProtectionStatusManager.LAYER_AI_SOCIAL }.state
        )
    }

    @Test
    fun dnsFirewallPipelineBlocksAdultDomainsForwardsAllowedAndLogsUpstreamFailures() {
        // 1. Blocked adult domain over IPv4 -> instant NXDOMAIN (RCODE = 3)
        val blockedIpv4Packet = buildTestIpv4UdpDnsQuery("pornhub.com")
        val blockedResult = AegisVpnService.processDnsPacket(
            packetBytes = blockedIpv4Packet,
            length = blockedIpv4Packet.size,
            forwardUpstream = { throw AssertionError("Blocked domain must never be forwarded upstream") }
        )
        assertEquals(AegisVpnService.DnsPacketDisposition.BLOCKED_NXDOMAIN, blockedResult.disposition)
        assertEquals("pornhub.com", blockedResult.domain)
        assertNotNull(blockedResult.responsePacket)
        // Verify DNS RCODE == 3 (NXDOMAIN) at IP header (20) + UDP header (8) + DNS flags byte 3
        val nxRcode = blockedResult.responsePacket!![20 + 8 + 3].toInt() and 0x0F
        assertEquals(3, nxRcode)
        assertEquals(1L, AegisVpnService.dnsRequestsReceived.value)
        assertEquals(1L, AegisVpnService.dnsRequestsBlocked.value)

        // 2. Allowed clean domain over IPv4 -> forwarded upstream & returned
        val allowedIpv4Packet = buildTestIpv4UdpDnsQuery("wikipedia.org")
        val forwardedResult = AegisVpnService.processDnsPacket(
            packetBytes = allowedIpv4Packet,
            length = allowedIpv4Packet.size,
            forwardUpstream = { queryPayload ->
                queryPayload.copyOf().apply {
                    this[2] = (this[2].toInt() or 0x80).toByte() // QR = 1 response
                    this[3] = 0x80.toByte() // NOERROR
                }
            }
        )
        assertEquals(AegisVpnService.DnsPacketDisposition.FORWARDED, forwardedResult.disposition)
        assertEquals("wikipedia.org", forwardedResult.domain)
        assertNotNull(forwardedResult.responsePacket)
        assertEquals(2L, AegisVpnService.dnsRequestsReceived.value)
        assertEquals(1L, AegisVpnService.dnsRequestsForwarded.value)

        // 3. Upstream failure on allowed domain -> UPSTREAM_FAILED & error counter incremented
        val failingPacket = buildTestIpv4UdpDnsQuery("example.org")
        val failedResult = AegisVpnService.processDnsPacket(
            packetBytes = failingPacket,
            length = failingPacket.size,
            forwardUpstream = { null }
        )
        assertEquals(AegisVpnService.DnsPacketDisposition.UPSTREAM_FAILED, failedResult.disposition)
        assertNotNull(failedResult.responsePacket)
        val servFailRcode = failedResult.responsePacket!![20 + 8 + 3].toInt() and 0x0F
        assertEquals(2, servFailRcode) // SERVFAIL is returned instead of silently dropping the request.
        assertEquals(3L, AegisVpnService.dnsRequestsReceived.value)
        assertEquals(1L, AegisVpnService.dnsErrorsCount.value)

        // 4. Blocked adult domain over IPv6 -> instant NXDOMAIN
        val blockedIpv6Packet = buildTestIpv6UdpDnsQuery("xvideos.com")
        val blockedIpv6Result = AegisVpnService.processDnsPacket(
            packetBytes = blockedIpv6Packet,
            length = blockedIpv6Packet.size,
            forwardUpstream = { throw AssertionError("Blocked IPv6 domain must never be forwarded") }
        )
        assertEquals(AegisVpnService.DnsPacketDisposition.BLOCKED_NXDOMAIN, blockedIpv6Result.disposition)
        assertEquals("xvideos.com", blockedIpv6Result.domain)
        assertEquals(2L, AegisVpnService.dnsRequestsBlocked.value)
    }

    @Test
    fun socialClassifierDistinguishesSafeAdultSuggestiveAndUnknownHonestly() {
        // 1. SAFE: Educational / medical context even with moderate skin ratio
        val medicalSafe = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                captionText = "Dermatology lecture: skin care tutorial and anatomy biology study",
                visualFeatures = VisualFrameFeatures(
                    skinPixelRatio = 0.45f,
                    centralSkinClusterRatio = 0.50f,
                    averageLuma = 0.6f,
                    frameHash = 11L,
                    mediaViewportSkinRatio = 0.48f,
                    peakGridCellSkinRatio = 0.55f
                ),
                strictMode = true
            )
        )
        assertEquals(ContentCategory.SAFE, medicalSafe.category)
        assertEquals(ContentRiskLevel.SAFE, medicalSafe.riskLevel)

        // 2. ADULT_OR_SEXUAL: Explicit search query or explicit caption
        val explicitSearch = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                searchQuery = "hardcore porn videos",
                strictMode = true
            )
        )
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, explicitSearch.category)
        assertEquals(ContentRiskLevel.UNSAFE, explicitSearch.riskLevel)

        // 3a. Skin exposure alone on a normal beach vlog MUST ALLOW (never concealed or blocked)
        val skinOnly = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "tiktok",
                captionText = "Beach vlog afternoon walk",
                visualFeatures = VisualFrameFeatures(
                    skinPixelRatio = 0.44f,
                    centralSkinClusterRatio = 0.55f,
                    averageLuma = 0.65f,
                    frameHash = 22L,
                    mediaViewportSkinRatio = 0.50f,
                    peakGridCellSkinRatio = 0.68f
                ),
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, skinOnly.riskLevel)

        // 3b. Corroborated suggestive content in balanced mode -> SUGGESTIVE / SUSPICIOUS
        val corroboratedSuggestive = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "Watch this lingerie try on",
                imageLabels = listOf("Lingerie" to 0.74f),
                strictMode = false
            )
        )
        assertEquals(ContentCategory.SUGGESTIVE, corroboratedSuggestive.category)
        assertEquals(ContentRiskLevel.SUSPICIOUS, corroboratedSuggestive.riskLevel)

        // 4. Corroborated intimate apparel + sexualized body framing -> ADULT_OR_SEXUAL
        val corroborated = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                captionText = "New reel",
                imageLabels = listOf("lingerie" to 0.90f, "cleavage" to 0.78f),
                visualFeatures = VisualFrameFeatures(
                    skinPixelRatio = 0.44f,
                    centralSkinClusterRatio = 0.55f,
                    averageLuma = 0.65f,
                    frameHash = 23L,
                    mediaViewportSkinRatio = 0.50f,
                    peakGridCellSkinRatio = 0.68f
                ),
                strictMode = true
            )
        )
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, corroborated.category)
        assertEquals(ContentRiskLevel.UNSAFE, corroborated.riskLevel)

        // 5. UNKNOWN: Inaccessible / encrypted / empty screen layout -> honestly UNKNOWN (no false block)
        val unknownInaccessible = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "snapchat",
                isContentInaccessible = true,
                strictMode = true
            )
        )
        assertEquals(ContentCategory.UNKNOWN, unknownInaccessible.category)
        assertEquals(ContentRiskLevel.SAFE, unknownInaccessible.riskLevel)

        val unknownEmpty = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "reddit",
                captionText = "",
                strictMode = true
            )
        )
        assertEquals(ContentCategory.UNKNOWN, unknownEmpty.category)
        assertEquals(ContentRiskLevel.SAFE, unknownEmpty.riskLevel)
    }

    @Test
    fun validatedActivationPlanRefusesEnablingSettingsWhenRequiredPermissionsMissing() {
        val noVpnPlan = ProtectionStatusManager.buildValidatedActivationPlan(
            baseAllReadyEnv().copy(
                vpnConsentGranted = false,
                vpnRunning = false,
                vpnInterfaceEstablished = false
            )
        )
        assertFalse(noVpnPlan.canEnableDnsAndSafeSearch)
        assertFalse(noVpnPlan.canEnableVpnDesiredActive)
        assertTrue(noVpnPlan.canEnableAiAndFeedShields)

        val noAccPlan = ProtectionStatusManager.buildValidatedActivationPlan(
            baseAllReadyEnv().copy(
                accessibilitySettingEnabled = false,
                accessibilityServiceConnected = false
            )
        )
        assertFalse(noAccPlan.canEnableAiAndFeedShields)
        assertFalse(noAccPlan.canEnableVisualSamplingSetting)
        assertTrue(noAccPlan.canEnableDnsAndSafeSearch)
    }

    @Test
    fun cooldown96HourSurvivesRebootAndResistsClockTampering() {
        val startWall = 1_700_000_000_000L
        val startElapsed = 500_000L
        val created = ProtectionCooldownManager.createNewRecord(
            nowWallMs = startWall,
            nowElapsedMs = startElapsed
        )

        // 1. User jumps system wall clock forward by +5 days within same boot session -> MUST STILL BE ~96h left!
        val spoofedJumpSameBoot = ProtectionCooldownManager.evaluate(
            record = created,
            nowWallMs = startWall + (5L * 86_400_000L),
            nowElapsedMs = startElapsed + 60_000L
        )
        assertTrue(spoofedJumpSameBoot.isActive)
        assertFalse(spoofedJumpSameBoot.isExpiredReadyToDeactivate)
        assertTrue(spoofedJumpSameBoot.wallClockTamperDetected)
        assertEquals(ProtectionCooldownManager.COOLDOWN_DURATION_MS - 60_000L, spoofedJumpSameBoot.remainingMs)

        // 2. Simulate checkpoint after 48 hours of uptime, then device reboot
        val halfwayElapsed = startElapsed + (48L * 3_600_000L)
        val halfwayWall = startWall + (48L * 3_600_000L)
        val preReboot = ProtectionCooldownManager.reconcileRecord(
            existing = created,
            nowWallMs = halfwayWall,
            nowElapsedMs = halfwayElapsed
        )
        assertEquals(48L * 3_600_000L, preReboot.accumulatedBeforeBootMs)

        // Device rebooted 6 hours later (new elapsedRealtime resets to 10_000L)
        val postRebootWall = halfwayWall + (6L * 3_600_000L)
        val postRebootElapsed = 10_000L
        val postRebootReconciled = ProtectionCooldownManager.reconcileRecord(
            existing = preReboot,
            nowWallMs = postRebootWall,
            nowElapsedMs = postRebootElapsed
        )
        val evalAfterReboot = ProtectionCooldownManager.evaluate(
            record = postRebootReconciled,
            nowWallMs = postRebootWall,
            nowElapsedMs = postRebootElapsed
        )
        assertEquals(42L * 3_600_000L, evalAfterReboot.remainingMs)
        assertTrue(evalAfterReboot.isActive)
        assertFalse(evalAfterReboot.isExpiredReadyToDeactivate)

        // 3. Backward clock manipulation across reboot must NOT erase the 54h already waited
        val backwardClockEval = ProtectionCooldownManager.evaluate(
            record = postRebootReconciled,
            nowWallMs = postRebootWall - 3_600_000L,
            nowElapsedMs = postRebootElapsed + 1_000L
        )
        assertTrue(backwardClockEval.isActive)
        assertTrue(backwardClockEval.remainingMs <= 42L * 3_600_000L)

        // 4. Advance remaining 42h monotonically -> expires cleanly
        val expiredEval = ProtectionCooldownManager.evaluate(
            record = postRebootReconciled,
            nowWallMs = postRebootWall + (42L * 3_600_000L),
            nowElapsedMs = postRebootElapsed + (42L * 3_600_000L)
        )
        assertFalse(expiredEval.isActive)
        assertTrue(expiredEval.isExpiredReadyToDeactivate)
        assertEquals(0L, expiredEval.remainingMs)
    }

    private fun buildDnsQueryPayload(domain: String): ByteArray {
        val baos = ByteArrayOutputStream()
        // Transaction ID + standard query flags + QDCOUNT=1
        baos.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        domain.split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.US_ASCII)
            baos.write(bytes.size)
            baos.write(bytes)
        }
        baos.write(0) // Root terminator
        baos.write(byteArrayOf(0x00, 0x01, 0x00, 0x01)) // QTYPE=A, QCLASS=IN
        return baos.toByteArray()
    }

    private fun buildTestIpv4UdpDnsQuery(domain: String): ByteArray {
        val dns = buildDnsQueryPayload(domain)
        val udpLen = 8 + dns.size
        val totalLen = 20 + udpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort(0x0001)
        buf.putShort(0x0000)
        buf.put(64.toByte())
        buf.put(17.toByte()) // UDP
        buf.putShort(0x0000)
        buf.put(byteArrayOf(10, 88, 0, 1))
        buf.put(byteArrayOf(10, 88, 0, 2))
        buf.putShort(51234.toShort())
        buf.putShort(53.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0)
        buf.put(dns)
        return buf.array()
    }

    private fun buildTestIpv6UdpDnsQuery(domain: String): ByteArray {
        val dns = buildDnsQueryPayload(domain)
        val udpLen = 8 + dns.size
        val totalLen = 40 + udpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x60.toByte())
        buf.put(byteArrayOf(0, 0, 0))
        buf.putShort(udpLen.toShort())
        buf.put(17.toByte()) // UDP
        buf.put(64.toByte())
        buf.put(ByteArray(16).apply { this[0] = 0xfd.toByte(); this[15] = 1 })
        buf.put(ByteArray(16).apply { this[0] = 0xfd.toByte(); this[15] = 2 })
        buf.putShort(51235.toShort())
        buf.putShort(53.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0)
        buf.put(dns)
        return buf.array()
    }
}
