package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldCore
import com.example.ui.theme.InkBlack
import com.example.ui.theme.InkCharcoal
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PitchBlackTop
import com.example.ui.theme.PorcelainRecessed
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite
import kotlinx.coroutines.delay

/**
 * Play-compliant Prominent Disclosure dialog in crisp White + Pitch Black 3D style.
 */
@Composable
fun AccessibilityDisclosureDialog(
    onAcceptAndContinue: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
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
                        imageVector = Icons.Filled.VerifiedUser,
                        contentDescription = null,
                        tint = PureWhite
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = "In-App Search Guard",
                        style = MaterialTheme.typography.titleLarge,
                        color = InkBlack
                    )
                    Text(
                        text = "Accessibility Service Disclosure",
                        style = MaterialTheme.typography.labelMedium,
                        color = InkCharcoal
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = "To block adult searches inside Facebook, Instagram, TikTok, YouTube, Snapchat, Chrome, and Google Search, Aegis Shield needs Android's Accessibility Service.",
                style = MaterialTheme.typography.bodyMedium,
                color = InkBlack
            )

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PorcelainSurface)
                    .border(1.2.dp, CeramicBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DisclosurePoint("Inspects search, URL fields, captions, hashtags & recommendation cards in protected apps to block explicit or suggestive content.")
                DisclosurePoint("Runs throttled on-device ML Kit OCR & image analysis (Android 11+) to conceal suspicious or sexualized video cards without saving or uploading screenshots.")
                DisclosurePoint("Auto-exits Reels, Explore, Shorts & Spotlight feeds 24/7 while keeping Chats & normal videos working.")
                DisclosurePoint("Prevents accidental disabling in Settings while your Strict Vault Lock is armed.")
                DisclosurePoint("100% On-Device Privacy: Zero screenshots, text, history, or personal data ever leaves your phone.")
            }

            Spacer(Modifier.height(20.dp))

            Tactile3DButton(
                text = "ENABLE IN-APP GUARD",
                onClick = onAcceptAndContinue,
                modifier = Modifier.fillMaxWidth(),
                testTagName = "accept_accessibility_disclosure_button"
            )

            Spacer(Modifier.height(8.dp))

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .testTag("dismiss_accessibility_disclosure_button")
            ) {
                Text(
                    "Not Now",
                    style = MaterialTheme.typography.labelLarge,
                    color = InkBlack
                )
            }
        }
    }
}

@Composable
private fun DisclosurePoint(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(PitchBlack)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = InkBlack
        )
    }
}

/**
 * Tactile 3D Pitch-Black numeric keypad on a pure white 3D porcelain dialog.
 */
@Composable
fun PinChallengeDialog(
    title: String,
    subtitle: String,
    errorMessage: String? = null,
    onPinComplete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var entered by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Aegis3DCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentPadding = PaddingValues(22.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = PitchBlack,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = InkBlack
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = InkBlack
                    )
                }
            }

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkCharcoal
            )

            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(4) { index ->
                    val filled = index < entered.length
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 10.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(if (filled) PitchBlack else PorcelainRecessed)
                            .border(
                                width = 2.dp,
                                color = PitchBlack,
                                shape = CircleShape
                            )
                    )
                }
            }

            if (errorMessage != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = CrimsonAlert,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(Modifier.height(18.dp))

            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("C", "0", "DEL")
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        row.forEach { key ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(54.dp)
                                    .testTag("pin_key_$key")
                                    .shadow(6.dp, RoundedCornerShape(14.dp))
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(PitchBlackTop, PitchBlack)
                                        )
                                    )
                                    .clickable {
                                        when (key) {
                                            "C" -> entered = ""
                                            "DEL" -> if (entered.isNotEmpty()) {
                                                entered = entered.dropLast(1)
                                            }
                                            else -> if (entered.length < 4) {
                                                val updated = entered + key
                                                entered = updated
                                                if (updated.length == 4) {
                                                    onPinComplete(updated)
                                                    entered = ""
                                                }
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (key == "DEL") {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                                        contentDescription = "Delete digit",
                                        tint = PureWhite,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = PureWhite
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Calming 60-second 4-4-4 Box Breathing 3D orb dialog in crisp White + Pitch Black style.
 */
@Composable
fun UrgeResetBreathingDialog(
    streakText: String,
    onDismiss: () -> Unit
) {
    var secondsLeft by remember { mutableIntStateOf(60) }
    val cycleSecond = (60 - secondsLeft) % 12
    val phaseLabel = when {
        secondsLeft <= 0 -> "Urge Passed — Stay Strong"
        cycleSecond < 4 -> "Breathe In Slowly..."
        cycleSecond < 8 -> "Hold Steady..."
        else -> "Exhale & Release..."
    }
    val targetScale = when {
        secondsLeft <= 0 -> 1.0f
        cycleSecond < 4 -> 1.24f
        cycleSecond < 8 -> 1.24f
        else -> 0.86f
    }

    val orbScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
        label = "breath_orb_scale"
    )

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1000L)
            secondsLeft--
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Aegis3DCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            contentPadding = PaddingValues(24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.SelfImprovement,
                        contentDescription = null,
                        tint = PitchBlack
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Emergency Urge Reset",
                        style = MaterialTheme.typography.titleLarge,
                        color = InkBlack
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = InkBlack
                    )
                }
            }

            Text(
                text = "Urges peak and fade within minutes. Protect your $streakText streak right now.",
                style = MaterialTheme.typography.bodySmall,
                color = InkCharcoal
            )

            Spacer(Modifier.height(28.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(136.dp)
                        .graphicsLayer {
                            scaleX = orbScale
                            scaleY = orbScale
                        }
                        .shadow(22.dp, CircleShape, spotColor = Color(0x66000000))
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    Color(0xFF334155),
                                    PitchBlack,
                                    Color(0xFF000000)
                                )
                            )
                        )
                        .border(2.dp, EmeraldCore, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (secondsLeft > 0) "${secondsLeft}s" else "DONE",
                        style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Black),
                        color = PureWhite
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = phaseLabel,
                style = MaterialTheme.typography.headlineMedium,
                color = InkBlack,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text = "Put your phone down for 60 seconds, drink cold water, or step into another room.",
                style = MaterialTheme.typography.bodySmall,
                color = InkCharcoal,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(22.dp))

            Tactile3DButton(
                text = "I AM BACK IN CONTROL",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                testTagName = "urge_reset_done_button"
            )
        }
    }
}
