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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.example.engine.protection.LayerHealthReport
import com.example.engine.protection.LayerHealthState
import com.example.engine.protection.MasterProtectionHeadline
import com.example.engine.protection.ProtectionStatusManager
import com.example.engine.protection.RepairAction
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.Shield3DCenterpiece
import com.example.ui.components.StatusPill3D
import com.example.ui.components.Tactile3DButton
import com.example.ui.components.Tilt3DState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberGlow
import com.example.ui.theme.AmberStandby
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonContainer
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

@Composable
fun ShieldDashboardScreen(
    uiState: AegisUiState,
    tilt: Tilt3DState,
    onCentralProtectionClick: () -> Unit,
    onRepairActionClick: (RepairAction) -> Unit,
    onRequestProtectionOff96h: () -> Unit,
    onCancelProtectionOff96h: () -> Unit,
    onOpenUrgeReset: () -> Unit,
    onOpenAdvancedSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val status = uiState.protectionStatus
    val cooldown = uiState.cooldownEvaluation

    val headerPillLabel = when (status.headline) {
        MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE -> "ALL ${status.totalLayerCount}/${status.totalLayerCount} ACTIVE"
        MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION -> "ATTENTION"
        MasterProtectionHeadline.COMPLETE_PROTECTION_SETUP -> "SETUP ${status.activeLayerCount}/${status.totalLayerCount}"
        MasterProtectionHeadline.READY_TO_PROTECT -> "STANDBY"
    }
    val headerPillColor = when (status.headline) {
        MasterProtectionHeadline.TOTAL_PROTECTION_ACTIVE -> EmeraldCore
        MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION -> CrimsonAlert
        else -> AmberStandby
    }

    val primaryButtonLabel = when {
        cooldown.isExpiredReadyToDeactivate -> "DEACTIVATE PROTECTION NOW"
        else -> status.primaryCtaLabel
    }

    val primaryButtonIcon = when {
        cooldown.isExpiredReadyToDeactivate -> Icons.Filled.PowerSettingsNew
        status.isTotalProtectionActive -> Icons.Filled.VerifiedUser
        status.headline == MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION -> Icons.Filled.Build
        else -> Icons.Filled.Shield
    }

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
                    label = headerPillLabel,
                    active = status.activeLayerCount >= 1,
                    activeColor = headerPillColor,
                    modifier = Modifier.testTag("master_status_pill")
                )
            }
        }

        // Real-3D Interactive Tilting Shield Hero + Exact Master Status Headline
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Shield3DCenterpiece(
                    isVpnActive = uiState.isVpnRunning && uiState.isVpnInterfaceEstablished && uiState.isDnsOperational,
                    isAccessibilityActive = uiState.isAccessibilityConnected,
                    isVaultLocked = status.isTotalProtectionActive || uiState.settings.totalProtectionEnabled,
                    tilt = tilt,
                    onTapShield = onCentralProtectionClick
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = status.headline.titleText,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                    color = InkBlack,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("master_headline_text")
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = when {
                        cooldown.isExpiredReadyToDeactivate ->
                            "96-hour wait completed. Tap below to confirm turning off Total Protection."
                        status.isTotalProtectionActive ->
                            "DNS Firewall, AI Social Shield, SafeSearch, Reels/Shorts Guard & Anti-Bypass verified."
                        status.headline == MasterProtectionHeadline.PROTECTION_NEEDS_ATTENTION ->
                            "${status.failedLayers.size} protection layer(s) need attention — tap below to inspect or repair."
                        status.layers.any { it.state == LayerHealthState.STARTING } ->
                            "Starting local DNS Firewall interface — verifying connection..."
                        status.headline == MasterProtectionHeadline.COMPLETE_PROTECTION_SETUP ->
                            "${status.missingPermissions.size} permission(s) still needed for full protection."
                        else ->
                            "One tap activates DNS Firewall, SafeSearch, AI Social Filter, Feed Guard & System Lock."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = InkCharcoal,
                    textAlign = TextAlign.Center
                )
            }
        }

        // ONE Central Home Control + Separate 96-Hour Protection Off Countdown
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("central_protection_control_card"),
                contentPadding = PaddingValues(18.dp)
            ) {
                Tactile3DButton(
                    text = primaryButtonLabel,
                    icon = primaryButtonIcon,
                    onClick = onCentralProtectionClick,
                    modifier = Modifier.fillMaxWidth(),
                    testTagName = "one_tap_total_protection_button"
                )

                // Separate 4-Day (96-Hour) Protection Off Countdown UI
                if (uiState.settings.totalProtectionEnabled || cooldown.isActive || cooldown.isExpiredReadyToDeactivate) {
                    Spacer(Modifier.height(14.dp))

                    when {
                        cooldown.isActive -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(PorcelainSurface)
                                    .border(1.4.dp, PitchBlack, RoundedCornerShape(14.dp))
                                    .padding(14.dp)
                                    .testTag("protection_off_cooldown_active_panel"),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Filled.HourglassTop,
                                        contentDescription = null,
                                        tint = PitchBlack,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "PROTECTION OFF COUNTDOWN (96 HOURS)",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                                        color = InkBlack
                                    )
                                }

                                Spacer(Modifier.height(6.dp))

                                Text(
                                    text = cooldown.formattedRemaining,
                                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Black),
                                    color = InkBlack,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.testTag("protection_off_countdown_text")
                                )

                                Spacer(Modifier.height(4.dp))

                                Text(
                                    text = if (cooldown.wallClockTamperDetected) {
                                        "Clock jump detected — monotonic timer stays enforced. All protection remains active."
                                    } else {
                                        "All protection layers stay active during the 4-day wait. Timer persists across restarts & reboots."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (cooldown.wallClockTamperDetected) CrimsonAlert else InkCharcoal,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(Modifier.height(10.dp))

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(PitchBlack)
                                        .clickable(onClick = onCancelProtectionOff96h)
                                        .padding(vertical = 11.dp)
                                        .testTag("cancel_protection_off_cooldown_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "KEEP PROTECTED (CANCEL COUNTDOWN)",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                                        color = PureWhite
                                    )
                                }
                            }
                        }

                        cooldown.isExpiredReadyToDeactivate -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(PorcelainSurface)
                                    .border(1.4.dp, EmeraldCore, RoundedCornerShape(14.dp))
                                    .padding(12.dp)
                                    .testTag("protection_off_cooldown_expired_panel"),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "4-DAY COUNTDOWN COMPLETE",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black),
                                    color = EmeraldCore
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "Tap DEACTIVATE PROTECTION NOW above to turn protection off, or cancel below to stay protected.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkBlack,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "CANCEL & STAY PROTECTED",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                                    color = InkBlack,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .border(1.dp, PitchBlack, CircleShape)
                                        .clickable(onClick = onCancelProtectionOff96h)
                                        .padding(horizontal = 14.dp, vertical = 7.dp)
                                        .testTag("cancel_expired_cooldown_button")
                                )
                            }
                        }

                        else -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(PorcelainSurface)
                                    .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
                                    .clickable(onClick = onRequestProtectionOff96h)
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                                    .testTag("request_protection_off_96h_button"),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (com.example.engine.ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                                        Icons.Filled.PowerSettingsNew
                                    } else {
                                        Icons.Filled.HourglassTop
                                    },
                                    contentDescription = null,
                                    tint = InkBlack,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (com.example.engine.ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                                        "TURN OFF PROTECTION (TEST MODE)"
                                    } else {
                                        "TURN OFF PROTECTION (4-DAY WAIT)"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                                    color = InkBlack
                                )
                            }
                        }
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

        // Unified Protection Status Manager Card (Real Independent Service Verification)
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("unified_protection_status_card"),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PROTECTION LAYERS",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = InkCharcoal
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (status.isTotalProtectionActive) EmeraldContainer else PorcelainRecessed
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "${status.activeLayerCount}/${status.totalLayerCount} Active",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (status.isTotalProtectionActive) EmeraldCore else InkCharcoal
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                Column {
                    status.layers.forEachIndexed { index, report ->
                        VerifiedLayerRow(
                            report = report,
                            onRepairClick = {
                                report.repairAction?.let(onRepairActionClick)
                            }
                        )
                        if (index < status.layers.lastIndex) {
                            HorizontalDivider(
                                thickness = 0.8.dp,
                                color = CeramicBorder.copy(alpha = 0.65f),
                                modifier = Modifier.padding(start = 54.dp)
                            )
                        }
                    }
                }
            }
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

        // Advanced Settings & Diagnostics Card
        item {
            Aegis3DCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("open_advanced_settings_button"),
                onClick = onOpenAdvancedSettings,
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
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = PureWhite,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Advanced Settings & Diagnostics",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkBlack
                        )
                        Text(
                            text = "DNS provider, AI tuning, filter tester & security PIN",
                            style = MaterialTheme.typography.bodySmall,
                            color = InkCharcoal
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = InkBlack
                    )
                }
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
private fun VerifiedLayerRow(
    report: LayerHealthReport,
    onRepairClick: () -> Unit
) {
    val icon = when (report.id) {
        ProtectionStatusManager.LAYER_DNS_VPN -> Icons.Filled.Dns
        ProtectionStatusManager.LAYER_ACCESSIBILITY -> Icons.AutoMirrored.Filled.ManageSearch
        ProtectionStatusManager.LAYER_AI_SOCIAL -> Icons.Filled.AutoAwesome
        ProtectionStatusManager.LAYER_ANTI_BYPASS_ADMIN -> Icons.Filled.AdminPanelSettings
        else -> Icons.Filled.BatteryChargingFull
    }

    val iconContainerColor = when (report.state) {
        LayerHealthState.ACTIVE -> EmeraldContainer
        LayerHealthState.NEEDS_PERMISSION -> AmberContainer
        LayerHealthState.STARTING -> PorcelainRecessed
        LayerHealthState.FAILED -> CrimsonContainer
        LayerHealthState.UNAVAILABLE -> PorcelainRecessed
    }

    val iconTintColor = when (report.state) {
        LayerHealthState.ACTIVE -> EmeraldCore
        LayerHealthState.NEEDS_PERMISSION -> AmberGlow
        LayerHealthState.STARTING -> AmberStandby
        LayerHealthState.FAILED -> CrimsonAlert
        LayerHealthState.UNAVAILABLE -> InkMuted
    }

    val statusLabel = when (report.state) {
        LayerHealthState.ACTIVE -> "Active"
        LayerHealthState.NEEDS_PERMISSION -> "Permission required"
        LayerHealthState.STARTING -> "Starting..."
        LayerHealthState.FAILED -> "Needs attention"
        LayerHealthState.UNAVAILABLE -> "Limited on this device"
    }

    val isActionable = report.state != LayerHealthState.ACTIVE &&
        report.state != LayerHealthState.STARTING &&
        report.repairAction != null

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("layer_status_${report.id}")
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (isActionable) {
                    Modifier.clickable(onClick = onRepairClick)
                } else {
                    Modifier
                }
            )
            .padding(vertical = 12.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Soft semantic icon tile
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconContainerColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTintColor,
                modifier = Modifier.size(21.dp)
            )
        }

        Spacer(Modifier.width(12.dp))

        // Full untruncated title, calm inline status indicator, and concise detail
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = report.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = InkBlack,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(Modifier.height(3.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(iconTintColor)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = iconTintColor,
                    maxLines = 1
                )
            }

            Spacer(Modifier.height(3.dp))

            Text(
                text = report.detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (report.state == LayerHealthState.FAILED) CrimsonAlert else InkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.width(10.dp))

        // Single clean trailing status or subtle outlined action button
        when {
            report.state == LayerHealthState.ACTIVE -> {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(EmeraldContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = "Active",
                        tint = EmeraldCore,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            report.state == LayerHealthState.STARTING -> {
                Icon(
                    imageVector = Icons.Filled.HourglassTop,
                    contentDescription = "Starting",
                    tint = AmberStandby,
                    modifier = Modifier.size(20.dp)
                )
            }

            isActionable -> {
                val actionLabel = if (report.state == LayerHealthState.NEEDS_PERMISSION) {
                    "Allow"
                } else {
                    "Fix"
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("repair_${report.id}_button")
                        .clip(RoundedCornerShape(10.dp))
                        .background(PureWhite)
                        .border(
                            width = 1.dp,
                            color = if (report.state == LayerHealthState.FAILED) CrimsonAlert else CeramicBorder,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable(onClick = onRepairClick)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (report.state == LayerHealthState.FAILED) CrimsonAlert else InkBlack
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = if (report.state == LayerHealthState.FAILED) CrimsonAlert else InkCharcoal,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            else -> {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "Limited",
                    tint = InkMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
