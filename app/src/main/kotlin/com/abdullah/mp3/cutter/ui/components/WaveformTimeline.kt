package com.abdullah.mp3.cutter.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import kotlin.math.abs

@Composable
fun WaveformRangeEditor(
    waveform: List<Float>,
    durationMs: Long,
    startMs: Long,
    endMs: Long,
    playheadMs: Long,
    isPlaying: Boolean,
    onRangeChange: (Long, Long) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh
    val mutedBar = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
    val selectedBg = primary.copy(alpha = 0.14f)

    var widthPx by remember { mutableFloatStateOf(1f) }
    var activeHandle by remember { mutableStateOf<Int?>(null) } // 0 = start, 1 = end

    val safeDuration = durationMs.coerceAtLeast(1L)
    val startFraction = (startMs.toFloat() / safeDuration).coerceIn(0f, 1f)
    val endFraction = (endMs.toFloat() / safeDuration).coerceIn(startFraction, 1f)
    val playFraction = (playheadMs.toFloat() / safeDuration).coerceIn(0f, 1f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(surface)
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "IN ${formatDuration(startMs, includeMillis = true)}",
                style = MonoTimestampStyle,
                color = primary
            )
            Text(
                text = "LEN ${formatDuration((endMs - startMs).coerceAtLeast(0L), includeMillis = true)}",
                style = MonoTimestampStyle,
                color = secondary
            )
            Text(
                text = "OUT ${formatDuration(endMs, includeMillis = true)}",
                style = MonoTimestampStyle,
                color = primary
            )
        }

        Box(
            modifier = Modifier
                .padding(top = 12.dp)
                .fillMaxWidth()
                .height(132.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surface)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .testTag("waveform_range_canvas")
                .pointerInput(durationMs, startMs, endMs) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / widthPx).coerceIn(0f, 1f)
                        onSeek((frac * safeDuration).toLong())
                    }
                }
                .pointerInput(durationMs, startMs, endMs) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            val xStart = startFraction * widthPx
                            val xEnd = endFraction * widthPx
                            val distStart = abs(offset.x - xStart)
                            val distEnd = abs(offset.x - xEnd)
                            activeHandle = if (distStart <= distEnd) 0 else 1
                        },
                        onDragEnd = { activeHandle = null },
                        onDragCancel = { activeHandle = null },
                        onDrag = { change, _ ->
                            change.consume()
                            val frac = (change.position.x / widthPx).coerceIn(0f, 1f)
                            val targetMs = (frac * safeDuration).toLong()
                            if (activeHandle == 0) {
                                val nextStart = targetMs.coerceIn(0L, (endMs - 250L).coerceAtLeast(0L))
                                onRangeChange(nextStart, endMs)
                            } else if (activeHandle == 1) {
                                val nextEnd = targetMs.coerceIn((startMs + 250L).coerceAtMost(safeDuration), safeDuration)
                                onRangeChange(startMs, nextEnd)
                            }
                        }
                    )
                }
        ) {
            val bars = remember(waveform) { waveform.ifEmpty { List(80) { 0.4f } } }
            Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 12.dp)) {
                val barSlot = size.width / bars.size
                val barWidth = (barSlot * 0.58f).coerceAtLeast(2f)
                val centerY = size.height / 2f

                val selLeft = startFraction * size.width
                val selRight = endFraction * size.width

                // Highlight selected region
                drawRoundRect(
                    color = selectedBg,
                    topLeft = Offset(selLeft, 0f),
                    size = Size((selRight - selLeft).coerceAtLeast(2f), size.height),
                    cornerRadius = CornerRadius(10f, 10f)
                )

                // Draw amplitude bars
                bars.forEachIndexed { idx, amp ->
                    val x = idx * barSlot + (barSlot - barWidth) / 2f
                    val frac = idx.toFloat() / bars.size
                    val inSelection = frac in startFraction..endFraction
                    val barH = (amp.coerceIn(0.08f, 1f) * size.height * 0.86f)
                    val color = when {
                        isPlaying && frac <= playFraction && inSelection -> secondary
                        inSelection -> primary
                        else -> mutedBar
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, centerY - barH / 2f),
                        size = Size(barWidth, barH),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                    )
                }

                // Draw playhead line
                if (isPlaying || playheadMs > 0L) {
                    val px = (playFraction * size.width).coerceIn(0f, size.width)
                    drawLine(
                        color = Color.White,
                        start = Offset(px, 0f),
                        end = Offset(px, size.height),
                        strokeWidth = 3f
                    )
                }

                // Start trim handle
                drawLine(
                    brush = Brush.verticalGradient(listOf(primary, secondary)),
                    start = Offset(selLeft, 0f),
                    end = Offset(selLeft, size.height),
                    strokeWidth = 5f
                )
                drawCircle(
                    color = primary,
                    radius = 12f,
                    center = Offset(selLeft, 12f)
                )

                // End trim handle
                drawLine(
                    brush = Brush.verticalGradient(listOf(primary, secondary)),
                    start = Offset(selRight, 0f),
                    end = Offset(selRight, size.height),
                    strokeWidth = 5f
                )
                drawCircle(
                    color = primary,
                    radius = 12f,
                    center = Offset(selRight, size.height - 12f)
                )
            }
        }
    }
}

@Composable
fun WaveformSplitCanvas(
    waveform: List<Float>,
    durationMs: Long,
    selectedRangeMs: Pair<Long, Long>?,
    activeRangeMs: Pair<Long, Long>? = null,
    onTapPosition: (Long) -> Unit,
    playheadMs: Long = 0L,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val mutedBar = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh

    var widthPx by remember { mutableFloatStateOf(1f) }
    val safeDuration = durationMs.coerceAtLeast(1L)
    val playFraction = (playheadMs.toFloat() / safeDuration).coerceIn(0f, 1f)
    val highlightRange = activeRangeMs ?: selectedRangeMs

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(116.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(surface)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .testTag("waveform_split_canvas")
            .pointerInput(durationMs) {
                detectTapGestures { offset ->
                    val frac = (offset.x / widthPx).coerceIn(0f, 1f)
                    onTapPosition((frac * safeDuration).toLong())
                }
            }
            .padding(14.dp)
    ) {
        val bars = remember(waveform) { waveform.ifEmpty { List(80) { 0.45f } } }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val barSlot = size.width / bars.size
            val barWidth = (barSlot * 0.58f).coerceAtLeast(2f)
            val centerY = size.height / 2f

            if (highlightRange != null) {
                val left = (highlightRange.first.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                val right = (highlightRange.second.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                drawRoundRect(
                    color = primary.copy(alpha = 0.16f),
                    topLeft = Offset(left, 0f),
                    size = Size((right - left).coerceAtLeast(2f), size.height),
                    cornerRadius = CornerRadius(10f, 10f)
                )
            }

            bars.forEachIndexed { idx, amp ->
                val x = idx * barSlot + (barSlot - barWidth) / 2f
                val tMs = ((idx.toFloat() / bars.size) * safeDuration).toLong()
                val inSelected = highlightRange == null || (tMs in highlightRange.first..highlightRange.second)
                val barColor = if (inSelected) primary else mutedBar
                val barH = (amp.coerceIn(0.08f, 1f) * size.height * 0.85f)

                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, centerY - barH / 2f),
                    size = Size(barWidth, barH),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )
            }

            if (highlightRange != null) {
                listOf(highlightRange.first, highlightRange.second).forEach { boundMs ->
                    val bx = (boundMs.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                    drawLine(
                        color = Color.White,
                        start = Offset(bx, 0f),
                        end = Offset(bx, size.height),
                        strokeWidth = 3.5f
                    )
                }
            }

            val px = (playFraction * size.width).coerceIn(0f, size.width)
            drawLine(
                color = secondary,
                start = Offset(px, 0f),
                end = Offset(px, size.height),
                strokeWidth = 4f
            )
            drawCircle(
                color = secondary,
                radius = 7f,
                center = Offset(px, size.height - 8f)
            )
        }
    }
}

@Composable
fun WaveformCutRecorderCanvas(
    waveform: List<Float>,
    durationMs: Long,
    cutRangesMs: List<Pair<Long, Long>>,
    activeCutRangeMs: Pair<Long, Long>? = null,
    playheadMs: Long = 0L,
    onTapPosition: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val errorColor = MaterialTheme.colorScheme.error
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh

    var widthPx by remember { mutableFloatStateOf(1f) }
    val safeDuration = durationMs.coerceAtLeast(1L)
    val playFraction = (playheadMs.toFloat() / safeDuration).coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(116.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(surface)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .testTag("waveform_cut_canvas")
            .pointerInput(durationMs) {
                detectTapGestures { offset ->
                    val frac = (offset.x / widthPx).coerceIn(0f, 1f)
                    onTapPosition((frac * safeDuration).toLong())
                }
            }
            .padding(14.dp)
    ) {
        val bars = remember(waveform) { waveform.ifEmpty { List(80) { 0.45f } } }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val barSlot = size.width / bars.size
            val barWidth = (barSlot * 0.58f).coerceAtLeast(2f)
            val centerY = size.height / 2f

            // Highlight cut-out zones in red
            cutRangesMs.forEach { (cStart, cEnd) ->
                val left = (cStart.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                val right = (cEnd.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                drawRoundRect(
                    color = errorColor.copy(alpha = 0.22f),
                    topLeft = Offset(left, 0f),
                    size = Size((right - left).coerceAtLeast(2f), size.height),
                    cornerRadius = CornerRadius(8f, 8f)
                )
            }

            if (activeCutRangeMs != null) {
                val left = (activeCutRangeMs.first.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                val right = (activeCutRangeMs.second.toFloat() / safeDuration).coerceIn(0f, 1f) * size.width
                drawRoundRect(
                    color = errorColor.copy(alpha = 0.34f),
                    topLeft = Offset(left, 0f),
                    size = Size((right - left).coerceAtLeast(2f), size.height),
                    cornerRadius = CornerRadius(8f, 8f)
                )
            }

            bars.forEachIndexed { idx, amp ->
                val x = idx * barSlot + (barSlot - barWidth) / 2f
                val tMs = ((idx.toFloat() / bars.size) * safeDuration).toLong()
                val isCutOut = cutRangesMs.any { (s, e) -> tMs in s..e } ||
                    (activeCutRangeMs != null && tMs in activeCutRangeMs.first..activeCutRangeMs.second)
                val barColor = if (isCutOut) errorColor.copy(alpha = 0.65f) else primary
                val barH = (amp.coerceIn(0.08f, 1f) * size.height * 0.85f)

                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, centerY - barH / 2f),
                    size = Size(barWidth, barH),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )
            }

            val px = (playFraction * size.width).coerceIn(0f, size.width)
            drawLine(
                color = secondary,
                start = Offset(px, 0f),
                end = Offset(px, size.height),
                strokeWidth = 4f
            )
            drawCircle(
                color = secondary,
                radius = 7f,
                center = Offset(px, size.height - 8f)
            )
        }
    }
}
