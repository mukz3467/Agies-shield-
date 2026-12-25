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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnLock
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.model.DnsProvider
import com.example.engine.diagnostics.AegisLiveDiagnostics
import com.example.engine.protection.PlatformAlgorithmChecklist
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.CrimsonAlert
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
 * Advanced Settings & Diagnostics modal dialog.
 * Moves secondary configuration controls (Strict AI toggle, Vision toggle, DNS provider,
 * query filter tester, PIN setup, battery/VPN shortcuts, streak/history management) off the
 * minimalist Home Screen while preserving full power-user access.
 */
@Composable
fun AdvancedSettingsDialog(
    uiState: AegisUiState,
    onToggleBlockShortFormFeeds: (Boolean) -> Unit,
    onToggleStrictSocialAi: (Boolean) -> Unit,
    onToggleOnDeviceVision: (Boolean) -> Unit,
    onSelectDnsProvider: (DnsProvider) -> Unit,
    onTestQueryChange: (String) -> Unit,
    onOpenPrivateDnsSettings: () -> Unit,
    onCopyPrivateDnsHostname: (String) -> Unit,
    onOpenPlatformApp: (String) -> Unit,
    onCopyDiagnosticLog: (String) -> Unit,
    onClearDiagnosticLog: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAlwaysOnVpnSettings: () -> Unit,
    onOpenPinSetup: () -> Unit,
    onOpenUninstallGate: () -> Unit,
    onResetStreak: () -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    val blockShortForm = uiState.settings.blockShortFormFeeds
    val strictMode = uiState.settings.strictSocialAiMode
    val visionEnabled = uiState.settings.onDeviceVisualSamplingEnabled
    val selectedDns = uiState.settings.dnsProvider
    val liveLogs by AegisLiveDiagnostics.entries.collectAsStateWithLifecycle()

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
                // 1. Feed & Content Shield Tuning
                Text(
                    text = "FEED & CONTENT SHIELD TUNING",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                AdvancedToggleTile(
                    icon = Icons.Filled.Block,
                    title = "Block Reels, Shorts & Explore",
                    subtitle = "Stops Instagram Reels/Explore, YouTube Shorts, FB Reels, TikTok FYP & Spotlight (DMs & normal videos stay open)",
                    checked = blockShortForm,
                    onCheckedChange = onToggleBlockShortFormFeeds,
                    testTagName = "block_short_form_feeds_switch"
                )

                AdvancedToggleTile(
                    icon = Icons.Filled.Policy,
                    title = "Strict AI Content Mode",
                    subtitle = "Prioritize blocking explicit sexualized previews & feeds",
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

                // 1b. OS Private DNS & Platform Algorithm Clean Checklist
                Text(
                    text = "PRIVATE DNS & ALGORITHM CLEANUP",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PorcelainSurface)
                        .border(1.dp, CeramicBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = null,
                            tint = EmeraldCore,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Stop Chrome & SIM DNS Bypass (Recommended)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = InkBlack
                        )
                    }
                    Text(
                        text = "Android Settings → Network & Internet → Private DNS → Private DNS provider hostname:",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkMuted
                    )
                    Text(
                        text = PlatformAlgorithmChecklist.PRIVATE_DNS_CLEANBROWSING_ADULT,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = InkBlack
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = {
                                onCopyPrivateDnsHostname(PlatformAlgorithmChecklist.PRIVATE_DNS_CLEANBROWSING_ADULT)
                            },
                            modifier = Modifier.testTag("copy_private_dns_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null,
                                tint = InkBlack,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Hostname", color = InkBlack, fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            onClick = onOpenPrivateDnsSettings,
                            modifier = Modifier.testTag("open_private_dns_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = EmeraldCore,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Open DNS Settings", color = EmeraldCore, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PorcelainSurface)
                        .border(1.dp, CeramicBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = InkBlack,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Reset Social Media Algorithms (2-Min Guide)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = InkBlack
                        )
                    }
                    PlatformAlgorithmChecklist.PLATFORM_GUIDES.forEach { guide ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(PureWhite)
                                .border(1.dp, CeramicBorder, RoundedCornerShape(10.dp))
                                .clickable { onOpenPlatformApp(guide.packageName) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = guide.platformName,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = InkBlack
                                )
                                Text(
                                    text = guide.stepsSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkMuted
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open ${guide.platformName}",
                                tint = InkCharcoal,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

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
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) PureWhite else PorcelainSurface)
                                .border(
                                    width = if (isSelected) 1.4.dp else 1.dp,
                                    color = if (isSelected) EmeraldCore else CeramicBorder,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable { onSelectDnsProvider(provider) }
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (isSelected) EmeraldContainer else PorcelainRecessed),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Dns,
                                    contentDescription = null,
                                    tint = if (isSelected) EmeraldCore else InkCharcoal,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = provider.displayName,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = InkBlack
                                )
                                Text(
                                    text = "${provider.primaryIp} • ${provider.subtitle}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkMuted
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = if (isSelected) {
                                    Icons.Filled.CheckCircle
                                } else {
                                    Icons.Filled.RadioButtonUnchecked
                                },
                                contentDescription = if (isSelected) "Selected" else "Select",
                                tint = if (isSelected) EmeraldCore else CeramicBorder,
                                modifier = Modifier.size(22.dp)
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

                // 3b. Live On-Device Diagnostic Log (zero uploads, real-time status)
                Text(
                    text = "LIVE ON-DEVICE DIAGNOSTIC LOG",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PorcelainSurface)
                        .border(1.dp, CeramicBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                        .testTag("live_diagnostic_log_card"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.BugReport,
                                contentDescription = null,
                                tint = InkBlack,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "VPN=${if (uiState.isVpnRunning) "ON" else "OFF"} • DNS=${uiState.dnsRequestsReceived} (${uiState.dnsRequestsBlocked} blk) • A11Y=${if (uiState.isAccessibilityConnected) "ON" else "OFF"}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = InkBlack
                            )
                        }
                    }

                    Text(
                        text = "Frames=${uiState.visualFramesAnalyzed} • Vision=${uiState.visualAnalysisState.name}${uiState.lastVpnError?.let { " • VPN Err: $it" } ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkMuted
                    )

                    if (liveLogs.isEmpty()) {
                        Text(
                            text = "No live events yet. Enable protection and open Chrome or Instagram to see real-time logs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = InkMuted
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(PureWhite)
                                .border(1.dp, CeramicBorder, RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            liveLogs.take(12).forEach { entry ->
                                Text(
                                    text = entry.formatLine(),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.5.sp
                                    ),
                                    color = if (entry.isWarning) CrimsonAlert else InkBlack
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = { onCopyDiagnosticLog(AegisLiveDiagnostics.formatExportText()) },
                            modifier = Modifier.testTag("copy_diagnostic_log_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null,
                                tint = InkBlack,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Log", color = InkBlack, fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            onClick = onClearDiagnosticLog,
                            modifier = Modifier.testTag("clear_diagnostic_log_button")
                        ) {
                            Text("Clear", color = InkMuted, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // 4. System Shortcuts & PIN Security
                Text(
                    text = "SYSTEM & SECURITY CONTROLS",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                    color = InkBlack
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
                    title = if (com.example.engine.ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                        "Uninstall & Test Mode (Unlocked)"
                    } else {
                        "Uninstall Protection & 48h Gate"
                    },
                    subtitle = if (com.example.engine.ContentFilterEngine.ALLOW_INSTANT_UNINSTALL) {
                        "Anti-uninstall locks & cooldowns OFF — uninstall anytime"
                    } else if (uiState.settings.isUninstallCooldownActive) {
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
                width = 1.dp,
                color = CeramicBorder,
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (checked) EmeraldContainer else PorcelainRecessed),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) EmeraldCore else InkCharcoal,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = InkBlack
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkMuted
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
            .border(1.dp, CeramicBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(PorcelainRecessed),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = InkBlack,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = InkBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = InkMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}
