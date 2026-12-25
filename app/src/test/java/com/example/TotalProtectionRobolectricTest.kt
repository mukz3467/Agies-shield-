package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AegisDatabase
import com.example.data.prefs.AegisPreferences
import com.example.data.prefs.AegisSettings
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.engine.protection.ProtectionCooldownManager
import com.example.engine.protection.ProtectionEnvironmentSnapshot
import com.example.engine.protection.ProtectionStatusManager
import com.example.ui.components.Tilt3DState
import com.example.ui.components.UnifiedPermissionSetupDialog
import com.example.ui.screens.ShieldDashboardScreen
import com.example.ui.theme.AegisShieldTheme
import com.example.ui.viewmodel.AegisUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TotalProtectionRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Application
    private lateinit var db: AegisDatabase
    private val createdRepos = mutableListOf<AegisRepository>()

    private fun createTestRepo(prefs: AegisPreferences): AegisRepository {
        return AegisRepository(dao = db.aegisDao(), prefs = prefs).also { createdRepos.add(it) }
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("aegis_lock_sync_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AegisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun teardown() {
        createdRepos.forEach { it.close() }
        createdRepos.clear()
        db.close()
        ContentFilterEngine.disarmForUninstall()
    }

    @Test
    fun activatingTotalProtectionEnablesAllPersistentSettingsWhenPermissionsGranted() = runTest {
        val prefs = AegisPreferences(context)
        val repo = createTestRepo(prefs)

        val grantedEnv = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = false,
            setupInitiated = true,
            sdkInt = 34,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnRunning = true,
            dnsOperational = true,
            accessibilitySettingEnabled = true,
            accessibilityServiceConnected = true,
            deviceAdminActive = true,
            batteryOptimizationIgnored = true,
            blockAdultSites = false,
            blockAdultKeywords = false,
            blockAdultTlds = false,
            enforceSafeSearch = false,
            vpnDesiredActive = false,
            aiSocialShieldEnabled = false,
            strictSocialAiMode = false,
            onDeviceVisualSamplingEnabled = false,
            antiBypassActive = false
        )

        val plan = ProtectionStatusManager.buildValidatedActivationPlan(grantedEnv)
        val missing = ProtectionStatusManager.computeMissingPermissions(grantedEnv)
        assertTrue(missing.isEmpty())

        repo.activateTotalProtectionWithValidatedPlan(plan, allPermissionsGranted = true)

        val saved = prefs.settingsFlow.first()
        assertTrue(saved.totalProtectionEnabled)
        assertTrue(saved.setupInitiated)
        assertTrue(saved.vpnDesiredActive)
        assertTrue(saved.blockAdultSites)
        assertTrue(saved.blockAdultKeywords)
        assertTrue(saved.blockAdultTlds)
        assertTrue(saved.enforceSafeSearch)
        assertTrue(saved.aiSocialShieldEnabled)
        assertTrue(saved.strictSocialAiMode)
        assertTrue(saved.onDeviceVisualSamplingEnabled)
        assertTrue(saved.strictLockEnabled)
        assertTrue(prefs.isTotalProtectionArmedSync())
    }

    @Test
    fun partialPermissionsOnlyEnablePermittedFeaturesAndKeepDependentVpnDisabled() = runTest {
        val prefs = AegisPreferences(context)
        val repo = createTestRepo(prefs)

        // VPN consent denied, Accessibility granted
        val partialEnv = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = false,
            setupInitiated = true,
            sdkInt = 34,
            notificationGranted = true,
            vpnConsentGranted = false,
            vpnRunning = false,
            dnsOperational = true,
            accessibilitySettingEnabled = true,
            accessibilityServiceConnected = true,
            deviceAdminActive = false,
            batteryOptimizationIgnored = false,
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            vpnDesiredActive = false,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = false,
            onDeviceVisualSamplingEnabled = false,
            antiBypassActive = false
        )

        val plan = ProtectionStatusManager.buildValidatedActivationPlan(partialEnv)
        repo.activateTotalProtectionWithValidatedPlan(plan, allPermissionsGranted = false)

        val saved = prefs.settingsFlow.first()
        assertFalse(saved.vpnDesiredActive)
        assertTrue(saved.aiSocialShieldEnabled)
        assertTrue(saved.strictSocialAiMode)
        assertTrue(saved.onDeviceVisualSamplingEnabled)
    }

    @Test
    fun cooldown96hPersistsAcrossReloadProtectsDuringWaitAndAllowsDeactivationAfterExpiry() = runTest {
        val prefs = AegisPreferences(context)
        val repo = createTestRepo(prefs)

        val fullEnv = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = true,
            setupInitiated = true,
            sdkInt = 34,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnRunning = true,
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
            antiBypassActive = true
        )
        repo.activateTotalProtectionWithValidatedPlan(
            ProtectionStatusManager.buildValidatedActivationPlan(fullEnv),
            allPermissionsGranted = true
        )

        val t0Wall = 1_750_000_000_000L
        val t0Elapsed = 100_000L
        prefs.startProtectionOffCooldown96h(nowWallMs = t0Wall, nowElapsedMs = t0Elapsed)

        // Repeated click 10 minutes later MUST NOT reset or extend the deadline
        prefs.startProtectionOffCooldown96h(
            nowWallMs = t0Wall + 600_000L,
            nowElapsedMs = t0Elapsed + 600_000L
        )

        // Reload via a fresh AegisPreferences instance (simulating process restart)
        val reloadedPrefs = AegisPreferences(context)
        val reloadedSettings = reloadedPrefs.settingsFlow.first()
        assertEquals(t0Wall, reloadedSettings.protectionOffCooldown.initiatedWallMs)
        assertEquals(
            t0Wall + ProtectionCooldownManager.COOLDOWN_DURATION_MS,
            reloadedSettings.protectionOffCooldown.deadlineWallMs
        )
        assertTrue(reloadedSettings.totalProtectionEnabled)
        assertTrue(reloadedPrefs.isTotalProtectionArmedSync())

        // Still active 24h in -> cannot deactivate yet
        val midEval = ProtectionCooldownManager.evaluate(
            record = reloadedSettings.protectionOffCooldown,
            nowWallMs = t0Wall + (24L * 3_600_000L),
            nowElapsedMs = t0Elapsed + (24L * 3_600_000L)
        )
        assertTrue(midEval.isActive)
        assertFalse(midEval.isExpiredReadyToDeactivate)

        // Full 96h elapsed -> expired, deactivation clears Total Protection and cooldown cleanly
        val endEval = ProtectionCooldownManager.evaluate(
            record = reloadedSettings.protectionOffCooldown,
            nowWallMs = t0Wall + ProtectionCooldownManager.COOLDOWN_DURATION_MS,
            nowElapsedMs = t0Elapsed + ProtectionCooldownManager.COOLDOWN_DURATION_MS
        )
        assertTrue(endEval.isExpiredReadyToDeactivate)

        repo.deactivateTotalProtectionAfterCooldown()
        val afterDeactivate = reloadedPrefs.settingsFlow.first()
        assertFalse(afterDeactivate.totalProtectionEnabled)
        assertFalse(afterDeactivate.vpnDesiredActive)
        assertFalse(afterDeactivate.protectionOffCooldown.hasActiveRecord)
        assertFalse(reloadedPrefs.isTotalProtectionArmedSync())
    }

    @Test
    fun dashboardRendersHonestLayerStatesAndActive96hCountdownWithoutUninstallButton() {
        val t0Wall = 1_750_000_000_000L
        val t0Elapsed = 100_000L
        val record = ProtectionCooldownManager.createNewRecord(t0Wall, t0Elapsed)
        val partialEnv = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = true,
            setupInitiated = true,
            sdkInt = 34,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnRunning = false,
            dnsOperational = true,
            lastVpnError = "VPN interface stopped",
            accessibilitySettingEnabled = true,
            accessibilityServiceConnected = true,
            deviceAdminActive = false,
            batteryOptimizationIgnored = true,
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            vpnDesiredActive = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true,
            antiBypassActive = true
        )
        val status = ProtectionStatusManager.evaluate(partialEnv)
        val cooldown = ProtectionCooldownManager.evaluate(
            record = record,
            nowWallMs = t0Wall + 1_000L,
            nowElapsedMs = t0Elapsed + 1_000L
        )

        val state = AegisUiState(
            settings = AegisSettings(
                totalProtectionEnabled = true,
                setupInitiated = true,
                protectionOffCooldown = record
            ),
            isVpnConsentGranted = true,
            isVpnRunning = false,
            isAccessibilitySettingEnabled = true,
            isAccessibilityConnected = true,
            isDeviceAdminActive = false,
            isBatteryOptimizationIgnored = true,
            protectionStatus = status,
            cooldownEvaluation = cooldown
        )

        composeTestRule.setContent {
            AegisShieldTheme {
                ShieldDashboardScreen(
                    uiState = state,
                    tilt = Tilt3DState(),
                    onCentralProtectionClick = {},
                    onRepairActionClick = {},
                    onRequestProtectionOff96h = {},
                    onCancelProtectionOff96h = {},
                    onOpenUrgeReset = {},
                    onOpenAdvancedSettings = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("master_headline_text").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("PROTECTION NEEDS ATTENTION").assertIsDisplayed()
        composeTestRule.onNodeWithTag("one_tap_total_protection_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("protection_off_countdown_text").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("open_uninstall_gate_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ai_social_content_shield_section").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ai_metric_platforms").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ai_metric_blocked").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ai_metric_suspicious").assertDoesNotExist()
        composeTestRule.onNodeWithTag("open_platform_safety_guide_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ai_activity_history_list").assertDoesNotExist()
        composeTestRule.onNodeWithTag("block_influencer_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("block_influencer_add_button").assertDoesNotExist()
        composeTestRule.onNodeWithText("AI Social Media Content Shield").assertDoesNotExist()
        composeTestRule.onNodeWithText("OFFICIAL PLATFORM SAFE-SETTINGS").assertDoesNotExist()
        composeTestRule.onNodeWithText("PROTECTION ACTIVITY HISTORY").assertDoesNotExist()
    }

    @Test
    fun permissionSetupDialogDisplaysCurrentMissingStepAndPauseAction() {
        val env = ProtectionEnvironmentSnapshot(
            totalProtectionEnabled = false,
            setupInitiated = true,
            sdkInt = 34,
            notificationGranted = true,
            vpnConsentGranted = true,
            vpnRunning = true,
            dnsOperational = true,
            accessibilitySettingEnabled = false,
            accessibilityServiceConnected = false,
            deviceAdminActive = false,
            batteryOptimizationIgnored = false,
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            vpnDesiredActive = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true,
            antiBypassActive = false
        )
        val status = ProtectionStatusManager.evaluate(env)
        val uiState = AegisUiState(
            settings = AegisSettings(setupInitiated = true),
            isNotificationGranted = true,
            isVpnConsentGranted = true,
            isVpnRunning = true,
            protectionStatus = status,
            setupWizardVisible = true
        )

        composeTestRule.setContent {
            AegisShieldTheme {
                UnifiedPermissionSetupDialog(
                    uiState = uiState,
                    onContinueStep = {},
                    onPauseSetup = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("unified_permission_setup_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wizard_grant_continue_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wizard_pause_setup_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("STEP 3 OF 6").assertIsDisplayed()
    }

    @Test
    fun activatePermanentIroncladLockExplicitlyEnablesAllAiAndDnsSettings() = runTest {
        val prefs = AegisPreferences(context)
        val repo = createTestRepo(prefs)

        // First disable AI settings explicitly
        prefs.setAiSocialShieldEnabled(false)
        prefs.setStrictSocialAiMode(false)
        prefs.setOnDeviceVisualSamplingEnabled(false)
        prefs.setCategoryFlags(adultSites = false, adultKeywords = false, adultTlds = false, safeSearch = false)

        repo.activatePermanentIroncladLock()

        val saved = prefs.settingsFlow.first()
        assertTrue(saved.totalProtectionEnabled)
        assertTrue(saved.aiSocialShieldEnabled)
        assertTrue(saved.strictSocialAiMode)
        assertTrue(saved.onDeviceVisualSamplingEnabled)
        assertTrue(saved.blockAdultSites)
        assertTrue(saved.blockAdultKeywords)
        assertTrue(saved.blockAdultTlds)
        assertTrue(saved.enforceSafeSearch)
        assertTrue(saved.vpnDesiredActive)
    }

    @Test
    fun cooldown48hUninstallAnd96hProtectionOffRemainCompletelySeparate() = runTest {
        val prefs = AegisPreferences(context)
        val repo = createTestRepo(prefs)

        val t0Wall = 1_760_000_000_000L
        val t0Elapsed = 250_000L

        // Start 96h Protection Off cooldown
        prefs.startProtectionOffCooldown96h(nowWallMs = t0Wall, nowElapsedMs = t0Elapsed)
        // Start separate 48h Uninstall cooldown
        repo.startUninstallCooldown48h()

        val bothRunning = prefs.settingsFlow.first()
        assertTrue(bothRunning.protectionOffCooldown.hasActiveRecord)
        assertTrue(bothRunning.uninstallUnlockAtMs > 0L)

        // Cancelling 48h Uninstall cooldown MUST NOT clear 96h Protection Off cooldown
        repo.cancelUninstallCooldown()
        val afterCancelUninstall = prefs.settingsFlow.first()
        assertEquals(0L, afterCancelUninstall.uninstallUnlockAtMs)
        assertTrue(afterCancelUninstall.protectionOffCooldown.hasActiveRecord)
        assertEquals(
            t0Wall + ProtectionCooldownManager.COOLDOWN_DURATION_MS,
            afterCancelUninstall.protectionOffCooldown.deadlineWallMs
        )

        // Restart 48h Uninstall cooldown, then cancel 96h Protection Off -> 48h Uninstall stays intact
        repo.startUninstallCooldown48h()
        repo.cancelProtectionOffCooldown()
        val afterCancel96h = prefs.settingsFlow.first()
        assertFalse(afterCancel96h.protectionOffCooldown.hasActiveRecord)
        assertTrue(afterCancel96h.uninstallUnlockAtMs > 0L)
    }

    @Test
    fun uninstallGateScreenRendersSeparate48hWaitControlCleanly() {
        val now = 1_760_000_000_000L
        val state = AegisUiState(
            settings = AegisSettings(uninstallUnlockAtMs = now + 10_800_000L), // 3h left
            isDeviceAdminActive = true,
            nowEpochMs = now
        )
        composeTestRule.setContent {
            AegisShieldTheme {
                com.example.ui.screens.UninstallGateScreen(
                    uiState = state,
                    onSetUninstallPassword = {},
                    onStartUninstallCooldown48h = {},
                    onCancelUninstallCooldown = {},
                    onVerifyPassword = { true },
                    onDisarmForUninstall = {},
                    onOpenDeviceAdminSettings = {},
                    onClose = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("uninstall_gate_screen").assertIsDisplayed()
        if (ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
            composeTestRule.onNodeWithTag("instant_uninstall_test_panel").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("instant_disarm_uninstall_button").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("open_app_info_uninstall_button").performScrollTo().assertIsDisplayed()
        } else {
            composeTestRule.onNodeWithTag("uninstall_48h_countdown_panel").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("cancel_uninstall_48h_button").performScrollTo().assertIsDisplayed()
        }
    }
}
