package com.nuvio.tv.livetv.mui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Pre-built fill and border brushes for a glass strength level. */
internal class GlassBrushes(val fill: Brush, val border: Brush)

/** The blue glass look the guide and the guide over the picture share. */
internal object MuiGlass {
    val Cobalt = Color(0xFF002F75)
    val CobaltBright = Color(0xFF0047AB)
    /** Cobalt light enough to read as small text on a dark tile. */
    val CobaltText = Color(0xFF5286E0)
    /** The same on a lighter tile. */
    val CobaltTextLight = Color(0xFF9DBDFA)
    /** Pale blue the tiles are tinted with. */
    val Tint = Color(0xFF8AB0F0)

    val Highlight = Brush.horizontalGradient(listOf(CobaltBright, Cobalt))
    val HighlightEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.03f)))

    /** How strong the tint is: the groups are the lightest, then the channels, then the shows (1). */
    const val GROUP = 2.2f
    const val CHANNEL = 1.6f
    const val CHANNEL_ON_ROW = 2.5f
    const val CHANNEL_MINI_SELECTED = 1.5f
    const val PAST = 0.5f
    const val EMPTY = 0.6f

    private fun brushesFor(strength: Float) = GlassBrushes(
        fill = Brush.verticalGradient(listOf(Tint.copy(alpha = 0.15f * strength), Tint.copy(alpha = 0.11f * strength))),
        border = Brush.verticalGradient(listOf(Tint.copy(alpha = 0.22f * strength), Tint.copy(alpha = 0.10f * strength))),
    )

    private val defaultBrushes = brushesFor(1f)
    private val groupBrushes = brushesFor(GROUP)
    private val channelBrushes = brushesFor(CHANNEL)
    private val channelOnRowBrushes = brushesFor(CHANNEL_ON_ROW)
    private val channelMiniSelectedBrushes = brushesFor(CHANNEL_MINI_SELECTED)
    private val pastBrushes = brushesFor(PAST)
    private val emptyBrushes = brushesFor(EMPTY)

    fun brushes(strength: Float): GlassBrushes = when (strength) {
        1f -> defaultBrushes
        GROUP -> groupBrushes
        CHANNEL -> channelBrushes
        CHANNEL_ON_ROW -> channelOnRowBrushes
        CHANNEL_MINI_SELECTED -> channelMiniSelectedBrushes
        PAST -> pastBrushes
        EMPTY -> emptyBrushes
        else -> brushesFor(strength)
    }
}

/**
 * The guide's page: blue across the top, dark by the time it reaches the channels, so their tiles look the way they do
 * in the guide over the picture.
 */
internal class GuideSky(private val page: Size) {
    private val sky = Brush.verticalGradient(
        0f to Color(0xFF17328F), 0.28f to Color(0xFF0E1F5C), 0.55f to Color(0xFF070C1C), 1f to Color(0xFF040506),
        startY = 0f, endY = page.height.coerceAtLeast(1f),
    )

    /** [within]: only where something is drawn already, as [BackdropCoat.paint]. */
    fun paint(on: DrawScope, within: Boolean) = with(on) {
        drawRect(sky, size = page, blendMode = if (within) BlendMode.SrcIn else BlendMode.SrcOver)
    }
}

/**
 * A frosted tile: see-through, tinted blue, barely lit from the top, with a thin edge; filled with cobalt when [selected].
 * No real blur: too dear on a TV box. It doesn't clip what's inside, so a grid full of tiles needs no extra layers.
 */
internal fun Modifier.muiGlass(shape: Shape, selected: Boolean = false, strength: Float = 1f): Modifier =
    if (selected) background(MuiGlass.Highlight, shape).border(1.dp, MuiGlass.HighlightEdge, shape)
    else MuiGlass.brushes(strength).let { b -> background(b.fill, shape).border(1.dp, b.border, shape) }

/** Builds a wavy path [height] high across [width], centred on [middle]. */
private fun guideSquigglePath(width: Float, middle: Float, height: Float, wave: Float): Path = Path().apply {
    val swing = height * 0.8f
    moveTo(0f, middle)
    var x = 0f
    var up = true
    while (x < width) {
        quadraticTo(x + wave / 2, if (up) middle - swing else middle + swing, x + wave, middle)
        x += wave
        up = !up
    }
}

/**
 * A wavy line [height] high across the guide, centred on [middle]: above it the last channel, below it the first.
 * Caches the path and stroke in [drawWithCache]; [visible] is read only at draw time.
 */
internal fun Modifier.guideSquiggle(
    height: Dp,
    middle: (Float) -> Float = { it / 2f },
    visible: () -> Boolean = { true },
): Modifier = drawWithCache {
    val h = height.toPx()
    val m = middle(size.height)
    val path = guideSquigglePath(size.width, m, h, 18.dp.toPx())
    val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
    onDrawBehind {
        if (!visible()) return@onDrawBehind
        clipRect(top = m - h / 2, bottom = m + h / 2) {
            drawPath(path, MuiGlass.CobaltText, style = stroke)
        }
    }
}
