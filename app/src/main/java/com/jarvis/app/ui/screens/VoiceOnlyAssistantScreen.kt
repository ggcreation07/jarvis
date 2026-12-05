package com.jarvis.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.jarvis.app.R
import com.jarvis.app.platform.AssistantLaunchEvent
import com.jarvis.app.ui.components.OrbState
import com.jarvis.app.ui.components.RgbAssistantOrb
import com.jarvis.app.ui.theme.LocalJarvisColors
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

private val VoiceRed = Color(0xFFFF2A6D)
private val VoiceAmber = Color(0xFFFFB703)
private val VoiceGreen = Color(0xFF10B981)
private val VoiceCyan = Color(0xFF22D3EE)
private val VoiceBlue = Color(0xFF3B82F6)
private val VoiceViolet = Color(0xFF8B5CF6)
private val VoiceMagenta = Color(0xFFEC4899)

@Composable
fun VoiceOnlyAssistantScreen(
    orbState: OrbState,
    audioLevel: Float,
    speakingLevel: Float,
    launchEvent: AssistantLaunchEvent?,
    translucentOverlay: Boolean = false,
    onEntranceCompleted: (Long) -> Unit,
    onOrbClick: () -> Unit,
    onHideKeepSession: () -> Unit,
    onStopAssistant: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hud = LocalJarvisColors.current
    val launchId = launchEvent?.launchId ?: 0L
    val shouldAnimateEntrance = launchEvent != null && !launchEvent.entranceCompleted
    val entranceProgress = remember(launchId) {
        Animatable(if (shouldAnimateEntrance) 0f else 1f)
    }

    LaunchedEffect(launchId, shouldAnimateEntrance) {
        if (shouldAnimateEntrance && launchEvent != null) {
            entranceProgress.snapTo(0f)
            entranceProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 820, easing = FastOutSlowInEasing)
            )
            onEntranceCompleted(launchEvent.launchId)
        } else {
            entranceProgress.snapTo(1f)
        }
    }

    if (LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(onBack = onHideKeepSession)
    }

    val p = entranceProgress.value

    if (translucentOverlay) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .testTag("voice_only_orb_screen"),
            contentAlignment = Alignment.BottomCenter
        ) {
            // Subtle bottom black shadow band behind the RGB lines — leaves upper apps completely unobstructed
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.00f to Color.Transparent,
                                0.35f to Color.Black.copy(alpha = 0.44f),
                                0.72f to Color.Black.copy(alpha = 0.76f),
                                1.00f to Color.Black.copy(alpha = 0.90f)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RgbBottomWaveLines(
                    state = orbState,
                    audioLevel = audioLevel,
                    speakingLevel = speakingLevel,
                    entranceProgress = p,
                    onClick = onOrbClick,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.58f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                        .testTag("voice_only_stop_button")
                        .clickable(onClick = onStopAssistant)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = stringResource(R.string.action_stop_assistant),
                        tint = hud.danger,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.action_stop_assistant),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.94f)
                    )
                }
            }
        }
        return
    }

    val orbScale = if (p < 1f) {
        if (p < 0.52f) {
            val t = (p / 0.52f).coerceIn(0f, 1f)
            0.58f + (1.07f - 0.58f) * t
        } else {
            val t = ((p - 0.52f) / 0.48f).coerceIn(0f, 1f)
            1.07f - 0.07f * t
        }
    } else {
        1f
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("voice_only_orb_screen")
            .background(hud.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (p < 0.99f) {
                    Canvas(modifier = Modifier.size(300.dp)) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val baseRadius = size.minDimension * 0.28f
                        val sweep = Brush.sweepGradient(
                            0.00f to VoiceCyan,
                            0.26f to VoiceBlue,
                            0.52f to VoiceViolet,
                            0.76f to VoiceMagenta,
                            1.00f to VoiceCyan,
                            center = center
                        )
                        val glowAlpha = ((1f - p) * 0.45f).coerceIn(0f, 0.45f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    VoiceCyan.copy(alpha = glowAlpha),
                                    VoiceViolet.copy(alpha = glowAlpha * 0.58f),
                                    Color.Transparent
                                ),
                                center = center,
                                radius = baseRadius * (1.25f + p * 0.65f)
                            ),
                            radius = baseRadius * (1.25f + p * 0.65f),
                            center = center
                        )
                        val ringRadius = baseRadius * (0.74f + p * 1.10f)
                        val ringAlpha = ((1f - p) * 0.72f).coerceIn(0f, 0.72f)
                        rotate(degrees = p * 105f, pivot = center) {
                            drawCircle(
                                brush = sweep,
                                radius = ringRadius,
                                center = center,
                                alpha = ringAlpha,
                                style = Stroke(width = (3.2f - p * 1.8f).coerceAtLeast(1f).dp.toPx())
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.graphicsLayer {
                        scaleX = orbScale
                        scaleY = orbScale
                    }
                ) {
                    RgbAssistantOrb(
                        state = orbState,
                        audioLevel = audioLevel,
                        speakingLevel = speakingLevel,
                        sizeDp = 216.dp,
                        interactive = true,
                        onClick = onOrbClick
                    )
                }
            }

            Row(
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(50))
                    .background(hud.surfacePanel.copy(alpha = 0.92f))
                    .border(1.dp, hud.borderSubtle, RoundedCornerShape(50))
                    .testTag("voice_only_stop_button")
                    .clickable(onClick = onStopAssistant)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = stringResource(R.string.action_stop_assistant),
                    tint = hud.danger,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.action_stop_assistant),
                    style = MaterialTheme.typography.labelMedium,
                    color = hud.textPrimary
                )
            }
        }
    }
}

@Composable
private fun RgbBottomWaveLines(
    state: OrbState,
    audioLevel: Float,
    speakingLevel: Float,
    entranceProgress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var phase by remember { mutableFloatStateOf(0f) }

    val targetEnergy = when (state) {
        OrbState.IDLE -> 0.24f
        OrbState.LISTENING -> (0.58f + audioLevel.coerceIn(0f, 1f) * 0.42f).coerceIn(0.58f, 1f)
        OrbState.THINKING -> 0.72f
        OrbState.SPEAKING -> (0.62f + speakingLevel.coerceIn(0f, 1f) * 0.38f).coerceIn(0.62f, 1f)
    }
    val energy by animateFloatAsState(
        targetValue = targetEnergy,
        animationSpec = tween(durationMillis = 220),
        label = "rgbWaveEnergy"
    )

    val speedMultiplier = when (state) {
        OrbState.IDLE -> 1.6f
        OrbState.LISTENING -> 2.8f + audioLevel.coerceIn(0f, 1f) * 2.2f
        OrbState.THINKING -> 3.6f
        OrbState.SPEAKING -> 3.0f + speakingLevel.coerceIn(0f, 1f) * 2.4f
    }

    LaunchedEffect(lifecycleOwner, speedMultiplier) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var lastNs = 0L
            while (true) {
                withFrameNanos { frameNs ->
                    if (lastNs != 0L) {
                        val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                        phase = (phase + dt * speedMultiplier) % 628.3185f
                    }
                    lastNs = frameNs
                }
            }
        }
    }

    val stateDesc = when (state) {
        OrbState.IDLE -> "Jarvis assistant, tap to speak"
        OrbState.LISTENING -> "Jarvis listening, tap to stop"
        OrbState.THINKING -> "Jarvis thinking"
        OrbState.SPEAKING -> "Jarvis speaking, tap to interrupt"
    }

    val lineColors = remember {
        listOf(
            VoiceCyan,
            VoiceMagenta,
            VoiceBlue,
            VoiceGreen,
            VoiceAmber
        )
    }

    Canvas(
        modifier = modifier
            .height(92.dp)
            .graphicsLayer {
                alpha = entranceProgress.coerceIn(0f, 1f)
                translationY = (1f - entranceProgress.coerceIn(0f, 1f)) * 28f
            }
            .testTag("hero_centerpiece")
            .semantics { contentDescription = stateDesc }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
    ) {
        val w = size.width
        val h = size.height
        val midY = h * 0.56f
        val maxAmp = h * 0.34f * energy

        // Soft RGB bottom ribbon glow behind the lines
        val bottomGlowBrush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.15f to VoiceBlue.copy(alpha = 0.22f * energy),
                0.35f to VoiceCyan.copy(alpha = 0.30f * energy),
                0.52f to VoiceMagenta.copy(alpha = 0.34f * energy),
                0.70f to VoiceRed.copy(alpha = 0.26f * energy),
                0.86f to VoiceAmber.copy(alpha = 0.22f * energy),
                1.00f to Color.Transparent
            )
        )
        drawLine(
            brush = bottomGlowBrush,
            start = Offset(0f, h * 0.72f),
            end = Offset(w, h * 0.72f),
            strokeWidth = (18f + 16f * energy).dp.toPx(),
            cap = StrokeCap.Round
        )

        val steps = 72
        lineColors.forEachIndexed { idx, color ->
            val path = Path()
            val freq1 = 2.0f + idx * 0.42f
            val freq2 = 3.5f + idx * 0.35f
            val phaseShift = idx * 1.15f
            val speedFactor = if (idx % 2 == 0) 1f else -1.18f
            val ampScale = 1f - idx * 0.11f

            for (i in 0..steps) {
                val u = i.toFloat() / steps.toFloat()
                val x = u * w
                // Smooth taper to 0 at edges so there are zero hard or square cutoffs
                val envelope = sin(PI * u).toFloat().coerceAtLeast(0f).pow(1.45f)
                val wave1 = sin((u * 2f * PI.toFloat() * freq1) + phase * speedFactor + phaseShift)
                val wave2 = sin((u * 2f * PI.toFloat() * freq2) - phase * (speedFactor * 0.7f) + phaseShift * 0.6f)
                val yOffset = (wave1 * 0.68f + wave2 * 0.32f) * maxAmp * ampScale * envelope
                val y = midY + yOffset
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }

            // Outer soft RGB bloom
            drawPath(
                path = path,
                color = color.copy(alpha = 0.28f),
                style = Stroke(
                    width = (6.5f + energy * 3.5f).dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
            // Crisp bright inner core wave line
            drawPath(
                path = path,
                color = color.copy(alpha = 0.92f),
                style = Stroke(
                    width = (2.1f + (if (idx == 0) 0.7f else 0f)).dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}
