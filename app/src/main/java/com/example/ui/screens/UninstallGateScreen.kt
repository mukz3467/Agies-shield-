package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.Sculpted3DSwitch
import com.example.ui.components.Tactile3DButton
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.InkBlack
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.AegisUiState
import kotlinx.coroutines.delay

@Composable
fun UninstallGateScreen(
    uiState: AegisUiState,
    onBack: () -> Unit,
    onSavePassword: (String) -> Unit,
    onVerifyPassword: (String) -> Boolean,
    onStart48HourTimer: () -> Unit,
    onArmOsAntiUninstallGuards: () -> Unit,
    onTurnOffAntiUninstall: () -> Unit,
    onReEnableProtection: () -> Unit,
    onLaunchSystemUninstall: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    var unlockedInSession by rememberSaveable { mutableStateOf(false) }
    var passwordInput by remember { mutableStateOf("") }
    var confirmPasswordInput by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val unlockAtMs = uiState.settings.uninstallUnlockAtMs
    val hasActiveTimer = unlockAtMs > 0L && nowMs < unlockAtMs
    val isTimerCompleted = unlockAtMs > 0L && nowMs >= unlockAtMs
    val isUnlocked = unlockedInSession || isTimerCompleted

    LaunchedEffect(isTimerCompleted) {
        if (isTimerCompleted) {
            unlockedInSession = true
        }
    }

    LaunchedEffect(unlockAtMs) {
        if (unlockAtMs > 0L) {
            while (true) {
                nowMs = System.currentTimeMillis()
                if (nowMs >= unlockAtMs) {
                    unlockedInSession = true
                    break
                }
                delay(1000L)
            }
        }
    }

    val hasPasswordSet = uiState.settings.hasPinSet
    val isAntiUninstallOn = uiState.settings.isVaultLocked || uiState.isDeviceAdminActive

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PureWhite)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top Header with Back Button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("uninstall_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = InkBlack
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "UNINSTALL",
                style = MaterialTheme.typography.headlineLarge,
                color = InkBlack
            )
        }

        Spacer(Modifier.height(16.dp))

        if (!isUnlocked) {
            val osGuardsActive = uiState.isDeviceAdminActive && uiState.isAccessibilityEnabled
            if (!osGuardsActive) {
                Aegis3DCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                        .testTag("os_anti_uninstall_warning_card"),
                    contentPadding = PaddingValues(18.dp)
                ) {
                    Text(
                        text = "ENABLE OS ANTI-UNINSTALL GUARD",
                        style = MaterialTheme.typography.titleMedium,
                        color = CrimsonAlert,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            append("Without Android Device Admin & Accessibility ON, Android lets the app uninstall directly. Missing: ")
                            val missing = mutableListOf<String>()
                            if (!uiState.isDeviceAdminActive) missing.add("Device Admin")
                            if (!uiState.isAccessibilityEnabled) missing.add("Accessibility Guard")
                            append(missing.joinToString(" + "))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = InkBlack,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(14.dp))
                    Tactile3DButton(
                        text = if (!uiState.isDeviceAdminActive) {
                            "ENABLE DEVICE ADMIN BLOCK"
                        } else {
                            "ENABLE ACCESSIBILITY BLOCK"
                        },
                        icon = Icons.Filled.Shield,
                        onClick = onArmOsAntiUninstallGuards,
                        modifier = Modifier.fillMaxWidth(),
                        testTagName = "arm_os_anti_uninstall_button"
                    )
                }
                Spacer(Modifier.height(16.dp))
            }

            // OPTION 1: TRUSTED PASSWORD CARD
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                contentPadding = PaddingValues(22.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PitchBlack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = PureWhite,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = if (hasPasswordSet) "TRUSTED PASSWORD" else "SET TRUSTED PASSWORD",
                    style = MaterialTheme.typography.headlineMedium,
                    color = InkBlack,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(16.dp))

                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = {
                        passwordInput = it
                        errorMessage = null
                    },
                    label = {
                        Text(
                            text = if (hasPasswordSet) "ENTER PASSWORD" else "NEW PASSWORD (4+)",
                            style = MaterialTheme.typography.labelMedium,
                            color = InkBlack
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = InkBlack),
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Filled.VisibilityOff
                                } else {
                                    Icons.Filled.Visibility
                                },
                                contentDescription = "Toggle password visibility",
                                tint = InkBlack
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (hasPasswordSet) ImeAction.Done else ImeAction.Next
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (hasPasswordSet) {
                                if (onVerifyPassword(passwordInput)) {
                                    unlockedInSession = true
                                    passwordInput = ""
                                    errorMessage = null
                                } else {
                                    errorMessage = "WRONG PASSWORD"
                                }
                            }
                        }
                    ),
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
                        .testTag("uninstall_password_input")
                )

                if (!hasPasswordSet) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = confirmPasswordInput,
                        onValueChange = {
                            confirmPasswordInput = it
                            errorMessage = null
                        },
                        label = {
                            Text(
                                text = "CONFIRM PASSWORD",
                                style = MaterialTheme.typography.labelMedium,
                                color = InkBlack
                            )
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = InkBlack),
                        visualTransformation = if (passwordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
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
                            .testTag("uninstall_confirm_password_input")
                    )
                }

                if (errorMessage != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelLarge,
                        color = CrimsonAlert,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(18.dp))

                Tactile3DButton(
                    text = if (hasPasswordSet) "VERIFY PASSWORD" else "SAVE PASSWORD",
                    icon = Icons.Filled.LockOpen,
                    onClick = {
                        if (!hasPasswordSet) {
                            val trimmed = passwordInput.trim()
                            when {
                                trimmed.length < 4 -> errorMessage = "MIN 4 CHARACTERS"
                                trimmed != confirmPasswordInput.trim() -> errorMessage = "PASSWORD MISMATCH"
                                else -> {
                                    onSavePassword(trimmed)
                                    passwordInput = ""
                                    confirmPasswordInput = ""
                                    errorMessage = null
                                }
                            }
                        } else {
                            if (onVerifyPassword(passwordInput)) {
                                unlockedInSession = true
                                passwordInput = ""
                                errorMessage = null
                            } else {
                                errorMessage = "WRONG PASSWORD"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "uninstall_password_submit_button"
                )
            }

            Spacer(Modifier.height(16.dp))

            // OPTION 3: 48-HOUR WAIT TIMER CARD (NO PASSWORD NEEDED)
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                contentPadding = PaddingValues(22.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(PitchBlack),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.HourglassTop,
                            contentDescription = null,
                            tint = PureWhite,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "48-HOUR WAIT TIMER",
                        style = MaterialTheme.typography.titleLarge,
                        color = InkBlack
                    )
                }

                Spacer(Modifier.height(14.dp))

                if (hasActiveTimer) {
                    val remainingSec = ((unlockAtMs - nowMs).coerceAtLeast(0L)) / 1000L
                    val hours = remainingSec / 3600L
                    val minutes = (remainingSec % 3600L) / 60L
                    val seconds = remainingSec % 60L
                    val formatted = String.format(
                        java.util.Locale.US,
                        "%02dh %02dm %02ds",
                        hours,
                        minutes,
                        seconds
                    )

                    Text(
                        text = formatted,
                        style = MaterialTheme.typography.displayMedium,
                        color = InkBlack,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uninstall_timer_countdown")
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "WAIT UNTIL TIMER ENDS TO UNLOCK",
                        style = MaterialTheme.typography.labelMedium,
                        color = InkBlack,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Tactile3DButton(
                        text = "START 48-HOUR TIMER",
                        icon = Icons.Filled.HourglassTop,
                        onClick = {
                            nowMs = System.currentTimeMillis()
                            onStart48HourTimer()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        testTagName = "start_48h_timer_button"
                    )
                }
            }
        } else {
            // STEP 2: UNLOCKED — ANTI-UNINSTALL SWITCH + UNINSTALL APP BUTTON
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                contentPadding = PaddingValues(22.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(PitchBlack),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = PureWhite,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = if (isAntiUninstallOn) {
                                "ANTI-UNINSTALL: ON"
                            } else {
                                "ANTI-UNINSTALL: OFF"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = InkBlack
                        )
                    }

                    Sculpted3DSwitch(
                        checked = isAntiUninstallOn,
                        onCheckedChange = { shouldEnable ->
                            if (!shouldEnable) {
                                onTurnOffAntiUninstall()
                            } else {
                                onReEnableProtection()
                            }
                        },
                        testTagName = "anti_uninstall_toggle_switch"
                    )
                }

                Spacer(Modifier.height(20.dp))

                if (!isAntiUninstallOn) {
                    Tactile3DButton(
                        text = "UNINSTALL APP NOW",
                        icon = Icons.Filled.DeleteForever,
                        onClick = onLaunchSystemUninstall,
                        modifier = Modifier.fillMaxWidth(),
                        testTagName = "uninstall_app_now_button"
                    )
                } else {
                    Text(
                        text = "TURN SWITCH OFF TO UNINSTALL",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkBlack,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
