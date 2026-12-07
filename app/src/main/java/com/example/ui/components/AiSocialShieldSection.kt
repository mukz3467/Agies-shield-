package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PersonOff
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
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
import com.example.data.local.BlockEventEntity
import com.example.data.local.RuleTypes
import com.example.data.local.ShieldLayers
import com.example.engine.social.PlatformSafetySettingItem
import com.example.engine.social.PlatformSafetySettingsGuide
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSocialContentShieldSection(
    uiState: AegisUiState,
    onToggleStrictSocialAi: (Boolean) -> Unit,
    onToggleOnDeviceVision: (Boolean) -> Unit,
    onOpenPlatformSafetyGuide: () -> Unit,
    onAddBlockedHandle: (String) -> Unit,
    onDeleteBlockedRule: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val isActive = uiState.isAiSocialShieldActive
    val strictMode = uiState.settings.strictSocialAiMode
    val visionEnabled = uiState.settings.onDeviceVisualSamplingEnabled
    var handleInput by remember { mutableStateOf("") }
    val blockedKeywords = uiState.customRules.filter { it.type == RuleTypes.KEYWORD }

    Aegis3DCard(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .testTag("ai_social_content_shield_section"),
        contentPadding = PaddingValues(18.dp)
    ) {
        // Section Header + Live Status Pill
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
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(PitchBlack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = PureWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "AI Social Media Content Shield",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black),
                        color = InkBlack,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isActive) {
                            "ON-DEVICE MULTI-LAYER FEED FILTER"
                        } else {
                            "ENABLE SOCIAL GUARD TO ACTIVATE"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = InkCharcoal
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            StatusPill3D(
                label = when {
                    !isActive -> "STANDBY"
                    strictMode -> "STRICT"
                    else -> "ACTIVE"
                },
                active = isActive,
                activeColor = if (strictMode) EmeraldCore else AmberStandby
            )
        }

        Spacer(Modifier.height(14.dp))

        // Live Real Counters Row (zero simulated values)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AiMetricTile(
                icon = Icons.Filled.Shield,
                value = "${uiState.activePlatformsCount}/${uiState.platforms.size}",
                label = "PLATFORMS",
                testTagName = "ai_metric_platforms",
                modifier = Modifier.weight(1f)
            )
            AiMetricTile(
                icon = Icons.Filled.Block,
                value = uiState.aiBlockedCount.toString(),
                label = "AI BLOCKED",
                testTagName = "ai_metric_blocked",
                modifier = Modifier.weight(1f)
            )
            AiMetricTile(
                icon = Icons.Filled.VisibilityOff,
                value = uiState.aiSuspiciousCount.toString(),
                label = "SUSPICIOUS",
                testTagName = "ai_metric_suspicious",
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(12.dp))

        // Supported Platform Coverage Pills
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SUPPORTED_PLATFORM_CHIPS.forEach { label ->
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(PorcelainSurface)
                        .border(1.dp, CeramicBorder, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = InkBlack
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Strict Protection Mode Toggle
        AiControlRow(
            icon = Icons.Filled.Policy,
            title = "Strict Protection Mode",
            subtitle = "Prioritizes blocking uncertain sexualized recommendations & previews",
            checked = strictMode,
            onCheckedChange = onToggleStrictSocialAi,
            testTagName = "strict_social_ai_switch"
        )

        Spacer(Modifier.height(10.dp))

        // On-Device Vision & OCR Frame Sampling Toggle
        AiControlRow(
            icon = Icons.Filled.RemoveRedEye,
            title = "On-Device Vision & OCR",
            subtitle = "Local ML Kit image + text frame sampling (Android 11+, zero uploads)",
            checked = visionEnabled,
            onCheckedChange = onToggleOnDeviceVision,
            testTagName = "on_device_vision_switch"
        )

        Spacer(Modifier.height(14.dp))

        // Official Platform Sensitive-Content Settings Button
        Tactile3DButton(
            text = "OFFICIAL PLATFORM SAFE-SETTINGS",
            icon = Icons.Filled.Tune,
            onClick = onOpenPlatformSafetyGuide,
            modifier = Modifier.fillMaxWidth(),
            testTagName = "open_platform_safety_guide_button"
        )

        Spacer(Modifier.height(16.dp))

        // Block Specific Influencer / Account / Keyword across Instagram & all social apps
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Filled.PersonOff,
                contentDescription = null,
                tint = PitchBlack,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "BLOCK INFLUENCER / ACCOUNT / KEYWORD",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                color = InkBlack
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = handleInput,
                onValueChange = { handleInput = it },
                placeholder = {
                    Text(
                        text = "@username or influencer name",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkCharcoal
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = InkBlack),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PitchBlack,
                    unfocusedBorderColor = CeramicBorder,
                    focusedContainerColor = PorcelainSurface,
                    unfocusedContainerColor = PorcelainSurface,
                    cursorColor = PitchBlack
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("block_influencer_input")
            )

            Box(
                modifier = Modifier
                    .height(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(PitchBlack)
                    .clickable {
                        val cleaned = handleInput.trim().removePrefix("@")
                        if (cleaned.length >= 2) {
                            onAddBlockedHandle(cleaned)
                            handleInput = ""
                        }
                    }
                    .padding(horizontal = 14.dp)
                    .testTag("block_influencer_add_button"),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "Block influencer",
                        tint = PureWhite,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "BLOCK",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                        color = PureWhite
                    )
                }
            }
        }

        if (blockedKeywords.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                blockedKeywords.take(12).forEach { rule ->
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(PitchBlack)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = rule.pattern,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = PureWhite
                        )
                        if (!uiState.settings.permanentLockEnabled) {
                            Spacer(Modifier.width(5.dp))
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove ${rule.pattern}",
                                tint = PureWhite,
                                modifier = Modifier
                                    .size(13.dp)
                                    .clickable { onDeleteBlockedRule(rule.id) }
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Real Protection Activity History (backed by Room block_events)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Filled.History,
                contentDescription = null,
                tint = PitchBlack,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "PROTECTION ACTIVITY HISTORY",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
                color = InkBlack
            )
        }

        Spacer(Modifier.height(8.dp))

        val recentItems = uiState.recentBlocks.take(6)
        if (recentItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PorcelainSurface)
                    .border(1.dp, CeramicBorder, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = "No blocked or suspicious activity recorded yet. Real detections across feeds, recommendations, and browsers will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkCharcoal
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_activity_history_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recentItems.forEach { event ->
                    ActivityHistoryRow(
                        event = event,
                        nowEpochMs = uiState.nowEpochMs
                    )
                }
            }
        }
    }
}

@Composable
private fun AiMetricTile(
    icon: ImageVector,
    value: String,
    label: String,
    testTagName: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .testTag(testTagName)
            .clip(RoundedCornerShape(14.dp))
            .background(PorcelainSurface)
            .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = PitchBlack,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
            color = InkBlack,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = InkCharcoal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AiControlRow(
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
private fun ActivityHistoryRow(
    event: BlockEventEntity,
    nowEpochMs: Long
) {
    val isSuspicious = event.layer == ShieldLayers.AI_FEED_SUSPICIOUS
    val badgeText = when (event.layer) {
        ShieldLayers.AI_FEED_BLOCKED -> "AI BLOCKED"
        ShieldLayers.AI_FEED_SUSPICIOUS -> "SUSPICIOUS"
        ShieldLayers.DNS_FIREWALL -> "DNS"
        ShieldLayers.SHORT_VIDEO_GUARD -> "FEED"
        ShieldLayers.TAMPER_GUARD -> "ANTI-BYPASS"
        else -> "BLOCKED"
    }
    val badgeDotColor = if (isSuspicious) AmberStandby else CrimsonAlert

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PorcelainSurface)
            .border(1.dp, CeramicBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = event.platformName,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = InkBlack,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = formatRelativeTime(event.timestamp, nowEpochMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = InkCharcoal
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = event.matchedRule,
                style = MaterialTheme.typography.bodySmall,
                color = InkCharcoal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(PitchBlack)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(badgeDotColor)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = PureWhite
            )
        }
    }
}

@Composable
fun PlatformSafetySettingsDialog(
    onLaunchPlatformApp: (PlatformSafetySettingItem) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Aegis3DCard(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .padding(horizontal = 18.dp, vertical = 20.dp),
            contentPadding = PaddingValues(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Official Platform Safe-Settings",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                        color = InkBlack
                    )
                    Text(
                        text = "STRICT SENSITIVE-CONTENT CONTROLS",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkCharcoal
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_platform_safety_dialog_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = InkBlack
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Honest technical disclosure
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PorcelainSurface)
                    .border(1.2.dp, PitchBlack, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = PlatformSafetySettingsGuide.HONESTY_DISCLOSURE,
                    style = MaterialTheme.typography.bodySmall,
                    color = InkBlack
                )
            }

            Spacer(Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(PlatformSafetySettingsGuide.PLATFORMS, key = { it.platformName }) { item ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(PorcelainSurface)
                            .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.platformName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Black),
                                color = InkBlack
                            )
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(PitchBlack)
                                    .clickable { onLaunchPlatformApp(item) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "OPEN APP",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = PureWhite
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = "Open ${item.platformName}",
                                    tint = PureWhite,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Aegis Covers: ${item.supportedSurfaces}",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkCharcoal
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Official Setting: ${item.officialSettingName}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = InkBlack
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.officialSteps,
                            style = MaterialTheme.typography.bodySmall,
                            color = InkCharcoal
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Tactile3DButton(
                text = "DONE",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                testTagName = "done_platform_safety_dialog_button"
            )
        }
    }
}

private fun formatRelativeTime(eventEpochMs: Long, nowEpochMs: Long): String {
    val diffSec = ((nowEpochMs - eventEpochMs).coerceAtLeast(0L)) / 1000L
    return when {
        diffSec < 60L -> "Just now"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}

private val SUPPORTED_PLATFORM_CHIPS = listOf(
    "Facebook",
    "Instagram",
    "TikTok",
    "YouTube",
    "Snapchat",
    "Reddit",
    "X (Twitter)",
    "Browsers"
)
