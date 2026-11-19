package com.seamless.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seamless.home.data.MapLayout
import com.seamless.home.ui.theme.Bad
import com.seamless.home.ui.theme.TextMuted
import com.seamless.home.ui.theme.Warm
import kotlin.math.max
import kotlin.math.min

private val TILE_COLORS = listOf(
    Color(0xFF3CB4A0), Color(0xFF5A96DC), Color(0xFFAAC8F0), Color(0xFFF0AA46),
    Color(0xFF50BE78), Color(0xFFB88AE0), Color(0xFFE58AB0),
)
private val LABEL_COLOR = Color(0xFF0E1116)
private const val MAX_ZOOM = 6f
private const val MARGIN_CELLS = 3f

/** Smallest box (in map cells) holding every tile and marker, plus a margin. */
private data class Bounds(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
    val width get() = maxX - minX
    val height get() = maxY - minY
    val centerX get() = (minX + maxX) / 2
    val centerY get() = (minY + maxY) / 2
}

private fun boundsOf(layout: MapLayout): Bounds {
    val xs = ArrayList<Float>()
    val ys = ArrayList<Float>()
    layout.rooms.forEach { xs += listOf(it.x0, it.x1); ys += listOf(it.y0, it.y1) }
    listOfNotNull(layout.robot, layout.dock).forEach { xs += it.x; ys += it.y }
    if (xs.isEmpty()) return Bounds(0f, 0f, 1f, 1f)
    return Bounds(
        xs.min() - MARGIN_CELLS, ys.min() - MARGIN_CELLS,
        xs.max() + MARGIN_CELLS, ys.max() + MARGIN_CELLS,
    )
}

/**
 * The vacuum's rooms as clean, aligned tiles. Tap a tile to select that room; pinch to zoom, drag to
 * pan, double-tap to reset. Also shows the robot and its dock.
 */
@Composable
fun MapTiles(
    layout: MapLayout?,
    loading: Boolean,
    error: String?,
    selected: Set<Int>,
    onToggle: (Int) -> Unit,
    modifier: Modifier,
) {
    Box(
        modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        when {
            layout != null -> {
                TileCanvas(layout, selected, onToggle)
                Text(
                    "Tap a room to select it · pinch to zoom · double-tap to reset",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp),
                )
                // A refresh can fail while an older map is still showing; say so rather than hide it.
                if (error != null) {
                    Text(
                        error,
                        color = Bad,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                    )
                }
            }

            loading -> CircularProgressIndicator()
            else -> Text(
                error ?: "No map available",
                color = if (error != null) Bad else TextMuted,
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}

@Composable
private fun TileCanvas(layout: MapLayout, selected: Set<Int>, onToggle: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val bounds = remember(layout) { boundsOf(layout) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val currentLayout by rememberUpdatedState(layout)
    val currentToggle by rememberUpdatedState(onToggle)

    // Pixels per map cell at the current zoom, and where a map point lands on screen.
    fun cellPx(width: Float, height: Float, z: Float) = min(width / bounds.width, height / bounds.height) * z
    fun toScreen(x: Float, y: Float, w: Float, h: Float, s: Float, p: Offset) =
        Offset(w / 2 + p.x + (x - bounds.centerX) * s, h / 2 + p.y + (y - bounds.centerY) * s)

    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(bounds) {
                detectTransformGestures { centroid, panChange, zoomChange, _ ->
                    val newZoom = (zoom * zoomChange).coerceIn(1f, MAX_ZOOM)
                    val factor = newZoom / zoom
                    // Keep the point under the fingers fixed while zooming.
                    val focus = centroid - Offset(size.width / 2f, size.height / 2f)
                    var next = focus - (focus - pan) * factor + panChange
                    val limitX = size.width * (newZoom - 1f) / 2f
                    val limitY = size.height * (newZoom - 1f) / 2f
                    next = Offset(next.x.coerceIn(-limitX, limitX), next.y.coerceIn(-limitY, limitY))
                    zoom = newZoom
                    pan = if (newZoom == 1f) Offset.Zero else next
                }
            }
            .pointerInput(bounds) {
                detectTapGestures(
                    onDoubleTap = {
                        zoom = 1f
                        pan = Offset.Zero
                    },
                    onTap = { tap ->
                        val s = cellPx(size.width.toFloat(), size.height.toFloat(), zoom)
                        val cx = bounds.centerX + (tap.x - size.width / 2f - pan.x) / s
                        val cy = bounds.centerY + (tap.y - size.height / 2f - pan.y) / s
                        currentLayout.rooms.firstOrNull { cx >= it.x0 && cx < it.x1 && cy >= it.y0 && cy < it.y1 }
                            ?.let { currentToggle(it.id) }
                    },
                )
            },
    ) {
        val s = cellPx(size.width, size.height, zoom)
        val seam = 2.dp.toPx()
        val labelStyle = TextStyle(color = LABEL_COLOR, fontSize = 15.sp, fontWeight = FontWeight.Medium)

        layout.rooms.forEachIndexed { i, r ->
            val tl = toScreen(r.x0, r.y0, size.width, size.height, s, pan)
            val br = toScreen(r.x1, r.y1, size.width, size.height, s, pan)
            val topLeft = Offset(tl.x + seam, tl.y + seam)
            val tileSize = Size(max(0f, br.x - tl.x - 2 * seam), max(0f, br.y - tl.y - 2 * seam))
            val isSelected = r.id in selected
            val base = TILE_COLORS[i % TILE_COLORS.size]
            val radius = CornerRadius(min(10.dp.toPx(), min(tileSize.width, tileSize.height) / 6f))
            drawRoundRect(base.copy(alpha = if (isSelected) 1f else 0.7f), topLeft, tileSize, radius)
            if (isSelected) drawRoundRect(Color.White, topLeft, tileSize, radius, style = Stroke(width = 4.dp.toPx()))
            drawLabel(measurer, (if (isSelected) "✓ " else "") + r.name, labelStyle, topLeft, tileSize)
        }

        // The dock, then the robot on top of it.
        layout.dock?.let {
            val c = toScreen(it.x, it.y, size.width, size.height, s, pan)
            val half = 9.dp.toPx()
            drawRoundRect(Warm, Offset(c.x - half, c.y - half), Size(half * 2, half * 2), CornerRadius(4.dp.toPx()))
        }
        layout.robot?.let {
            val c = toScreen(it.x, it.y, size.width, size.height, s, pan)
            drawCircle(Color.White, radius = 8.dp.toPx(), center = c)
            drawCircle(LABEL_COLOR, radius = 8.dp.toPx(), center = c, style = Stroke(width = 2.dp.toPx()))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLabel(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
    topLeft: Offset,
    tileSize: Size,
) {
    val maxWidth = (tileSize.width - 12.dp.toPx()).toInt()
    if (maxWidth < 24.dp.toPx()) return // too small to hold a readable name
    // Try the normal size first, then smaller ones, so short tiles show the whole name; only the
    // smallest size is allowed to cut it off with an ellipsis.
    var result = measurer.measure(AnnotatedString(text), style = style, maxLines = 1)
    for (size in listOf(13.sp, 11.sp)) {
        if (result.size.width <= maxWidth) break
        result = measurer.measure(AnnotatedString(text), style = style.copy(fontSize = size), maxLines = 1)
    }
    if (result.size.width > maxWidth) {
        result = measurer.measure(
            AnnotatedString(text),
            style = style.copy(fontSize = 11.sp),
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            constraints = Constraints(maxWidth = maxWidth),
        )
    }
    drawText(
        result,
        topLeft = Offset(
            topLeft.x + (tileSize.width - result.size.width) / 2f,
            topLeft.y + (tileSize.height - result.size.height) / 2f,
        ),
    )
}
