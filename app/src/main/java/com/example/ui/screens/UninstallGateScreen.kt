package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.StatusPill3D
import com.example.ui.components.Tactile3DButton
import com.example.ui.theme.AmberStandby
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldCore
import com.example.ui.theme.InkBlack
import com.example.ui.theme.InkCharcoal
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.AegisUiState

/**
 * Existing 48-Hour Uninstall Protection Gate (preserved separately from the 96-hour Protection Off countdown).
 * Helps deter impulsive removal by requiring a 48-hour wait and optional trusted password
 * before disarming Aegis Shield's Anti-Tamper checks for standard Android uninstallation.
 */
@Composable
fun UninstallGateScreen(
    uiState: AegisUiState,
    onSetUninstallPassword: (String) -> Unit,
    onStartUninstallCooldown48h: () -> Unit,
    onCancelUninstallCooldown: () -> Unit,
    onVerifyPassword: (String) -> Boolean,
    onDisarmForUninstall: () -> Unit,
    onOpenDeviceAdminSettings: () -> Unit,
    onOpenAppInfoSettings: () -> Unit = {},
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onClose)

    val instantUninstallMode = com.example.engine.ContentFilterEngine.ALLOW_INSTANT_UNINSTALL

    val settings = uiState.settings
    val nowMs = uiState.nowEpochMs
    val unlockAtMs = settings.uninstallUnlockAtMs
    val isCooldownRunning = unlockAtMs > nowMs
    val isCooldownComplete = unlockAtMs > 0L && unlockAtMs <= nowMs
    val remainingMs = (unlockAtMs - nowMs).coerceAtLeast(0L)

    var newPasswordInput by remember { mutableStateOf("") }
    var verifyPasswordInput by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(PureWhite)
            .testTag("uninstall_gate_screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("uninstall_gate_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to dashboard",
                        tint = InkBlack
                    )
                }
                Spacer(Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (instantUninstallMode) {
                            "Uninstall & Test Mode"
                        } else {
                            "Uninstall Protection Gate"
                        },
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                        color = InkBlack
                    )
                    Text(
                        text = if (instantUninstallMode) {
                            "INSTANT UNINSTALL ENABLED FOR PERFORMANCE TESTING"
                        } else {
                            "48-HOUR UNINSTALL WAIT (SEPARATE FROM 96H PROTECTION OFF)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = InkCharcoal
                    )
                }
            }
        }

        // Current Uninstall Guard Status Card
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(PitchBlack),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AdminPanelSettings,
                                contentDescription = null,
                                tint = PureWhite,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "48-Hour Uninstall Cooldown",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black),
                                color = InkBlack
                            )
                            Text(
                                text = if (uiState.isDeviceAdminActive) {
                                    "Device Admin Active"
                                } else {
                                    "Device Admin Not Active"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = InkCharcoal
                            )
                        }
                    }

                    StatusPill3D(
                        label = when {
                            instantUninstallMode -> "OPEN"
                            isCooldownComplete -> "READY"
                            isCooldownRunning -> "WAITING"
                            else -> "ARMED"
                        },
                        active = true,
                        activeColor = when {
                            instantUninstallMode -> EmeraldCore
                            isCooldownComplete -> EmeraldCore
                            isCooldownRunning -> AmberStandby
                            else -> EmeraldCore
                        }
                    )
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = if (instantUninstallMode) {
                        "Anti-uninstall locks, tamper blocking, and the 48h/96h waiting timers are temporarily turned OFF so you can test performance and uninstall normally anytime."
                    } else {
                        "This 48-hour uninstall wait is independent of the 96-hour Protection Off countdown. Android always retains ultimate OS control over Device Admin and app removal, while this gate adds deliberate friction against impulsive removal."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = InkCharcoal
                )

                Spacer(Modifier.height(14.dp))

                when {
                    instantUninstallMode -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(PorcelainSurface)
                                .border(1.4.dp, EmeraldCore, RoundedCornerShape(14.dp))
                                .padding(14.dp)
                                .testTag("instant_uninstall_test_panel"),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "READY TO UNINSTALL ANYTIME",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black),
                                color = EmeraldCore
                            )
                            Text(
                                text = "1. Tap below to stop protection & VPN.\n2. If Device Admin is active, turn it off in Device Admin Settings.\n3. Open App Info (or long-press the app icon) and tap Uninstall.",
                                style = MaterialTheme.typography.bodySmall,
                                color = InkBlack
                            )
                            Tactile3DButton(
                                text = "STOP PROTECTION & DISARM NOW",
                                icon = Icons.Filled.LockOpen,
                                onClick = onDisarmForUninstall,
                                modifier = Modifier.fillMaxWidth(),
                                testTagName = "instant_disarm_uninstall_button"
                            )
                            Tactile3DButton(
                                text = "OPEN APP INFO TO UNINSTALL",
                                icon = Icons.Filled.AdminPanelSettings,
                                onClick = onOpenAppInfoSettings,
                                modifier = Modifier.fillMaxWidth(),
                                testTagName = "open_app_info_uninstall_button"
                            )
                            TextButton(
                                onClick = onOpenDeviceAdminSettings,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                Text(
                                    text = "Open Android Device Admin Settings",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = InkBlack
                                )
                            }
                        }
                    }

                    isCooldownRunning -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(PorcelainSurface)
                                .border(1.4.dp, PitchBlack, RoundedCornerShape(14.dp))
                                .padding(14.dp)
                                .testTag("uninstall_48h_countdown_panel"),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "UNINSTALL WAIT REMAINING",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                                color = InkCharcoal
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = format48hRemaining(remainingMs),
                                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Black),
                                color = InkBlack,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("uninstall_48h_remaining_text")
                            )
                            Spacer(Modifier.height(10.dp))
                            Tactile3DButton(
                                text = "CANCEL 48-HOUR UNINSTALL WAIT",
                                onClick = onCancelUninstallCooldown,
                                modifier = Modifier.fillMaxWidth(),
                                testTagName = "cancel_uninstall_48h_button"
                            )
                        }
                    }

                    isCooldownComplete -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(PorcelainSurface)
                                .border(1.4.dp, EmeraldCore, RoundedCornerShape(14.dp))
                                .padding(14.dp)
                                .testTag("uninstall_48h_complete_panel"),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "48-HOUR UNINSTALL WAIT COMPLETE",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black),
                                color = EmeraldCore
                            )

                            if (settings.hasPinSet) {
                                OutlinedTextField(
                                    value = verifyPasswordInput,
                                    onValueChange = {
                                        verifyPasswordInput = it
                                        passwordError = null
                                    },
                                    label = { Text("Enter Uninstall Password / PIN") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = PitchBlack,
                                        unfocusedBorderColor = CeramicBorder,
                                        focusedContainerColor = PureWhite,
                                        unfocusedContainerColor = PureWhite
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("uninstall_verify_password_input")
                                )
                                if (passwordError != null) {
                                    Text(
                                        text = passwordError.orEmpty(),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = CrimsonAlert
                                    )
                                }
                            }

                            Tactile3DButton(
                                text = "DISARM ANTI-TAMPER FOR UNINSTALL",
                                icon = Icons.Filled.LockOpen,
                                onClick = {
                                    if (settings.hasPinSet && !onVerifyPassword(verifyPasswordInput)) {
                                        passwordError = "Incorrect password or PIN"
                                    } else {
                                        passwordError = null
                                        onDisarmForUninstall()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                testTagName = "disarm_for_uninstall_button"
                            )

                            TextButton(
                                onClick = onOpenDeviceAdminSettings,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                Text(
                                    text = "Open Android Device Admin Settings",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = InkBlack
                                )
                            }
                        }
                    }

                    else -> {
                        Tactile3DButton(
                            text = "START 48-HOUR UNINSTALL WAIT",
                            icon = Icons.Filled.HourglassTop,
                            onClick = onStartUninstallCooldown48h,
                            modifier = Modifier.fillMaxWidth(),
                            testTagName = "start_uninstall_48h_button"
                        )
                    }
                }
            }
        }

        // Optional Trusted Uninstall Password Card
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = PitchBlack,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (settings.hasPinSet) {
                            "Trusted Password Configured"
                        } else {
                            "Set Optional Uninstall Password"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = InkBlack
                    )
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = "Set a 4+ character password (or let a trusted accountability partner set it) that must be entered after the 48-hour wait completes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkCharcoal
                )

                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = newPasswordInput,
                    onValueChange = { newPasswordInput = it },
                    placeholder = { Text("Enter 4+ character password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PitchBlack,
                        unfocusedBorderColor = CeramicBorder,
                        focusedContainerColor = PorcelainSurface,
                        unfocusedContainerColor = PorcelainSurface
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("uninstall_set_password_input")
                )

                Spacer(Modifier.height(10.dp))

                Tactile3DButton(
                    text = "SAVE UNINSTALL PASSWORD",
                    onClick = {
                        if (newPasswordInput.trim().length >= 4) {
                            onSetUninstallPassword(newPasswordInput.trim())
                            newPasswordInput = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "save_uninstall_password_button"
                )
            }
        }
    }
}

private fun format48hRemaining(remainingMs: Long): String {
    val totalSeconds = (remainingMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return "${hours}h ${minutes}m ${seconds}s"
}
