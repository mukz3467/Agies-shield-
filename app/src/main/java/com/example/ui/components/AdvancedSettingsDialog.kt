package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.DnsProvider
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
 * Advanced Settings & Diagnostics modal dialog.
 * Moves secondary configuration controls (Strict AI toggle, Vision toggle, DNS provider,
 * query filter tester, PIN setup, battery/VPN shortcuts, streak/history management) off the
 * minimalist Home Screen while preserving full power-user access.
 */
@Composable
fun AdvancedSettingsDialog(
    uiState: AegisUiState,
    onToggleStrictSocialAi: (Boolean) -> Unit,
    onToggleOnDeviceVision: (Boolean) -> Unit,
    onSelectDnsProvider: (DnsProvider) -> Unit,
    onTestQueryChange: (String) -> Unit,
    onOpenPlatformSafetyGuide: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAlwaysOnVpnSettings: () -> Unit,
    onOpenPinSetup: () -> Unit,
    onOpenUninstallGate: () -> Unit,
    onResetStreak: () -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    val strictMode = uiState.settings.strictSocialAiMode
    val visionEnabled = uiState.settings.onDeviceVisualSamplingEnabled
    val selectedDns = uiState.settings.dnsProvider

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Aegis3DCard(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .padding(horizontal = 18.dp, vertical = 18.dp)
                .testTag("advanced_settings_dialog"),
            contentPadding = PaddingValues(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Advanced Settings",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                        color = InkBlack
                    )
                    Text(
                        text = "FILTER TUNING, DNS, DIAGNOSTICS & PIN",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkCharcoal
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_advanced_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = InkBlack
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 0. Live DNS & Vision Runtime Telemetry
                Text(
                    text = "LIVE RUNTIME DIAGNOSTICS",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PorcelainSurface)
                        .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                        .testTag("live_runtime_diagnostics_card"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val vpnStateLabel = when {
                        uiState.isVpnRunning && uiState.isVpnInterfaceEstablished -> "ESTABLISHED"
                        uiState.isVpnStarting -> "STARTING"
                        else -> "DISCONNECTED"
                    }
                    Text(
                        text = "VPN TUN Interface: $vpnStateLabel",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = InkBlack
                    )
                    Text(
                        text = "DNS Packets: ${uiState.dnsRequestsReceived} recv • ${uiState.dnsRequestsBlocked} blocked • ${uiState.dnsRequestsForwarded} fwd • ${uiState.dnsErrorsCount} err",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkCharcoal
                    )
                    Text(
                        text = "Visual Analyzer: ${uiState.visualAnalysisState.name} (${uiState.visualFramesAnalyzed} frames)",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkCharcoal
                    )
                    uiState.lastVisualAnalysisError?.let { err ->
                        Text(
                            text = "Vision Note: $err",
                            style = MaterialTheme.typography.bodySmall,
                            color = CrimsonAlert
                        )
                    }
                }

                // 1. AI Social Filtering Tuning (Auto-enabled by Total Protection)
                Text(
                    text = "AI CONTENT SHIELD TUNING",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                AdvancedToggleTile(
                    icon = Icons.Filled.Policy,
                    title = "Strict AI Content Mode",
                    subtitle = "Prioritize blocking uncertain sexualized previews & feeds",
                    checked = strictMode,
                    onCheckedChange = onToggleStrictSocialAi,
                    testTagName = "strict_social_ai_switch"
                )

                AdvancedToggleTile(
                    icon = Icons.Filled.RemoveRedEye,
                    title = "On-Device Visual & OCR Sampling",
                    subtitle = "Throttled local frame analysis on Android 11+ (zero uploads)",
                    checked = visionEnabled,
                    onCheckedChange = onToggleOnDeviceVision,
                    testTagName = "on_device_vision_switch"
                )

                // 2. DNS Upstream Provider
                Text(
                    text = "FAMILY DNS UPSTREAM PROVIDER",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DnsProvider.entries.forEach { provider ->
                        val isSelected = provider == selectedDns
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(PorcelainSurface)
                                .border(
                                    width = if (isSelected) 1.6.dp else 1.dp,
                                    color = if (isSelected) PitchBlack else CeramicBorder,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { onSelectDnsProvider(provider) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Dns,
                                contentDescription = null,
                                tint = PitchBlack,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = provider.displayName,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = InkBlack
                                )
                                Text(
                                    text = "${provider.primaryIp} • ${provider.subtitle}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkCharcoal
                                )
                            }
                            StatusPill3D(
                                label = if (isSelected) "SELECTED" else "USE",
                                active = isSelected,
                                activeColor = EmeraldCore
                            )
                        }
                    }
                }

                // 3. Live Filter Query Tester
                Text(
                    text = "CORE ENGINE DIAGNOSTIC TESTER",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                OutlinedTextField(
                    value = uiState.testQueryInput,
                    onValueChange = onTestQueryChange,
                    placeholder = {
                        Text(
                            text = "Test domain or search phrase...",
                            style = MaterialTheme.typography.bodySmall,
                            color = InkCharcoal
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            tint = PitchBlack
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PitchBlack,
                        unfocusedBorderColor = CeramicBorder,
                        focusedContainerColor = PorcelainSurface,
                        unfocusedContainerColor = PorcelainSurface,
                        cursorColor = PitchBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("advanced_filter_tester_input")
                )

                uiState.testQueryResult?.let { res ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(PorcelainSurface)
                            .border(
                                1.2.dp,
                                if (res.blocked) CrimsonAlert else EmeraldCore,
                                RoundedCornerShape(12.dp)
                            )
                            .padding(10.dp)
                    ) {
                        Text(
                            text = if (res.blocked) {
                                "BLOCKED (${res.category}): ${res.matchedRule}"
                            } else {
                                "ALLOWED: Clean non-explicit query"
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (res.blocked) CrimsonAlert else EmeraldCore
                        )
                    }
                }

                // 4. Platform Safe-Settings, System Shortcuts & PIN Security
                Text(
                    text = "SYSTEM & SECURITY CONTROLS",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                AdvancedActionRow(
                    icon = Icons.Filled.Tune,
                    title = "Official Platform Safe-Settings Guide",
                    subtitle = "Strict sensitive-content settings inside Instagram, TikTok, X, Reddit",
                    onClick = onOpenPlatformSafetyGuide,
                    testTagName = "advanced_platform_safety_button"
                )

                AdvancedActionRow(
                    icon = Icons.Filled.Lock,
                    title = if (uiState.settings.hasPinSet) "Change 4-Digit Security PIN" else "Set 4-Digit Security PIN",
                    subtitle = if (uiState.settings.hasPinSet) "Security PIN configured" else "Add an optional 4-digit PIN lock",
                    onClick = onOpenPinSetup,
                    testTagName = "advanced_pin_setup_button"
                )

                AdvancedActionRow(
                    icon = Icons.Filled.AdminPanelSettings,
                    title = "Uninstall Protection & 48h Gate",
                    subtitle = if (uiState.settings.isUninstallCooldownActive) {
                        "48-hour uninstall wait active (separate from 96h Protection Off)"
                    } else {
                        "Separate 48-hour uninstall cooldown & trusted password"
                    },
                    onClick = onOpenUninstallGate,
                    testTagName = "advanced_uninstall_gate_button"
                )

                AdvancedActionRow(
                    icon = Icons.Filled.BatteryChargingFull,
                    title = "Battery Optimization Settings",
                    subtitle = if (uiState.isBatteryOptimizationIgnored) "Unrestricted background access granted" else "Tap to disable battery restrictions",
                    onClick = onOpenBatterySettings,
                    testTagName = "advanced_battery_settings_button"
                )

                AdvancedActionRow(
                    icon = Icons.Filled.VpnLock,
                    title = "Android Always-On VPN Settings",
                    subtitle = "Enable system Always-On VPN for Aegis Shield",
                    onClick = onOpenAlwaysOnVpnSettings,
                    testTagName = "advanced_always_on_vpn_button"
                )

                AdvancedActionRow(
                    icon = Icons.Filled.RestartAlt,
                    title = "Reset Clean Streak",
                    subtitle = if (uiState.settings.totalProtectionEnabled) "Locked while Total Protection is active" else "Restart clean streak timer",
                    onClick = onResetStreak,
                    testTagName = "advanced_reset_streak_button"
                )

                AdvancedActionRow(
                    icon = Icons.Filled.DeleteSweep,
                    title = "Clear Activity History",
                    subtitle = if (uiState.settings.totalProtectionEnabled) "Sealed while Total Protection is active" else "Clear recorded block logs",
                    onClick = onClearHistory,
                    testTagName = "advanced_clear_history_button"
                )
            }

            Spacer(Modifier.height(14.dp))

            Tactile3DButton(
                text = "DONE",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                testTagName = "advanced_settings_done_button"
            )
        }
    }
}

@Composable
private fun AdvancedToggleTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTagName: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PorcelainSurface)
            .border(
                width = 1.2.dp,
                color = if (checked) PitchBlack else CeramicBorder,
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(PitchBlack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = PureWhite,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = InkBlack
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkCharcoal
            )
        }
        Spacer(Modifier.width(8.dp))
        Sculpted3DSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            testTagName = testTagName
        )
    }
}

@Composable
private fun AdvancedActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTagName: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTagName)
            .clip(RoundedCornerShape(14.dp))
            .background(PorcelainSurface)
            .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(PitchBlack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = PureWhite,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = InkBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkCharcoal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
