package com.example

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.engine.protection.OnboardingSessionGuard
import com.example.engine.protection.PermissionStep
import com.example.service.AegisAccessibilityService
import com.example.service.SystemGuardChecker
import com.example.ui.components.AdvancedSettingsDialog
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.PinChallengeDialog
import com.example.ui.components.Tactile3DButton
import com.example.ui.components.UnifiedPermissionSetupDialog
import com.example.ui.components.UrgeResetBreathingDialog
import com.example.ui.components.rememberDeviceTilt3D
import com.example.ui.screens.ShieldDashboardScreen
import com.example.ui.screens.UninstallGateScreen
import com.example.ui.theme.AegisShieldTheme
import com.example.ui.theme.InkBlack
import com.example.ui.theme.InkCharcoal
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.AegisViewModel
import com.example.ui.viewmodel.ProtectionUiCommand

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
 * Single-screen minimalist ONE-TAP TOTAL PROTECTION interface.
 * Secondary configuration, DNS providers, filter tester, and PIN settings live inside
 * Advanced Settings & Diagnostics without cluttering the Home Screen.
 */
@Composable
fun AegisShieldApp(
    viewModel: AegisViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tilt by rememberDeviceTilt3D(maxAngleDeg = 12f)

    var showUrgeReset by rememberSaveable { mutableStateOf(false) }
    var showAdvancedSettings by rememberSaveable { mutableStateOf(false) }
    var showUninstallGate by rememberSaveable { mutableStateOf(false) }
    var showProtectionOffConfirm by rememberSaveable { mutableStateOf(false) }
    var showFinalDeactivateConfirm by rememberSaveable { mutableStateOf(false) }
    var showPinSetupDialog by rememberSaveable { mutableStateOf(false) }
    var showPinVerifyForOff by rememberSaveable { mutableStateOf(false) }
    var pinErrorMessage by remember { mutableStateOf<String?>(null) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionStepCallback(PermissionStep.NOTIFICATIONS, grantedHint = granted)
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val granted = result.resultCode == Activity.RESULT_OK
        if (!granted) {
            viewModel.showBanner("VPN permission required for Local DNS Firewall")
        }
        viewModel.onPermissionStepCallback(PermissionStep.VPN_CONSENT, grantedHint = granted)
    }

    val deviceAdminLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onPermissionStepCallback(PermissionStep.DEVICE_ADMIN)
    }

    val batteryOptimizationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onPermissionStepCallback(PermissionStep.BATTERY_OPTIMIZATION)
    }

    val mediaLibraryPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.onPermissionStepCallback(PermissionStep.MEDIA_LIBRARY)
    }

    fun openAccessibilitySettings() {
        OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.ACCESSIBILITY)
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openBatteryOptimizationSettings() {
        OnboardingSessionGuard.markPermissionPromptLaunched(PermissionStep.BATTERY_OPTIMIZATION)
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        val intent = SystemGuardChecker.resolveBatteryOptimizationIntent(context)
        runCatching {
            batteryOptimizationLauncher.launch(intent)
        }.onFailure {
            runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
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

    fun openPrivateDnsSettings() {
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        runCatching {
            val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
        }
    }

    fun copyToClipboard(label: String, text: String, confirmationMessage: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
            viewModel.showBanner(confirmationMessage)
        }
    }

    fun openPlatformApp(packageName: String) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launchIntent) }
        } else {
            viewModel.showBanner("App not installed on this device")
        }
    }

    fun dispatchPermissionStep(step: PermissionStep) {
        OnboardingSessionGuard.markPermissionPromptLaunched(step)
        when (step) {
            PermissionStep.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.onPermissionStepCallback(PermissionStep.NOTIFICATIONS, grantedHint = true)
                }
            }
            PermissionStep.VPN_CONSENT -> {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    viewModel.onPermissionStepCallback(PermissionStep.VPN_CONSENT, grantedHint = true)
                }
            }
            PermissionStep.ACCESSIBILITY -> openAccessibilitySettings()
            PermissionStep.DEVICE_ADMIN -> {
                AegisAccessibilityService.grantTemporarySettingsBoostGrace()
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
            PermissionStep.BATTERY_OPTIMIZATION -> openBatteryOptimizationSettings()
            PermissionStep.MEDIA_LIBRARY -> {
                val permissions = when {
                    Build.VERSION.SDK_INT >= 34 -> arrayOf(
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                    )
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                        Manifest.permission.READ_MEDIA_VIDEO
                    )
                    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                mediaLibraryPermissionLauncher.launch(permissions)
            }
        }
    }

    fun openDeviceAdminSettings() {
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        runCatching {
            val intent = Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openAppInfoSettings() {
        AegisAccessibilityService.grantTemporarySettingsBoostGrace()
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.uiCommands.collect { command ->
            when (command) {
                is ProtectionUiCommand.LaunchPermissionStep -> dispatchPermissionStep(command.step)
                ProtectionUiCommand.OpenBatterySettings -> openBatteryOptimizationSettings()
                ProtectionUiCommand.OpenAlwaysOnVpnSettings -> openAlwaysOnVpnSettings()
                ProtectionUiCommand.ConfirmDeactivateAfterCooldown -> showFinalDeactivateConfirm = true
            }
        }
    }

    // Re-verify live Android permissions & services every time the user returns from OS Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemGuardStatuses()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                    onSetUninstallPassword = { viewModel.setUninstallPassword(it) },
                    onStartUninstallCooldown48h = { viewModel.startUninstallCooldown48h() },
                    onCancelUninstallCooldown = { viewModel.cancelUninstallCooldown() },
                    onVerifyPassword = { viewModel.verifyPin(it) },
                    onDisarmForUninstall = { viewModel.disarmAntiUninstallForRemoval() },
                    onOpenDeviceAdminSettings = { openDeviceAdminSettings() },
                    onOpenAppInfoSettings = { openAppInfoSettings() },
                    onClose = { showUninstallGate = false }
                )
            } else {
                ShieldDashboardScreen(
                    uiState = uiState,
                    tilt = tilt,
                    onCentralProtectionClick = { viewModel.onCentralProtectionPrimaryClick() },
                    onRepairActionClick = { action -> viewModel.requestRepairAction(action) },
                    onRequestProtectionOff96h = {
                        if (com.example.engine.ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                            viewModel.deactivateTotalProtectionImmediatelyForTesting()
                        } else if (uiState.settings.hasPinSet) {
                            pinErrorMessage = null
                            showPinVerifyForOff = true
                        } else {
                            showProtectionOffConfirm = true
                        }
                    },
                    onCancelProtectionOff96h = { viewModel.cancelProtectionOff96h() },
                    onOpenUrgeReset = { showUrgeReset = true },
                    onOpenAdvancedSettings = { showAdvancedSettings = true }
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

    // Sequential Unified Permission Setup Dialog
    if (uiState.setupWizardVisible) {
        UnifiedPermissionSetupDialog(
            uiState = uiState,
            onContinueStep = { viewModel.continueCurrentWizardStep() },
            onPauseSetup = { viewModel.pauseUnifiedSetup() }
        )
    }

    // 4-Day (96-Hour) Protection Off Confirmation Dialog
    if (showProtectionOffConfirm) {
        Dialog(
            onDismissRequest = { showProtectionOffConfirm = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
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
                            imageVector = Icons.Filled.HourglassTop,
                            contentDescription = null,
                            tint = PureWhite
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Start 4-Day Protection Off Wait?",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                            color = InkBlack
                        )
                        Text(
                            text = "96-HOUR REFLECTION COUNTDOWN",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkCharcoal
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = "Turning off Total Protection starts a mandatory 96-hour (4-day) countdown. All filters, DNS Firewall, AI Social Shield, and Feed Guards stay fully active until the 96 hours end. System clock jumps cannot shorten the wait.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkBlack
                )

                Spacer(Modifier.height(18.dp))

                Tactile3DButton(
                    text = "START 96-HOUR COUNTDOWN",
                    icon = Icons.Filled.HourglassTop,
                    onClick = {
                        showProtectionOffConfirm = false
                        viewModel.requestProtectionOff96h()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "confirm_start_96h_off_button"
                )

                Spacer(Modifier.height(6.dp))

                TextButton(
                    onClick = { showProtectionOffConfirm = false },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = "Stay Protected",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkBlack
                    )
                }
            }
        }
    }

    // Explicit Final Confirmation Dialog after 96-hour wait completes
    if (showFinalDeactivateConfirm) {
        Dialog(
            onDismissRequest = { showFinalDeactivateConfirm = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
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
                            imageVector = Icons.Filled.PowerSettingsNew,
                            contentDescription = null,
                            tint = PureWhite
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Confirm Deactivate Protection?",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                            color = InkBlack
                        )
                        Text(
                            text = "96-HOUR WAIT COMPLETE",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkCharcoal
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = "Confirming will stop the Local DNS Firewall VPN and turn off Total Protection layers. You can re-enable protection anytime with one tap.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkBlack
                )

                Spacer(Modifier.height(18.dp))

                Tactile3DButton(
                    text = "CONFIRM DEACTIVATE PROTECTION",
                    icon = Icons.Filled.PowerSettingsNew,
                    onClick = {
                        showFinalDeactivateConfirm = false
                        viewModel.deactivateTotalProtectionNow()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "confirm_final_deactivate_button"
                )

                Spacer(Modifier.height(6.dp))

                TextButton(
                    onClick = { showFinalDeactivateConfirm = false },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = "Cancel & Keep Protected",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkBlack
                    )
                }
            }
        }
    }

    // Advanced Settings & Diagnostics Dialog
    if (showAdvancedSettings) {
        AdvancedSettingsDialog(
            uiState = uiState,
            onToggleBlockShortFormFeeds = { viewModel.setBlockShortFormFeeds(it) },
            onToggleStrictSocialAi = { viewModel.setStrictSocialAiMode(it) },
            onToggleOnDeviceVision = { viewModel.setOnDeviceVisualSampling(it) },
            onSelectDnsProvider = { viewModel.selectDnsProvider(it) },
            onTestQueryChange = { viewModel.updateTestQuery(it) },
            onOpenPrivateDnsSettings = { openPrivateDnsSettings() },
            onCopyPrivateDnsHostname = { host ->
                copyToClipboard("Private DNS Hostname", host, "Copied: $host")
            },
            onOpenPlatformApp = { pkg -> openPlatformApp(pkg) },
            onCopyDiagnosticLog = { logText ->
                copyToClipboard("Aegis Diagnostic Log", logText, "Live diagnostic log copied")
            },
            onClearDiagnosticLog = { viewModel.clearLiveDiagnostics() },
            onOpenBatterySettings = { viewModel.openBatterySettingsFromAdvanced() },
            onOpenAlwaysOnVpnSettings = { viewModel.openAlwaysOnVpnSettingsFromAdvanced() },
            onOpenPinSetup = {
                pinErrorMessage = null
                showPinSetupDialog = true
            },
            onOpenUninstallGate = {
                showAdvancedSettings = false
                showUninstallGate = true
            },
            onResetStreak = { viewModel.resetStreak() },
            onClearHistory = { viewModel.clearBlockHistory() },
            onDismiss = { showAdvancedSettings = false }
        )
    }

    if (showPinSetupDialog) {
        PinChallengeDialog(
            title = "Set 4-Digit PIN",
            subtitle = "Optional security PIN checked before starting a Protection Off request.",
            errorMessage = pinErrorMessage,
            onPinComplete = { pin ->
                viewModel.setPinLock(pin)
                showPinSetupDialog = false
                pinErrorMessage = null
            },
            onDismiss = { showPinSetupDialog = false }
        )
    }

    if (showPinVerifyForOff) {
        PinChallengeDialog(
            title = "Enter Security PIN",
            subtitle = "Verify your 4-digit PIN before requesting the 96-hour countdown.",
            errorMessage = pinErrorMessage,
            onPinComplete = { pin ->
                if (viewModel.verifyPin(pin)) {
                    showPinVerifyForOff = false
                    pinErrorMessage = null
                    showProtectionOffConfirm = true
                } else {
                    pinErrorMessage = "INCORRECT PIN"
                }
            },
            onDismiss = { showPinVerifyForOff = false }
        )
    }

    if (showUrgeReset) {
        UrgeResetBreathingDialog(
            streakText = uiState.cleanStreakFormatted,
            onDismiss = { showUrgeReset = false }
        )
    }
}
