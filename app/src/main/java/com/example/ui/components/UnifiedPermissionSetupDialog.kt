package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.engine.protection.PermissionStep
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberGlow
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldCore
import com.example.ui.theme.InkBlack
import com.example.ui.theme.InkCharcoal
import com.example.ui.theme.InkMuted
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PorcelainRecessed
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.AegisUiState

/**
 * Sequential Unified Permission Setup Dialog.
 *
 * Inspects which permissions are missing via `uiState.protectionStatus.missingPermissions`,
 * explains why each is needed, directs the user to Android's official system consent/Settings screen,
 * never assumes a permission was granted, and never repeats already-granted permissions.
 */
@Composable
fun UnifiedPermissionSetupDialog(
    uiState: AegisUiState,
    onContinueStep: () -> Unit,
    onPauseSetup: () -> Unit
) {
    val status = uiState.protectionStatus
    val currentStep = status.nextMissingPermission ?: return
    val allSteps = PermissionStep.entries.filter { step ->
        when (step) {
            PermissionStep.NOTIFICATIONS -> android.os.Build.VERSION.SDK_INT >= 33
            else -> true
        }
    }
    // Progress follows the actual ordered step, not the count of every granted permission.
    // A later permission may already be granted before the user reaches it.
    val currentStepIndex = (allSteps.indexOf(currentStep) + 1).coerceIn(1, allSteps.size)
    val completedCount = currentStepIndex - 1

    Dialog(
        onDismissRequest = onPauseSetup,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Aegis3DCard(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .padding(horizontal = 18.dp, vertical = 18.dp)
                .testTag("unified_permission_setup_dialog"),
            contentPadding = PaddingValues(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(PitchBlack),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = stepIcon(currentStep),
                                    contentDescription = null,
                                    tint = PureWhite,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "STEP $currentStepIndex OF ${allSteps.size}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                                    color = InkCharcoal
                                )
                                Text(
                                    text = currentStep.stepTitle,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                                    color = InkBlack
                                )
                            }
                        }

                        StatusPill3D(
                            label = "$completedCount/${allSteps.size}",
                            active = completedCount > 0,
                            activeColor = EmeraldCore
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    // Sequential progress checklist showing granted vs remaining steps
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(PorcelainSurface)
                            .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        allSteps.forEach { step ->
                            val isGranted = step !in status.missingPermissions
                            val isCurrent = step == currentStep
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = if (isGranted) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = when {
                                        isGranted -> EmeraldCore
                                        isCurrent -> PitchBlack
                                        else -> InkCharcoal
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = step.stepTitle,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (isCurrent) FontWeight.Black else FontWeight.SemiBold
                                    ),
                                    color = if (isGranted) InkCharcoal else InkBlack,
                                    modifier = Modifier.weight(1f)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                isGranted -> EmeraldContainer
                                                isCurrent -> AmberContainer
                                                else -> PorcelainRecessed
                                            }
                                        )
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = when {
                                            isGranted -> "Granted"
                                            isCurrent -> "Next"
                                            else -> "Pending"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = when {
                                            isGranted -> EmeraldCore
                                            isCurrent -> AmberGlow
                                            else -> InkMuted
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Clear explanation of why this permission is required
                    Text(
                        text = currentStep.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkBlack
                    )

                    if (currentStep == PermissionStep.ACCESSIBILITY) {
                        Spacer(Modifier.height(10.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(PorcelainSurface)
                                .border(1.2.dp, PitchBlack, RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "ACCESSIBILITY DISCLOSURE",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                                color = InkBlack
                            )
                            SetupBullet("Inspects visible search fields, URLs, captions & recommendation cards in protected apps only.")
                            SetupBullet("Runs throttled on-device ML Kit OCR & visual sampling (Android 11+) with zero screenshot uploads.")
                            SetupBullet("Automatically exits Reels, Explore, Shorts & Spotlight feeds while keeping chats working.")
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(PorcelainSurface)
                            .border(1.dp, CeramicBorder, RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "Android requires you to confirm this permission in the system screen. Aegis Shield will verify the grant automatically when you return and move to the next step.",
                            style = MaterialTheme.typography.bodySmall,
                            color = InkCharcoal
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Tactile3DButton(
                    text = currentStep.actionLabel,
                    icon = stepIcon(currentStep),
                    onClick = onContinueStep,
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "wizard_grant_continue_button"
                )

                Spacer(Modifier.height(4.dp))

                TextButton(
                    onClick = onPauseSetup,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("wizard_pause_setup_button")
                ) {
                    Text(
                        text = "Pause Setup",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkBlack
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupBullet(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(PitchBlack)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = InkBlack
        )
    }
}

private fun stepIcon(step: PermissionStep): ImageVector {
    return when (step) {
        PermissionStep.NOTIFICATIONS -> Icons.Filled.NotificationsActive
        PermissionStep.VPN_CONSENT -> Icons.Filled.VpnLock
        PermissionStep.ACCESSIBILITY -> Icons.Filled.VerifiedUser
        PermissionStep.DEVICE_ADMIN -> Icons.Filled.AdminPanelSettings
        PermissionStep.BATTERY_OPTIMIZATION -> Icons.Filled.BatteryChargingFull
        PermissionStep.MEDIA_LIBRARY -> Icons.Filled.Security
    }
}
