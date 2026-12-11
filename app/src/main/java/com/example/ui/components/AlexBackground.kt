package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class StarNode(
    val xFraction: Float,
    val yFraction: Float,
    val radiusDp: Float,
    val phaseOffset: Float
)

@Composable
fun AlexAtmosphericBackground(
    isDark: Boolean,
    isActive: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val baseBg = MaterialTheme.colorScheme.background
    val surfaceBg = MaterialTheme.colorScheme.surface

    val transition = rememberInfiniteTransition(label = "alex_bg_motion")
    val driftProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora_drift"
    )
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.75f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "aurora_pulse"
    )

    val starNodes = remember {
        listOf(
            StarNode(0.14f, 0.12f, 1.4f, 0.2f),
            StarNode(0.82f, 0.10f, 1.8f, 1.1f),
            StarNode(0.28f, 0.27f, 1.1f, 2.3f),
            StarNode(0.68f, 0.24f, 1.5f, 3.0f),
            StarNode(0.10f, 0.48f, 1.3f, 0.9f),
            StarNode(0.91f, 0.42f, 1.6f, 2.1f),
            StarNode(0.45f, 0.16f, 1.2f, 4.2f),
            StarNode(0.76f, 0.68f, 1.5f, 1.6f),
            StarNode(0.21f, 0.76f, 1.7f, 3.5f),
            StarNode(0.58f, 0.85f, 1.2f, 0.4f),
            StarNode(0.88f, 0.80f, 1.4f, 2.8f),
            StarNode(0.35f, 0.62f, 1.0f, 5.1f)
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val maxDim = size.maxDimension

            // 1. Rich multi-stop backdrop gradient
            val backdropColors = if (isDark) {
                listOf(
                    baseBg,
                    Color(0xFF0A1328),
                    surfaceBg,
                    Color(0xFF060A15)
                )
            } else {
                listOf(
                    baseBg,
                    Color(0xFFE7F2FE),
                    Color(0xFFF0F6FF),
                    baseBg
                )
            }
            drawRect(
                brush = Brush.verticalGradient(colors = backdropColors)
            )

            // 2. Drifting holographic aurora blooms
            val boost = if (isActive) 1.35f else 1.0f
            val cyanCenter = Offset(
                x = w * (0.48f + 0.10f * cos(driftProgress)),
                y = h * (0.18f + 0.04f * sin(driftProgress))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primary.copy(alpha = (if (isDark) 0.24f else 0.18f) * pulseAlpha * boost),
                        primary.copy(alpha = (if (isDark) 0.08f else 0.05f) * boost),
                        Color.Transparent
                    ),
                    center = cyanCenter,
                    radius = maxDim * 0.60f
                ),
                center = cyanCenter,
                radius = maxDim * 0.60f
            )

            val cobaltCenter = Offset(
                x = w * (0.82f - 0.09f * sin(driftProgress)),
                y = h * (0.58f + 0.06f * cos(driftProgress))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        secondary.copy(alpha = (if (isDark) 0.22f else 0.15f) * boost),
                        secondary.copy(alpha = 0.06f),
                        Color.Transparent
                    ),
                    center = cobaltCenter,
                    radius = maxDim * 0.55f
                ),
                center = cobaltCenter,
                radius = maxDim * 0.55f
            )

            val emeraldCenter = Offset(
                x = w * (0.16f + 0.07f * sin(driftProgress * 0.7f)),
                y = h * (0.84f - 0.05f * cos(driftProgress * 0.7f))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        tertiary.copy(alpha = if (isDark) 0.15f else 0.10f),
                        Color.Transparent
                    ),
                    center = emeraldCenter,
                    radius = maxDim * 0.48f
                ),
                center = emeraldCenter,
                radius = maxDim * 0.48f
            )

            // 3. Precision micro dot-matrix HUD grid
            val stepPx = 30.dp.toPx()
            val dotRadius = 0.9.dp.toPx()
            val dotAlpha = if (isDark) 0.09f else 0.08f
            var x = stepPx * 0.5f
            while (x < w) {
                var y = stepPx * 0.5f
                while (y < h) {
                    drawCircle(
                        color = primary.copy(alpha = dotAlpha),
                        radius = dotRadius,
                        center = Offset(x, y)
                    )
                    y += stepPx
                }
                x += stepPx
            }

            // 4. Subtle concentric telemetry arcs framing the upper stage
            val hudOrigin = Offset(w * 0.5f, h * 0.23f)
            val ringAlpha = if (isDark) 0.08f else 0.09f
            listOf(0.24f, 0.38f, 0.54f).forEachIndexed { idx, factor ->
                val ringRadius = maxDim * factor
                drawCircle(
                    color = primary.copy(alpha = ringAlpha / (idx + 1)),
                    radius = ringRadius,
                    center = hudOrigin,
                    style = Stroke(width = 1.dp.toPx())
                )
            }

            // 5. Twinkling neural micro-particles
            starNodes.forEach { node ->
                val twinkle = 0.35f + 0.65f * ((sin(driftProgress * 2f + node.phaseOffset) + 1f) * 0.5f)
                drawCircle(
                    color = primary.copy(alpha = (if (isDark) 0.38f else 0.25f) * twinkle),
                    radius = node.radiusDp.dp.toPx(),
                    center = Offset(w * node.xFraction, h * node.yFraction)
                )
            }
        }

        content()
    }
}
