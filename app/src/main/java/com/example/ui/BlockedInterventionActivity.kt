package com.example.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.prefs.AegisSettings
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.ui.components.Aegis3DCard
import com.example.ui.components.StatusPill3D
import com.example.ui.components.Tactile3DButton
import com.example.ui.components.UrgeResetBreathingDialog
import com.example.ui.theme.AegisShieldTheme
import com.example.ui.theme.EmeraldCore
import com.example.ui.theme.InkBlack
import com.example.ui.theme.InkCharcoal
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PureWhite

/**
 * Full-screen crisp White + Pitch Black 3D intervention screen launched immediately
 * whenever AegisAccessibilityService intercepts pornography, Incognito mode,
 * a bypass VPN/Tor app, or a Settings/Uninstall tamper attempt.
 */
class BlockedInterventionActivity : ComponentActivity() {

    private var platformName by mutableStateOf("Protected App")
    private var layer by mutableStateOf("In-App Search Guard")
    private var rule by mutableStateOf("Adult Content Filter")
    private var isNightGuard by mutableStateOf(false)

    private fun updateFromIntent(sourceIntent: Intent?) {
        platformName = sourceIntent?.getStringExtra(EXTRA_PLATFORM_NAME) ?: "Protected App"
        layer = sourceIntent?.getStringExtra(EXTRA_LAYER) ?: "In-App Search Guard"
        rule = sourceIntent?.getStringExtra(EXTRA_RULE) ?: "Adult Content Filter"
        isNightGuard = ContentFilterEngine.isNightStrictWindowNow()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        updateFromIntent(intent)
    }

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

        updateFromIntent(intent)
        val repository = AegisRepository.getInstance(applicationContext)

        setContent {
            AegisShieldTheme {
                var showBreathing by remember { mutableStateOf(false) }
                val settings by repository.settingsFlow.collectAsStateWithLifecycle(
                    initialValue = AegisSettings()
                )
                val totalBlocked by repository.totalBlockedCountFlow.collectAsStateWithLifecycle(
                    initialValue = 0
                )

                val streakLabel = remember(settings.streakStartMs) {
                    val elapsedMs = if (settings.streakStartMs > 0L) {
                        (System.currentTimeMillis() - settings.streakStartMs).coerceAtLeast(0L)
                    } else 0L
                    val mins = elapsedMs / 60_000L
                    val days = mins / (60 * 24)
                    val hours = (mins % (60 * 24)) / 60
                    when {
                        days > 0 -> "${days}d ${hours}h"
                        hours > 0 -> "${hours}h ${mins % 60}m"
                        else -> "${mins}m"
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(PureWhite)
                        .safeDrawingPadding()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 500.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        StatusPill3D(
                            label = if (isNightGuard) {
                                "NIGHT GUARD INTERCEPT (7PM–6AM)"
                            } else {
                                "INTERCEPTED BY AEGIS SHIELD"
                            },
                            active = true,
                            activeColor = EmeraldCore
                        )

                        Spacer(Modifier.height(20.dp))

                        Box(
                            modifier = Modifier
                                .size(168.dp)
                                .shadow(24.dp, CircleShape, spotColor = Color(0x66000000))
                                .clip(CircleShape)
                                .border(3.dp, PitchBlack, CircleShape)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.img_shield_active_3d_1796476473301),
                                contentDescription = stringResource(R.string.cd_shield_orb),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        Spacer(Modifier.height(20.dp))

                        Text(
                            text = "Blocked on $platformName",
                            style = MaterialTheme.typography.headlineLarge,
                            color = InkBlack,
                            textAlign = TextAlign.Center
                        )

                        Spacer(Modifier.height(8.dp))

                        Text(
                            text = if (isNightGuard) {
                                "Late-night urges are temporary. Put your phone down and protect your $streakLabel clean streak right now."
                            } else {
                                "Take a deep breath. You built this wall to protect your mind — protect your $streakLabel clean streak."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = InkCharcoal,
                            textAlign = TextAlign.Center
                        )

                        Spacer(Modifier.height(16.dp))

                        Aegis3DCard(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "STREAK: $streakLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkBlack
                                )
                                Text(
                                    text = "TOTAL BLOCKED: $totalBlocked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkBlack
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "${layer.uppercase()} • $rule",
                                style = MaterialTheme.typography.titleSmall,
                                color = InkBlack
                            )
                        }

                        Spacer(Modifier.height(20.dp))

                        Tactile3DButton(
                            text = "START 60s URGE RESET",
                            icon = Icons.Filled.SelfImprovement,
                            onClick = { showBreathing = true },
                            modifier = Modifier.fillMaxWidth(),
                            testTagName = "intervention_breathing_button"
                        )

                        Spacer(Modifier.height(12.dp))

                        Tactile3DButton(
                            text = "RETURN TO SAFETY",
                            icon = Icons.Filled.Home,
                            onClick = { finish() },
                            modifier = Modifier.fillMaxWidth(),
                            testTagName = "intervention_close_button"
                        )
                    }
                }

                if (showBreathing) {
                    UrgeResetBreathingDialog(
                        streakText = streakLabel,
                        onDismiss = {
                            showBreathing = false
                            finish()
                        }
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_PLATFORM_NAME = "extra_platform_name"
        const val EXTRA_LAYER = "extra_layer"
        const val EXTRA_RULE = "extra_rule"
    }
}
