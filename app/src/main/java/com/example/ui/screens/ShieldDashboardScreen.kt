package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.AiSocialContentShieldSection
import com.example.ui.components.Shield3DCenterpiece
import com.example.ui.components.StatusPill3D
import com.example.ui.components.Tactile3DButton
import com.example.ui.components.Tilt3DState
import com.example.ui.theme.AmberStandby
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.EmeraldCore
import com.example.ui.theme.InkBlack
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.AegisUiState

@Composable
fun ShieldDashboardScreen(
    uiState: AegisUiState,
    tilt: Tilt3DState,
    onOneTapPermanentArm: () -> Unit,
    onToggleVpn: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onRequestDeviceAdmin: () -> Unit,
    onOpenUrgeReset: () -> Unit,
    onOpenUninstallGate: () -> Unit,
    onToggleStrictSocialAi: (Boolean) -> Unit,
    onToggleOnDeviceVision: (Boolean) -> Unit,
    onOpenPlatformSafetyGuide: () -> Unit,
    onAddBlockedHandle: (String) -> Unit,
    onDeleteBlockedRule: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val permanentLocked = uiState.settings.permanentLockEnabled
    val allThreeArmed = uiState.activeDefenseLayers == 3

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Brand Header Row
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "AEGIS SHIELD",
                    style = MaterialTheme.typography.headlineLarge,
                    color = InkBlack
                )

                StatusPill3D(
                    label = "${uiState.activeDefenseLayers}/3 ARMED",
                    active = uiState.activeDefenseLayers >= 1,
                    activeColor = if (allThreeArmed) EmeraldCore else AmberStandby
                )
            }
        }

        // Real-3D Interactive Tilting Shield Hero
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Shield3DCenterpiece(
                    isVpnActive = uiState.isVpnRunning,
                    isAccessibilityActive = uiState.isAccessibilityEnabled,
                    isVaultLocked = uiState.settings.isVaultLocked,
                    tilt = tilt,
                    onTapShield = {
                        if (!uiState.isFullyIronclad) {
                            onOneTapPermanentArm()
                        }
                    }
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = when {
                        uiState.isFullyIronclad -> "PERMANENT 100% LOCK ARMED"
                        permanentLocked -> "FINISH ARMING (${uiState.activeDefenseLayers}/3 LAYERS)"
                        allThreeArmed -> "ALL 3 LAYERS READY • LOCK NOW"
                        else -> "TAP BELOW TO LOCK ALL PLATFORMS"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = InkBlack,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Primary 1-Tap Pitch-Black 3D Permanent Lock Button
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                when {
                    !permanentLocked -> {
                        Tactile3DButton(
                            text = "1-TAP PERMANENT 100% LOCK",
                            icon = Icons.Filled.Lock,
                            onClick = onOneTapPermanentArm,
                            modifier = Modifier.fillMaxWidth(),
                            testTagName = "one_tap_permanent_lock_button"
                        )
                    }
                    !allThreeArmed -> {
                        val nextStepLabel = when {
                            !uiState.isVpnRunning -> "STEP 1/3: ARM DNS FIREWALL"
                            !uiState.isAccessibilityEnabled -> "STEP 2/3: ARM SOCIAL GUARD"
                            else -> "STEP 3/3: ARM ANTI-UNINSTALL"
                        }
                        Tactile3DButton(
                            text = nextStepLabel,
                            icon = Icons.Filled.Shield,
                            onClick = onOneTapPermanentArm,
                            modifier = Modifier.fillMaxWidth(),
                            testTagName = "continue_auto_arm_button"
                        )
                    }
                    else -> {
                        // Sealed permanently — cannot be turned off or reset
                        Tactile3DButton(
                            text = "PERMANENT SHIELD SEALED (NO RESET)",
                            icon = Icons.Filled.VerifiedUser,
                            onClick = onOneTapPermanentArm,
                            modifier = Modifier.fillMaxWidth(),
                            testTagName = "permanent_lock_sealed_button"
                        )
                    }
                }
            }
        }

        // Live 3-Column Telemetry Strip
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Telemetry3DCell(
                    icon = Icons.Filled.LocalFireDepartment,
                    value = uiState.cleanStreakFormatted,
                    label = "CLEAN STREAK",
                    modifier = Modifier.weight(1f)
                )
                Telemetry3DCell(
                    icon = Icons.Filled.Shield,
                    value = uiState.totalBlockedCount.toString(),
                    label = "BLOCKED",
                    modifier = Modifier.weight(1f)
                )
                Telemetry3DCell(
                    icon = Icons.Filled.Apps,
                    value = "${uiState.activePlatformsCount}/${uiState.platforms.size}",
                    label = "PLATFORMS",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 3-Layer Defense Readiness Card
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                contentPadding = PaddingValues(18.dp)
            ) {
                Text(
                    text = "3-LAYER PERMANENT FORTRESS",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )
                Spacer(Modifier.height(12.dp))

                DefenseLayerRow(
                    icon = Icons.Filled.Dns,
                    title = "1. DNS & Proxy Firewall",
                    active = uiState.isVpnRunning,
                    activeLabel = if (permanentLocked) "LOCKED" else "ARMED",
                    inactiveLabel = "ARM NOW",
                    onClick = onToggleVpn,
                    testTagName = "layer_vpn_row"
                )

                Spacer(Modifier.height(10.dp))

                DefenseLayerRow(
                    icon = Icons.AutoMirrored.Filled.ManageSearch,
                    title = "2. Social & Reels Guard",
                    active = uiState.isAccessibilityEnabled,
                    activeLabel = if (permanentLocked) "LOCKED" else "ARMED",
                    inactiveLabel = "ENABLE",
                    onClick = onRequestAccessibility,
                    testTagName = "layer_accessibility_row"
                )

                Spacer(Modifier.height(10.dp))

                DefenseLayerRow(
                    icon = Icons.Filled.AdminPanelSettings,
                    title = "3. Anti-Uninstall Guard",
                    active = uiState.isDeviceAdminActive,
                    activeLabel = "LOCKED",
                    inactiveLabel = "ENABLE",
                    onClick = onRequestDeviceAdmin,
                    testTagName = "layer_admin_row"
                )
            }
        }

        // AI Social Media Content Shield Section
        item {
            AiSocialContentShieldSection(
                uiState = uiState,
                onToggleStrictSocialAi = onToggleStrictSocialAi,
                onToggleOnDeviceVision = onToggleOnDeviceVision,
                onOpenPlatformSafetyGuide = onOpenPlatformSafetyGuide,
                onAddBlockedHandle = onAddBlockedHandle,
                onDeleteBlockedRule = onDeleteBlockedRule
            )
        }

        // Emergency Urge Reset 3D Grounding Card
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("emergency_urge_reset_card"),
                onClick = onOpenUrgeReset,
                contentPadding = PaddingValues(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(PitchBlack),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SelfImprovement,
                            contentDescription = stringResource(R.string.cd_panic_reset),
                            tint = PureWhite,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = "60s Urge Reset",
                        style = MaterialTheme.typography.titleMedium,
                        color = InkBlack,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = InkBlack
                    )
                }
            }
        }

        // Password-Gated Uninstall Button
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                Tactile3DButton(
                    text = "UNINSTALL",
                    icon = Icons.Filled.DeleteForever,
                    onClick = onOpenUninstallGate,
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "open_uninstall_gate_button"
                )
            }
        }
    }
}

@Composable
private fun Telemetry3DCell(
    icon: ImageVector,
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Aegis3DCard(
        modifier = modifier,
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(vertical = 14.dp, horizontal = 10.dp),
        onClick = onClick
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = PitchBlack,
            modifier = Modifier
                .size(22.dp)
                .align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            color = InkBlack,
            modifier = Modifier.align(Alignment.CenterHorizontally),
            maxLines = 1
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = InkBlack,
            modifier = Modifier.align(Alignment.CenterHorizontally),
            maxLines = 1
        )
    }
}

@Composable
private fun DefenseLayerRow(
    icon: ImageVector,
    title: String,
    active: Boolean,
    activeLabel: String,
    inactiveLabel: String,
    onClick: () -> Unit,
    testTagName: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTagName)
            .clip(RoundedCornerShape(14.dp))
            .background(PorcelainSurface)
            .border(
                width = 1.4.dp,
                color = if (active) PitchBlack else CeramicBorder,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(PitchBlack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = PureWhite,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = InkBlack,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(8.dp))
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(PitchBlack)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (active) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                contentDescription = null,
                tint = if (active) EmeraldCore else PureWhite,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (active) activeLabel else inactiveLabel,
                style = MaterialTheme.typography.labelSmall,
                color = PureWhite
            )
        }
    }
}
