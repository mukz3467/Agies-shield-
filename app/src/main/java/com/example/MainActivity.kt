package com.example

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.local.RuleTypes
import com.example.service.AegisAccessibilityService
import com.example.service.AegisVpnService
import com.example.service.SystemGuardChecker
import com.example.ui.components.AccessibilityDisclosureDialog
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.PlatformSafetySettingsDialog
import com.example.ui.components.Tactile3DButton
import com.example.ui.components.UrgeResetBreathingDialog
import com.example.ui.components.rememberDeviceTilt3D
import com.example.ui.screens.ShieldDashboardScreen
import com.example.ui.screens.UninstallGateScreen
import com.example.ui.theme.AegisShieldTheme
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.InkBlack
import com.example.ui.theme.InkCharcoal
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.AegisViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        setContent {
            AegisShieldTheme {
                AegisShieldApp()
            }
        }
    }
}

/**
 * Single-screen minimalist Home UI.
 * All platform guards (Facebook, Instagram, TikTok, YouTube, Snapchat, Chrome, Google,
 * browsers, Reddit, X, Telegram), DNS SafeSearch filter rules, block logs, and Permanent
 * Anti-Uninstall Vault run automatically in the background without extra UI pages or tabs.
 */
@Composable
fun AegisShieldApp(
    viewModel: AegisViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tilt by rememberDeviceTilt3D(maxAngleDeg = 12f)

    var showAccessibilityDisclosure by remember { mutableStateOf(false) }
    var showPermanentConfirmDialog by remember { mutableStateOf(false) }
    var showUnbreakableBoostDialog by remember { mutableStateOf(false) }
    var showUrgeReset by remember { mutableStateOf(false) }
    var showPlatformSafetyGuide by remember { mutableStateOf(false) }
    var showUninstallGate by rememberSaveable { mutableStateOf(false) }

    // Tracks 1-Tap Auto-Arm Sequence across all 3 Android system layers
    var autoArmChainRunning by rememberSaveable { mutableStateOf(false) }

    val latestAutoArmRunning by rememberUpdatedState(autoArmChainRunning)
    val nextAutoArmStepRef = remember { mutableStateOf<(Boolean) -> Unit>({}) }
    val vpnPrepareOrStartRef = remember { mutableStateOf<() -> Unit>({}) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Always continue to VPN consent right after notification dialog finishes
        vpnPrepareOrStartRef.value()
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            AegisVpnService.start(context)
            viewModel.showBanner("1/3 DNS Firewall armed — continuing auto-lock")
            if (latestAutoArmRunning) {
                nextAutoArmStepRef.value(true)
            }
        } else {
            autoArmChainRunning = false
            viewModel.showBanner("Approve VPN permission to complete 100% blocking")
        }
    }

    val deviceAdminLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshSystemGuardStatuses()
        autoArmChainRunning = false
        if (SystemGuardChecker.isDeviceAdminActive(context)) {
            viewModel.showBanner("3/3 ALL LAYERS ARMED — PERMANENT 100% LOCK ACTIVE")
            if (!SystemGuardChecker.isBatteryOptimizationIgnored(context)) {
                showUnbreakableBoostDialog = true
            }
        }
    }

    fun launchVpnPrepareOrStart() {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            AegisVpnService.start(context)
            if (autoArmChainRunning) {
                nextAutoArmStepRef.value(true)
            } else {
                viewModel.showBanner("Local DNS Firewall & SafeSearch armed")
            }
        }
    }
    vpnPrepareOrStartRef.value = ::launchVpnPrepareOrStart

    fun requestVpnStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        launchVpnPrepareOrStart()
    }

    fun requestDeviceAdminActivation() {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(
                DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                SystemGuardChecker.getDeviceAdminComponent(context)
            )
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                context.getString(R.string.device_admin_description)
            )
        }
        deviceAdminLauncher.launch(intent)
    }

    fun launchNextAutoArmStep(assumeVpnJustStarted: Boolean) {
        val vpnActive = assumeVpnJustStarted || AegisVpnService.isRunning.value
        val accActive = SystemGuardChecker.isAccessibilityEnabled(context)
        val adminActive = SystemGuardChecker.isDeviceAdminActive(context)

        when {
            !vpnActive -> requestVpnStart()
            !accActive -> showAccessibilityDisclosure = true
            !adminActive -> requestDeviceAdminActivation()
            else -> {
                autoArmChainRunning = false
                viewModel.showBanner("ALL 3 LAYERS ARMED — PERMANENT 100% LOCK ACTIVE")
            }
        }
    }
    nextAutoArmStepRef.value = ::launchNextAutoArmStep

    // Refresh live guard states on return from Settings & auto-continue 1-Tap Arming Sequence
    DisposableEffect(lifecycleOwner, autoArmChainRunning, uiState.settings.permanentLockEnabled) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemGuardStatuses()
                val vpnPrepared = VpnService.prepare(context) == null
                if (uiState.settings.permanentLockEnabled &&
                    !AegisVpnService.isRunning.value &&
                    vpnPrepared
                ) {
                    AegisVpnService.start(context)
                }
                if (autoArmChainRunning) {
                    val vpnReady = AegisVpnService.isRunning.value || vpnPrepared
                    val accActive = SystemGuardChecker.isAccessibilityEnabled(context)
                    val adminActive = SystemGuardChecker.isDeviceAdminActive(context)
                    if (vpnReady && accActive && !adminActive) {
                        requestDeviceAdminActivation()
                    } else if (vpnReady && accActive && adminActive) {
                        autoArmChainRunning = false
                        viewModel.showBanner("ALL 3 LAYERS ARMED — PERMANENT 100% LOCK ACTIVE")
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun startOrStopVpn() {
        if (uiState.isVpnRunning) {
            if (uiState.settings.permanentLockEnabled) {
                viewModel.showBanner("PERMANENT LOCK SEALED — CANNOT BE DISABLED OR RESET")
            } else {
                AegisVpnService.stop(context)
                viewModel.showBanner("DNS Firewall paused")
            }
        } else {
            requestVpnStart()
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openBatteryOptimizationSettings() {
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        runCatching {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openAlwaysOnVpnSettings() {
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        runCatching {
            val intent = Intent(Settings.ACTION_VPN_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun handleRequestAccessibility() {
        if (uiState.isAccessibilityEnabled) {
            viewModel.showBanner("Social & Search Guard is active across all 11 platforms")
        } else {
            showAccessibilityDisclosure = true
        }
    }

    fun handleRequestDeviceAdmin() {
        if (uiState.isDeviceAdminActive) {
            viewModel.showBanner("Anti-Uninstall Guard is active")
        } else {
            requestDeviceAdminActivation()
        }
    }

    fun handleOneTapPermanentArm() {
        if (uiState.isFullyIronclad) {
            if (!SystemGuardChecker.isBatteryOptimizationIgnored(context)) {
                showUnbreakableBoostDialog = true
            } else {
                viewModel.showBanner("PERMANENT 100% LOCK ACTIVE — NO RESET POSSIBLE")
            }
            return
        }
        if (uiState.settings.permanentLockEnabled) {
            autoArmChainRunning = true
            launchNextAutoArmStep(false)
        } else {
            showPermanentConfirmDialog = true
        }
    }

    fun launchSystemUninstall() {
        runCatching {
            val uninstallIntent = Intent(
                Intent.ACTION_DELETE,
                "package:${context.packageName}".toUri()
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(uninstallIntent)
        }.onFailure {
            runCatching {
                val settingsIntent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:${context.packageName}".toUri()
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
            }
        }
    }

    Scaffold(
        containerColor = PureWhite,
        contentWindowInsets = WindowInsets.safeDrawing,
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PureWhite)
                .padding(innerPadding)
        ) {
            if (showUninstallGate) {
                UninstallGateScreen(
                    uiState = uiState,
                    onBack = { showUninstallGate = false },
                    onSavePassword = { pwd -> viewModel.setUninstallPassword(pwd) },
                    onVerifyPassword = { pwd -> viewModel.verifyPin(pwd) },
                    onStart48HourTimer = {
                        viewModel.startUninstallCooldown48h()
                        if (!SystemGuardChecker.isDeviceAdminActive(context)) {
                            requestDeviceAdminActivation()
                        } else if (!SystemGuardChecker.isAccessibilityEnabled(context)) {
                            showAccessibilityDisclosure = true
                        }
                    },
                    onArmOsAntiUninstallGuards = {
                        if (!SystemGuardChecker.isDeviceAdminActive(context)) {
                            requestDeviceAdminActivation()
                        } else if (!SystemGuardChecker.isAccessibilityEnabled(context)) {
                            showAccessibilityDisclosure = true
                        } else {
                            viewModel.showBanner("OS Anti-Uninstall Guards (2/2) Active")
                        }
                    },
                    onTurnOffAntiUninstall = { viewModel.disarmAntiUninstallForRemoval() },
                    onReEnableProtection = {
                        viewModel.activatePermanentIroncladLock()
                        autoArmChainRunning = true
                        launchNextAutoArmStep(false)
                    },
                    onLaunchSystemUninstall = { launchSystemUninstall() }
                )
            } else {
                ShieldDashboardScreen(
                    uiState = uiState,
                    tilt = tilt,
                    onOneTapPermanentArm = { handleOneTapPermanentArm() },
                    onToggleVpn = { startOrStopVpn() },
                    onRequestAccessibility = { handleRequestAccessibility() },
                    onRequestDeviceAdmin = { handleRequestDeviceAdmin() },
                    onOpenUrgeReset = { showUrgeReset = true },
                    onOpenUninstallGate = { showUninstallGate = true },
                    onToggleStrictSocialAi = { enabled -> viewModel.setStrictSocialAiMode(enabled) },
                    onToggleOnDeviceVision = { enabled -> viewModel.setOnDeviceVisualSampling(enabled) },
                    onOpenPlatformSafetyGuide = { showPlatformSafetyGuide = true },
                    onAddBlockedHandle = { handle -> viewModel.addCustomRule(handle, RuleTypes.KEYWORD) },
                    onDeleteBlockedRule = { id -> viewModel.deleteCustomRule(id) }
                )
            }

            // Pitch-Black High-Contrast Status Banner Toast
            AnimatedVisibility(
                visible = uiState.statusBannerMessage != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                uiState.statusBannerMessage?.let { msg ->
                    Box(
                        modifier = Modifier
                            .shadow(14.dp, RoundedCornerShape(14.dp))
                            .clip(RoundedCornerShape(14.dp))
                            .background(PitchBlack)
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelLarge,
                            color = PureWhite
                        )
                    }
                }
            }
        }
    }

    // 1-Tap Permanent Ironclad Lock Confirmation Dialog
    if (showPermanentConfirmDialog) {
        var lockPassword by remember { mutableStateOf("") }
        var lockPasswordError by remember { mutableStateOf<String?>(null) }

        Dialog(
            onDismissRequest = { showPermanentConfirmDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                contentPadding = PaddingValues(22.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(PitchBlack),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = PureWhite
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Activate Permanent Lock?",
                            style = MaterialTheme.typography.titleLarge,
                            color = InkBlack
                        )
                        Text(
                            text = "NO OFF SWITCH • ANTI-UNINSTALL",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkCharcoal
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = "Set an Uninstall Password below (4+ characters). Without this password, Anti-Uninstall cannot be turned off.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkBlack
                )

                if (!uiState.settings.hasPinSet) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = lockPassword,
                        onValueChange = {
                            lockPassword = it
                            lockPasswordError = null
                        },
                        label = {
                            Text(
                                text = "UNINSTALL PASSWORD (4+)",
                                style = MaterialTheme.typography.labelMedium,
                                color = InkBlack
                            )
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = InkBlack),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PitchBlack,
                            unfocusedBorderColor = PitchBlack,
                            focusedContainerColor = PorcelainSurface,
                            unfocusedContainerColor = PorcelainSurface,
                            cursorColor = PitchBlack
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("permanent_lock_password_input")
                    )
                    if (lockPasswordError != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = lockPasswordError!!,
                            style = MaterialTheme.typography.labelMedium,
                            color = CrimsonAlert
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                Tactile3DButton(
                    text = "YES — LOCK PERMANENTLY NOW",
                    icon = Icons.Filled.Lock,
                    onClick = {
                        if (!uiState.settings.hasPinSet) {
                            val trimmed = lockPassword.trim()
                            if (trimmed.length < 4) {
                                lockPasswordError = "ENTER AT LEAST 4 CHARACTERS"
                                return@Tactile3DButton
                            }
                            viewModel.setUninstallPassword(trimmed)
                        }
                        showPermanentConfirmDialog = false
                        viewModel.activatePermanentIroncladLock()
                        autoArmChainRunning = true
                        launchNextAutoArmStep(false)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "confirm_permanent_lock_button"
                )

                Spacer(Modifier.height(6.dp))

                TextButton(
                    onClick = { showPermanentConfirmDialog = false },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkBlack
                    )
                }
            }
        }
    }

    if (showAccessibilityDisclosure) {
        AccessibilityDisclosureDialog(
            onAcceptAndContinue = {
                showAccessibilityDisclosure = false
                viewModel.markAccessibilityDisclosureAccepted()
                openAccessibilitySettings()
            },
            onDismiss = {
                showAccessibilityDisclosure = false
                autoArmChainRunning = false
            }
        )
    }

    if (showUnbreakableBoostDialog) {
        Dialog(
            onDismissRequest = { showUnbreakableBoostDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                contentPadding = PaddingValues(22.dp)
            ) {
                Text(
                    text = "24/7 Unbreakable Boost",
                    style = MaterialTheme.typography.titleLarge,
                    color = InkBlack
                )

                Spacer(Modifier.height(10.dp))

                Text(
                    text = "Prevent Samsung/Xiaomi/Vivo battery savers from stopping Aegis Shield, and enable Always-On VPN for zero DNS leaks.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkBlack
                )

                Spacer(Modifier.height(18.dp))

                Tactile3DButton(
                    text = "ALLOW UNRESTRICTED BATTERY",
                    icon = Icons.Filled.BatteryChargingFull,
                    onClick = { openBatteryOptimizationSettings() },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "boost_battery_button"
                )

                Spacer(Modifier.height(10.dp))

                Tactile3DButton(
                    text = "ENABLE ALWAYS-ON VPN",
                    icon = Icons.Filled.VpnLock,
                    onClick = { openAlwaysOnVpnSettings() },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "boost_always_on_vpn_button"
                )

                Spacer(Modifier.height(6.dp))

                TextButton(
                    onClick = { showUnbreakableBoostDialog = false },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        "DONE",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkBlack
                    )
                }
            }
        }
    }

    if (showUrgeReset) {
        UrgeResetBreathingDialog(
            streakText = uiState.cleanStreakFormatted,
            onDismiss = { showUrgeReset = false }
        )
    }

    if (showPlatformSafetyGuide) {
        PlatformSafetySettingsDialog(
            onLaunchPlatformApp = { item ->
                val launchIntent = item.packageNames.firstNotNullOfOrNull { pkgName ->
                    context.packageManager.getLaunchIntentForPackage(pkgName)
                }
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(launchIntent) }
                } else {
                    viewModel.showBanner("${item.platformName} is not installed on this device")
                }
            },
            onDismiss = { showPlatformSafetyGuide = false }
        )
    }
}
