package com.titanrover.ai.features.dashboard

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.titanrover.ai.ai_engine.agent.AssistantState
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated ChatGPT-style "Pet Dot" / OpenAI Assistant Orb.
 * Reacts visually to Idle, Listening (micDb), Thinking, Speaking, Driving, and Alert states.
 */
@Composable
fun AssistantOrbView(
    state: AssistantState,
    micDb: Float = -60f,
    size: Dp = 84.dp,
    onClick: () -> Unit = {}
) {
    val transition = rememberInfiniteTransition(label = "assistant_orb")
    val pulse by transition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (state) {
                    AssistantState.THINKING -> 550
                    AssistantState.LISTENING -> 650
                    AssistantState.SPEAKING, AssistantState.DRIVING -> 500
                    AssistantState.ALERT -> 380
                    AssistantState.IDLE -> 1800
                },
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_spin"
    )

    val (coreColor, glowColor) = when (state) {
        AssistantState.IDLE -> Color(0xFFE0F7FA) to Color(0xFF00B0FF)
        AssistantState.LISTENING -> Color(0xFF80D8FF) to Color(0xFF00E5FF)
        AssistantState.THINKING -> Color(0xFFE1BEE7) to Color(0xFF7C4DFF)
        AssistantState.SPEAKING -> Color(0xFFB9F6CA) to Color(0xFF00E676)
        AssistantState.DRIVING -> Color(0xFF84FFFF) to Color(0xFF00B8D4)
        AssistantState.ALERT -> Color(0xFFFF8A80) to Color(0xFFFF1744)
    }

    val micBoost = ((micDb + 50f) / 40f).coerceIn(0f, 0.28f)

    Box(
        modifier = Modifier
            .size(size)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val baseR = (this.size.minDimension / 2f) * 0.56f * pulse * (1f + if (state == AssistantState.LISTENING) micBoost else 0f)

            // Outer ambient halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowColor.copy(alpha = 0.45f), Color.Transparent),
                    center = center,
                    radius = baseR * 1.65f
                ),
                radius = baseR * 1.65f,
                center = center
            )

            // Orbital thinking/listening ring
            if (state != AssistantState.IDLE) {
                drawCircle(
                    color = glowColor.copy(alpha = 0.65f),
                    radius = baseR * 1.24f,
                    center = center,
                    style = Stroke(width = 3f)
                )
                val rad = Math.toRadians(spin.toDouble())
                val sat = Offset(
                    center.x + (baseR * 1.24f * cos(rad)).toFloat(),
                    center.y + (baseR * 1.24f * sin(rad)).toFloat()
                )
                drawCircle(
                    color = Color.White,
                    radius = (this.size.minDimension * 0.055f).coerceAtLeast(3f),
                    center = sat
                )
            }

            // Main ChatGPT-like Pet Dot sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White, coreColor, glowColor),
                    center = Offset(center.x - baseR * 0.25f, center.y - baseR * 0.25f),
                    radius = baseR * 1.2f
                ),
                radius = baseR,
                center = center
            )

            // Cute expressive robot pet eyes when large enough
            if (this.size.minDimension >= 90f) {
                val eyeOffsetX = baseR * 0.28f
                val eyeY = center.y - baseR * 0.05f
                val eyeR = (baseR * 0.11f).coerceAtLeast(2.5f)
                drawCircle(color = Color(0xFF0A1929), radius = eyeR, center = Offset(center.x - eyeOffsetX, eyeY))
                drawCircle(color = Color(0xFF0A1929), radius = eyeR, center = Offset(center.x + eyeOffsetX, eyeY))
            }
        }
    }
}
