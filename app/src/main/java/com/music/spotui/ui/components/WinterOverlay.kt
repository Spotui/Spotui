package com.music.spotui.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** December to February. */
fun isWinter(): Boolean = Calendar.getInstance().get(Calendar.MONTH).let {
    it == Calendar.DECEMBER || it == Calendar.JANUARY || it == Calendar.FEBRUARY
}

private class Flake(val x: Float, val speed: Float, val phase: Float, val radius: Float, val sway: Float)

/**
 * Seasonal touch: snowflakes drifting down across the top of the screen and frost
 * cracks creeping up from the bottom edge. Drawing only, so taps pass through.
 */
@Composable
fun WinterOverlay() {
    val t by rememberInfiniteTransition(label = "winter").animateFloat(
        0f, 1f, infiniteRepeatable(tween(14_000, easing = LinearEasing)), label = "winter",
    )
    val flakes = remember {
        val r = Random(2026)
        List(60) { Flake(r.nextFloat(), 0.6f + r.nextFloat() * 0.9f, r.nextFloat(), 1.2f + r.nextFloat() * 2.4f, 6f + r.nextFloat() * 14f) }
    }
    // Cracks as polylines in a 0..1 box (x across, y up from the bottom), with branches.
    val cracks = remember { frostCracks(Random(17)) }

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxWidth().height(240.dp).align(Alignment.TopCenter)) {
            flakes.forEach { f ->
                val p = (t * f.speed + f.phase) % 1f
                val y = p * size.height
                val x = f.x * size.width + sin((p * 3 + f.phase) * 2 * PI).toFloat() * f.sway
                // Melt away before the end of the band so the top stays light.
                val alpha = (1f - p) * 0.85f
                val c = Offset(x, y)
                val rad = f.radius.dp.toPx()
                if (f.radius > 2.8f) {
                    // Bigger flakes get six arms.
                    repeat(3) { k ->
                        val a = k * PI.toFloat() / 3 + p * 2f
                        val d = Offset(cos(a) * rad, sin(a) * rad)
                        drawLine(Color.White.copy(alpha = alpha), c - d, c + d, rad * 0.28f, StrokeCap.Round)
                    }
                } else {
                    drawCircle(Color.White.copy(alpha = alpha), rad / 2, c)
                }
            }
        }
        Canvas(Modifier.fillMaxWidth().height(110.dp).align(Alignment.BottomCenter)) {
            // Frosted rim along the bottom edge.
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0x22CFEFFF), Color(0x40E6F7FF))))
            val shimmer = 0.75f + 0.25f * sin(t * 2 * PI).toFloat()
            cracks.forEach { line ->
                val path = Path()
                line.forEachIndexed { i, (cx, cy) ->
                    val o = Offset(cx * size.width, size.height - cy * size.height)
                    if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                }
                drawPath(path, Color(0xFFBFEAFF).copy(alpha = 0.10f * shimmer), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, Color(0xFFEAF8FF).copy(alpha = 0.50f * shimmer), style = Stroke(1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** A few jagged cracks rising from the bottom edge, each with a couple of short branches. */
private fun frostCracks(r: Random): List<List<Pair<Float, Float>>> {
    val lines = mutableListOf<List<Pair<Float, Float>>>()
    fun grow(x0: Float, y0: Float, angle0: Float, steps: Int, len: Float, branchOdds: Float) {
        var x = x0; var y = y0; var angle = angle0
        val pts = mutableListOf(x to y)
        repeat(steps) {
            angle += (r.nextFloat() - 0.5f) * 1.3f
            x += cos(angle) * len * 0.55f
            y += sin(angle) * len
            pts += x to y
            if (r.nextFloat() < branchOdds) grow(x, y, angle + (if (r.nextBoolean()) 0.8f else -0.8f), steps / 2, len * 0.7f, 0f)
        }
        lines += pts
    }
    listOf(0.04f, 0.2f, 0.37f, 0.58f, 0.74f, 0.93f).forEach { x ->
        grow(x + (r.nextFloat() - 0.5f) * 0.06f, 0f, (PI / 2).toFloat() + (r.nextFloat() - 0.5f) * 0.6f, 8 + r.nextInt(5), 0.055f + r.nextFloat() * 0.03f, 0.35f)
    }
    return lines
}
