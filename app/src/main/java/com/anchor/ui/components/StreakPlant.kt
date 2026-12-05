package com.anchor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

/**
 * How far the streak's plant has grown. A seed at no streak, a sprout on
 * the first day, a leaf for each day up to [MAX_LEAVES], a bud at two
 * weeks and a flower at a month. Growth is quick at first and slows, so
 * the first days are visible and the plant is full grown at [FULL_DAYS].
 */
data class PlantGrowth(val days: Int) {
    /** Stem height as a share of the full plant; zero is a seed. */
    val height: Float = if (days <= 0) 0f else sqrt(days.coerceAtMost(FULL_DAYS) / FULL_DAYS.toFloat())

    val leaves: Int = days.coerceIn(0, MAX_LEAVES)
    val budding: Boolean = days in BUD_DAYS until FULL_DAYS
    val flowering: Boolean = days >= FULL_DAYS

    val stage: String = when {
        days <= 0 -> "a seed"
        flowering -> "in flower"
        budding -> "in bud"
        days < SPROUT_DAYS -> "a sprout"
        else -> "a young plant with $leaves leaves"
    }

    companion object {
        const val SPROUT_DAYS = 3
        const val BUD_DAYS = 14
        const val FULL_DAYS = 30
        const val MAX_LEAVES = 10
    }
}

/** The streak as a plant above its label, e.g. "12-day streak". */
@Composable
fun StreakPlant(days: Int, label: String, modifier: Modifier = Modifier) {
    val growth = PlantGrowth(days)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PlantDrawing(
            growth,
            Modifier.size(96.dp).semantics { contentDescription = "Your streak's plant, ${growth.stage}" },
        )
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun PlantDrawing(growth: PlantGrowth, modifier: Modifier) {
    val soil = MaterialTheme.colorScheme.outlineVariant
    // The theme's sage for the plant, its amber for the bloom.
    val green = MaterialTheme.colorScheme.tertiary
    val bloom = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val ground = size.height * 0.9f
        val mid = size.width / 2f
        // The soil: a low mound.
        drawArc(
            color = soil,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(mid - size.width * 0.32f, ground - size.height * 0.06f),
            size = Size(size.width * 0.64f, size.height * 0.12f),
        )
        if (growth.height == 0f) {
            drawOval(
                color = green,
                topLeft = Offset(mid - 5f, ground - size.height * 0.1f),
                size = Size(10f, 14f),
            )
            return@Canvas
        }

        val tip = ground - (size.height * 0.64f) * growth.height
        val stroke = (size.width * 0.03f).coerceAtLeast(2f)
        // A gentle S so it looks grown, not ruled.
        val stem = Path().apply {
            moveTo(mid, ground)
            cubicTo(mid - size.width * 0.06f, ground - (ground - tip) * 0.4f, mid + size.width * 0.06f, ground - (ground - tip) * 0.7f, mid, tip)
        }
        drawPath(stem, green, style = Stroke(width = stroke, cap = StrokeCap.Round))

        // Leaves alternate up the stem, the lower ones larger.
        for (i in 0 until growth.leaves) {
            val along = (i + 1f) / (growth.leaves + 1f)
            val y = ground - (ground - tip) * along
            val left = i % 2 == 0
            val length = size.width * (0.2f - 0.08f * along) * (0.6f + 0.4f * growth.height)
            // Up and out: 35 degrees above the horizontal, to the left or the right.
            leaf(Offset(mid, y), length, if (left) -145f else -35f, green)
        }

        when {
            growth.flowering -> flower(Offset(mid, tip), size.width * 0.1f, bloom, green)
            growth.budding -> drawOval(bloom, Offset(mid - 6f, tip - 14f), Size(12f, 16f))
            else -> leaf(Offset(mid, tip), size.width * 0.08f, -90f, green)
        }
    }
}

/** A leaf from [base], pointing [direction] degrees from the right, clockwise, as the screen draws. */
private fun DrawScope.leaf(base: Offset, length: Float, direction: Float, color: Color) {
    rotate(direction, base) {
        val path = Path().apply {
            moveTo(base.x, base.y)
            quadraticTo(base.x + length * 0.5f, base.y - length * 0.35f, base.x + length, base.y)
            quadraticTo(base.x + length * 0.5f, base.y + length * 0.35f, base.x, base.y)
        }
        drawPath(path, color)
    }
}

private fun DrawScope.flower(centre: Offset, radius: Float, petals: Color, heart: Color) {
    for (i in 0 until 6) {
        rotate(i * 60f, centre) {
            drawOval(petals, Offset(centre.x - radius * 0.45f, centre.y - radius * 1.6f), Size(radius * 0.9f, radius * 1.3f))
        }
    }
    drawCircle(heart, radius * 0.45f, centre)
}
