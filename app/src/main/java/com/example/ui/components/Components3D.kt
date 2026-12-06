package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.CeramicBorder
import com.example.ui.theme.EmeraldCore
import com.example.ui.theme.InkBlack
import com.example.ui.theme.LocalAegisColors
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.PitchBlackBottom
import com.example.ui.theme.PitchBlackTop
import com.example.ui.theme.PorcelainRecessed
import com.example.ui.theme.PorcelainSurface
import com.example.ui.theme.PureWhite

/**
 * Sculpted 3D Pure White Porcelain Card with soft realistic drop shadow,
 * subtle 3D bottom lip thickness, and crisp architectural bevel border.
 */
@Composable
fun Aegis3DCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    accentGlow: Color? = null,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && onClick != null) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "card_press_scale"
    )

    val cardBrush = Brush.verticalGradient(
        colors = listOf(
            PureWhite,
            Color(0xFFFAFCFF),
            PorcelainSurface
        )
    )

    val borderBrush = Brush.verticalGradient(
        colors = listOf(
            Color(0xFFE5EAF2),
            CeramicBorder,
            Color(0xFFB8C3D1)
        )
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (isPressed && onClick != null) 4.dp else 12.dp,
                shape = shape,
                ambientColor = Color(0x2E000000),
                spotColor = Color(0x36000000)
            )
            .clip(shape)
            .background(cardBrush)
            .border(width = 1.4.dp, brush = borderBrush, shape = shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = androidx.compose.material3.ripple(color = PitchBlack),
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * Physical 3D extruded Pitch-Black hardware button with specular top rim,
 * thick matte black 3D base lip, crisp white extra-bold label, and press depth.
 */
@Composable
fun Tactile3DButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    containerTopColor: Color = PitchBlackTop,
    containerBottomColor: Color = PitchBlack,
    bevelEdgeColor: Color = PitchBlackBottom,
    contentColor: Color = PureWhite,
    enabled: Boolean = true,
    testTagName: String? = null
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressOffset by animateDpAsState(
        targetValue = if (isPressed && enabled) 4.dp else 0.dp,
        animationSpec = spring(stiffness = Spring.StiffnessHigh),
        label = "btn_3d_offset"
    )
    val shape = RoundedCornerShape(18.dp)

    Box(
        modifier = modifier
            .then(if (testTagName != null) Modifier.testTag(testTagName) else Modifier)
            .minimumInteractiveComponentSize()
            .height(60.dp)
    ) {
        // Thick 3D extruded bottom base
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 5.dp)
                .shadow(
                    elevation = if (isPressed) 3.dp else 12.dp,
                    shape = shape,
                    ambientColor = Color(0x40000000),
                    spotColor = Color(0x55000000)
                )
                .clip(shape)
                .background(if (enabled) bevelEdgeColor else Color(0xFF94A3B8))
        )

        // Raised Pitch-Black tactile face
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .offset(y = pressOffset)
                .clip(shape)
                .background(
                    brush = if (enabled) {
                        Brush.verticalGradient(
                            colors = listOf(containerTopColor, containerBottomColor)
                        )
                    } else {
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFFCBD5E1), Color(0xFF94A3B8))
                        )
                    }
                )
                .border(
                    width = 1.2.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (enabled) 0.28f else 0.4f),
                            Color.Black.copy(alpha = 0.6f)
                        )
                    ),
                    shape = shape
                )
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = androidx.compose.material3.ripple(color = PureWhite),
                    role = Role.Button
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 20.dp)
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (enabled) contentColor else Color(0xFF334155),
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black),
                    color = if (enabled) contentColor else Color(0xFF334155)
                )
            }
        }
    }
}

/**
 * Handcrafted 3D pill toggle: Pitch-Black track with raised pure white 3D sphere when ON,
 * recessed light ceramic track with dark charcoal 3D sphere when OFF.
 */
@Composable
fun Sculpted3DSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = PitchBlack,
    testTagName: String? = null
) {
    val haptic = LocalHapticFeedback.current
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 24.dp else 3.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "switch_3d_thumb"
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) activeColor else PorcelainRecessed,
        animationSpec = tween(220),
        label = "switch_3d_track"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) PitchBlack else Color(0xFFB8C4D4),
        animationSpec = tween(220),
        label = "switch_3d_border"
    )

    Box(
        modifier = modifier
            .then(if (testTagName != null) Modifier.testTag(testTagName) else Modifier)
            .minimumInteractiveComponentSize()
            .clickable(
                enabled = enabled,
                role = Role.Switch,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(!checked)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(54.dp)
                .height(31.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(1.5.dp, borderColor, CircleShape),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(24.dp)
                    .shadow(
                        elevation = 5.dp,
                        shape = CircleShape,
                        spotColor = Color(0x66000000)
                    )
                    .clip(CircleShape)
                    .background(
                        brush = Brush.radialGradient(
                            colors = if (checked) {
                                listOf(PureWhite, Color(0xFFE2E8F0), Color(0xFFCBD5E1))
                            } else {
                                listOf(Color(0xFF475569), Color(0xFF1E293B), PitchBlack)
                            },
                            center = Offset(16f, 14f),
                            radius = 38f
                        )
                    )
                    .border(
                        width = 1.dp,
                        color = if (checked) PureWhite else Color(0xFF64748B),
                        shape = CircleShape
                    )
            )
        }
    }
}

/**
 * Interactive real-3D centerpiece shield medallion resting on a pure white studio canvas.
 * Physically tilts via gravity sensor & finger drag, framed by a 3D orbital defense ring
 * and realistic studio drop shadow.
 */
@Composable
fun Shield3DCenterpiece(
    isVpnActive: Boolean,
    isAccessibilityActive: Boolean,
    isVaultLocked: Boolean,
    tilt: Tilt3DState,
    onTapShield: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAegisColors.current
    val density = LocalDensity.current.density
    val fullyArmed = isVpnActive && isAccessibilityActive
    val partiallyArmed = isVpnActive || isAccessibilityActive

    var touchRotX by remember { mutableFloatStateOf(0f) }
    var touchRotY by remember { mutableFloatStateOf(0f) }

    val animRotX by animateFloatAsState(
        targetValue = (tilt.pitchDeg + touchRotX).coerceIn(-18f, 18f),
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "shield_rot_x"
    )
    val animRotY by animateFloatAsState(
        targetValue = (tilt.rollDeg + touchRotY).coerceIn(-18f, 18f),
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "shield_rot_y"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "shield_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.10f,
        targetValue = 0.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shield_glow_alpha"
    )
    val orbitRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(22000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbit_spin"
    )

    val coreAccent = when {
        fullyArmed -> colors.emerald
        partiallyArmed -> colors.sapphire
        else -> PitchBlack
    }

    Box(
        modifier = modifier
            .size(256.dp)
            .testTag("shield_3d_centerpiece")
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        touchRotX = 0f
                        touchRotY = 0f
                    },
                    onDragCancel = {
                        touchRotX = 0f
                        touchRotY = 0f
                    }
                ) { change, dragAmount ->
                    change.consume()
                    touchRotY = (touchRotY + dragAmount.x * 0.12f).coerceIn(-16f, 16f)
                    touchRotX = (touchRotX - dragAmount.y * 0.12f).coerceIn(-16f, 16f)
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapShield
            ),
        contentAlignment = Alignment.Center
    ) {
        // Subtle ambient halo + precision 3-layer orbital defense dial on white
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreAccent.copy(alpha = if (partiallyArmed) pulseAlpha else 0.10f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )

            // Machined outer track ring
            val ringRadius = radius - 14.dp.toPx()
            drawCircle(
                color = Color(0xFFE2E8F0),
                radius = ringRadius,
                center = center,
                style = Stroke(width = 7.dp.toPx())
            )

            val arcSize = Size(ringRadius * 2f, ringRadius * 2f)
            val topLeft = Offset(center.x - ringRadius, center.y - ringRadius)

            // Arc 1: Local DNS Firewall VPN
            drawArc(
                color = if (isVpnActive) colors.emerald else Color(0xFFCBD5E1),
                startAngle = -85f + if (fullyArmed) orbitRotation * 0.15f else 0f,
                sweepAngle = 104f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
            )

            // Arc 2: In-App Social & Search Guard
            drawArc(
                color = if (isAccessibilityActive) PitchBlack else Color(0xFFCBD5E1),
                startAngle = 35f + if (fullyArmed) orbitRotation * 0.15f else 0f,
                sweepAngle = 104f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
            )

            // Arc 3: Strict Accountability Vault
            drawArc(
                color = if (isVaultLocked) colors.amber else Color(0xFFCBD5E1),
                startAngle = 155f + if (fullyArmed) orbitRotation * 0.15f else 0f,
                sweepAngle = 104f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // Physical 3D Tilting Black-Ceramic Medallion Housing the 3D Shield
        Box(
            modifier = Modifier
                .size(204.dp)
                .graphicsLayer {
                    rotationX = animRotX
                    rotationY = animRotY
                    cameraDistance = 12f * density
                }
                .shadow(
                    elevation = 24.dp,
                    shape = CircleShape,
                    ambientColor = Color(0x55000000),
                    spotColor = Color(0x77000000)
                )
                .clip(CircleShape)
                .background(Color(0xFF0B1118))
                .border(
                    width = 3.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF475569),
                            PitchBlack,
                            Color(0xFF000000)
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(450f, 450f)
                    ),
                    shape = CircleShape
                )
                .drawWithContent {
                    drawContent()
                    val glareX = size.width * (0.5f - animRotY / 42f)
                    val glareY = size.height * (0.35f - animRotX / 42f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.22f),
                                Color.Transparent
                            ),
                            center = Offset(glareX, glareY),
                            radius = size.minDimension * 0.55f
                        )
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(
                    id = if (partiallyArmed) {
                        R.drawable.img_shield_active_3d_1796476473301
                    } else {
                        R.drawable.img_shield_paused_3d_1796476473990
                    }
                ),
                contentDescription = stringResource(R.string.cd_shield_orb),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(6.dp)
                    .clip(CircleShape)
            )
        }
    }
}

/**
 * Bold high-contrast status badge: solid pitch-black with bold white text when active,
 * crisp porcelain with bold black border & black text when standby.
 */
@Composable
fun StatusPill3D(
    label: String,
    active: Boolean,
    activeColor: Color = EmeraldCore,
    modifier: Modifier = Modifier
) {
    val shape = CircleShape
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (active) PitchBlack else PorcelainSurface)
            .border(
                width = 1.4.dp,
                color = if (active) PitchBlack else Color(0xFFCBD5E1),
                shape = shape
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (active) activeColor else Color(0xFF64748B))
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Black),
            color = if (active) PureWhite else InkBlack
        )
    }
}
