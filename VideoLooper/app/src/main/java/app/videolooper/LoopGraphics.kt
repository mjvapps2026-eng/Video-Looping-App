package app.videolooper

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.min

/** Welcome artwork: one bright clip travelling round and round the loop. */
@Composable
fun LoopArt(modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "loop").animateFloat(
        0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "turn",
    )
    val track = MaterialTheme.colorScheme.primaryContainer
    val clip = MaterialTheme.colorScheme.tertiary
    val play = MaterialTheme.colorScheme.primary
    Canvas(modifier.size(220.dp).clearAndSetSemantics { }) {
        ring(track, 0f, 360f)
        ring(clip, turn - 90f, 64f)
        val r = size.minDimension * 0.15f
        val triangle = Path().apply {
            moveTo(center.x - r * 0.7f, center.y - r)
            lineTo(center.x + r * 1.1f, center.y)
            lineTo(center.x - r * 0.7f, center.y + r)
            close()
        }
        drawPath(triangle, play)
        drawPath(triangle, play, style = Stroke(r * 0.4f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    }
}

/** The same loop, filling up as the export advances. */
@Composable
fun LoopProgress(label: String, progress: Float, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(progress, tween(300), label = "progress")
    val track = MaterialTheme.colorScheme.primaryContainer
    val fill = MaterialTheme.colorScheme.tertiary
    val percent = (progress * 100).toInt()
    Box(
        modifier.size(240.dp).clearAndSetSemantics {
            contentDescription = "$label, $percent percent"
            progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            ring(track, 0f, 360f)
            if (shown > 0f) ring(fill, -90f, 360f * shown)
        }
        Text("$percent%", style = NumberStyle)
    }
}

private fun DrawScope.ring(color: Color, start: Float, sweep: Float) {
    val width = 22.dp.toPx()
    drawArc(
        color, start, sweep, useCenter = false,
        topLeft = Offset(width / 2, width / 2),
        size = Size(size.width - width, size.height - width),
        style = Stroke(width, cap = StrokeCap.Round),
    )
}

/** Shows the clip (bright) and its repeats along the final length. */
@Composable
fun RepeatStrip(repeats: Float, modifier: Modifier = Modifier) {
    val clip = MaterialTheme.colorScheme.tertiary
    val copies = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth().height(16.dp).clearAndSetSemantics { }) {
        // Beyond this many, separate blocks would be too thin to see.
        val shown = min(repeats, 40f)
        if (shown <= 0f) return@Canvas
        val step = size.width / shown
        val gap = min(3.dp.toPx(), step * 0.3f)
        for (i in 0 until ceil(shown).toInt()) {
            val left = i * step
            val width = min(step - gap, size.width - left)
            if (width <= 0f) break
            drawRoundRect(
                if (i == 0) clip else copies,
                topLeft = Offset(left, 0f),
                size = Size(width, size.height),
                cornerRadius = CornerRadius(min(4.dp.toPx(), width / 2)),
            )
        }
    }
}
