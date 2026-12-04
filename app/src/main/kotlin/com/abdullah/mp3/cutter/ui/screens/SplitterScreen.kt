package com.abdullah.mp3.cutter.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.SplitMode
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.model.formatMinSecWords
import com.abdullah.mp3.cutter.ui.SplitterUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.components.WaveformSplitCanvas
import com.abdullah.mp3.cutter.ui.theme.MonoLabelSmall
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import com.abdullah.mp3.cutter.ui.theme.StudioMint

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SplitterScreen(
    state: SplitterUiState,
    playerState: PlayerState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadSplitterTrack(uri)
    }
    val launchPicker = { picker.launch(arrayOf("audio/*")) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = "Audio Splitter",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Listen with Play & Record Split Time, pause where you want, and let the app calculate the split automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val track = state.track
            if (track == null) {
                item {
                    EmptyAudioPickerCard(
                        title = "Select Audio to Split",
                        subtitle = "Batch-split MP3, M4A, WAV, or OGG files in one pass",
                        buttonLabel = "Choose Audio File",
                        accentColor = MaterialTheme.colorScheme.tertiary,
                        isLoading = state.isLoadingTrack,
                        testTag = "splitter_pick_audio_btn",
                        onPickClick = launchPicker
                    )
                }
            } else {
                val ranges = state.computeRanges()
                val splitterSourceId = "splitter_${track.id}"
                val isSplitterPlaying =
                    playerState.activeSourceId == splitterSourceId && playerState.isPlaying
                val currentSliderMs = if (isSplitterPlaying) {
                    playerState.positionMs.coerceIn(0L, track.durationMs)
                } else {
                    state.sliderPositionMs.coerceIn(0L, track.durationMs)
                }

                item {
                    SelectedTrackHeader(
                        track = track,
                        isPlaying = isSplitterPlaying,
                        onTogglePlay = viewModel::toggleSplitterPlayback,
                        onChangeFile = launchPicker
                    )
                }

                item {
                    WaveformSplitCanvas(
                        waveform = track.waveform,
                        durationMs = track.durationMs,
                        rangesMs = ranges,
                        interactiveMarkers = state.mode == SplitMode.CUSTOM_MARKERS,
                        onTapPosition = viewModel::toggleCustomSplitMarker,
                        playheadMs = currentSliderMs
                    )
                }

                item {
                    // Easy Listen & Auto-Split Recorder Card
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(22.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Smart Split Recorder",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                val statusBadge = when {
                                    state.isSplitRecordingActive -> "Recording..."
                                    state.isSplitRecordingArmed -> "Ready • Tap Play"
                                    state.recordedStartMs != null && state.recordedEndMs != null -> "Segment Captured"
                                    else -> "Step 1–3"
                                }
                                val badgeColor = when {
                                    state.isSplitRecordingActive -> MaterialTheme.colorScheme.error
                                    state.isSplitRecordingArmed -> MaterialTheme.colorScheme.primary
                                    state.recordedStartMs != null && state.recordedEndMs != null -> StudioMint
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Surface(
                                    color = badgeColor.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text(
                                        text = statusBadge,
                                        style = MonoLabelSmall,
                                        color = badgeColor,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Text(
                                text = "1. Tap Record Split Time  2. Slide or start from beginning & tap Play  3. Tap Pause, then Calculate Split Time.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            // Audio Slider
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Slider(
                                    value = currentSliderMs.toFloat(),
                                    onValueChange = { viewModel.seekSplitterSlider(it.toLong()) },
                                    valueRange = 0f..track.durationMs.coerceAtLeast(1L).toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.secondary,
                                        activeTrackColor = MaterialTheme.colorScheme.secondary
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("splitter_slider")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(
                                            text = formatDuration(currentSliderMs),
                                            style = MonoTimestampStyle,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        Text(
                                            text = formatMinSecWords(currentSliderMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = formatDuration(track.durationMs),
                                            style = MonoTimestampStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = formatMinSecWords(track.durationMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            // Play / Pause + Record Split Time side-by-side
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilledTonalButton(
                                    onClick = viewModel::toggleSplitterPlayback,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("splitter_play_pause_btn")
                                ) {
                                    Icon(
                                        imageVector = if (isSplitterPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isSplitterPlaying) "Pause audio" else "Play audio"
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isSplitterPlaying) "Pause" else "Play")
                                }

                                val isArmedOrActive = state.isSplitRecordingArmed || state.isSplitRecordingActive
                                val recordBtnColors = if (isArmedOrActive) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                } else {
                                    ButtonDefaults.outlinedButtonColors()
                                }
                                OutlinedButton(
                                    onClick = viewModel::toggleRecordSplitTime,
                                    colors = recordBtnColors,
                                    modifier = Modifier
                                        .weight(1.35f)
                                        .height(50.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("splitter_record_time_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FiberManualRecord,
                                        contentDescription = "Record split time",
                                        tint = if (isArmedOrActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = when {
                                            state.isSplitRecordingActive -> "Recording..."
                                            state.isSplitRecordingArmed -> "Armed (Play)"
                                            else -> "Record Split Time"
                                        },
                                        maxLines = 1
                                    )
                                }
                            }

                            // Live Start -> End Feedback
                            val startMark = state.recordedStartMs
                            val endMark = if (state.isSplitRecordingActive) currentSliderMs else state.recordedEndMs
                            AnimatedVisibility(visible = state.isSplitRecordingArmed || startMark != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        when {
                                            state.isSplitRecordingActive && startMark != null -> {
                                                Text(
                                                    text = "Recording split range...",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                                Text(
                                                    text = "From ${formatMinSecWords(startMark)} to ${formatMinSecWords(currentSliderMs)} (${formatMinSecWords((currentSliderMs - startMark).coerceAtLeast(0L))})",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                            state.isSplitRecordingArmed && startMark != null -> {
                                                Text(
                                                    text = "Ready to record from ${formatMinSecWords(startMark)}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    text = "Move the slider if needed (or leave at start), then tap Play.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            startMark != null && endMark != null -> {
                                                Text(
                                                    text = "Captured Listening Range",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = StudioMint
                                                )
                                                Text(
                                                    text = "From ${formatMinSecWords(startMark)} to ${formatMinSecWords(endMark)} (Length: ${formatMinSecWords((endMark - startMark).coerceAtLeast(0L))})",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Calculate Split Time Button
                            val canCalculate = state.isSplitRecordingActive ||
                                (state.recordedStartMs != null && state.recordedEndMs != null) ||
                                currentSliderMs >= 500L
                            Button(
                                onClick = viewModel::calculateSplitTime,
                                enabled = canCalculate,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("splitter_calculate_time_btn")
                            ) {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Calculate Split Time")
                            }

                            if (state.recordFeedbackMessage != null) {
                                Text(
                                    text = state.recordFeedbackMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }

                            // Calculated Split Result Summary
                            AnimatedVisibility(visible = state.lastCalculatedSummary != null) {
                                Surface(
                                    color = StudioMint.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = "Split calculated",
                                                tint = StudioMint,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = state.lastCalculatedSummary.orEmpty(),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val durMs = state.lastCalculatedDurationMs
                                            if (durMs != null && durMs >= 5_000L) {
                                                AssistChip(
                                                    onClick = viewModel::applyRecordedLengthAsInterval,
                                                    leadingIcon = {
                                                        Icon(
                                                            Icons.Rounded.Repeat,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    },
                                                    label = {
                                                        Text("Repeat every ${formatMinSecWords(durMs)}")
                                                    },
                                                    modifier = Modifier.testTag("splitter_repeat_interval_chip")
                                                )
                                            }
                                            TextButton(
                                                onClick = viewModel::clearCalculatedSplits,
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("splitter_clear_splits_btn")
                                            ) {
                                                Icon(
                                                    Icons.Rounded.ClearAll,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("Clear Splits")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("Split Method", style = MaterialTheme.typography.titleMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = state.mode == SplitMode.CUSTOM_MARKERS,
                                    onClick = { viewModel.setSplitMode(SplitMode.CUSTOM_MARKERS) },
                                    label = { Text("Smart / Custom Pins") }
                                )
                                FilterChip(
                                    selected = state.mode == SplitMode.EQUAL_PARTS,
                                    onClick = { viewModel.setSplitMode(SplitMode.EQUAL_PARTS) },
                                    label = { Text("Equal Parts") }
                                )
                                FilterChip(
                                    selected = state.mode == SplitMode.FIXED_INTERVAL,
                                    onClick = { viewModel.setSplitMode(SplitMode.FIXED_INTERVAL) },
                                    label = { Text("Fixed Duration") }
                                )
                            }

                            when (state.mode) {
                                SplitMode.EQUAL_PARTS -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Number of Parts", style = MaterialTheme.typography.bodyMedium)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = { viewModel.setSplitEqualParts(state.equalParts - 1) },
                                                modifier = Modifier.minimumInteractiveComponentSize()
                                            ) {
                                                Icon(Icons.Rounded.Remove, contentDescription = "Decrease parts")
                                            }
                                            Text(
                                                text = "${state.equalParts}",
                                                style = MonoTimestampStyle,
                                                color = MaterialTheme.colorScheme.tertiary
                                            )
                                            IconButton(
                                                onClick = { viewModel.setSplitEqualParts(state.equalParts + 1) },
                                                modifier = Modifier.minimumInteractiveComponentSize()
                                            ) {
                                                Icon(Icons.Rounded.Add, contentDescription = "Increase parts")
                                            }
                                        }
                                    }
                                }
                                SplitMode.FIXED_INTERVAL -> {
                                    Text("Clip Interval", style = MaterialTheme.typography.labelMedium)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf(15, 30, 45, 60, 120).forEach { sec ->
                                            FilterChip(
                                                selected = state.fixedIntervalSec == sec,
                                                onClick = { viewModel.setSplitFixedInterval(sec) },
                                                label = { Text("${sec}s") }
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Active interval: ${formatMinSecWords(state.fixedIntervalSec * 1000L)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                                SplitMode.CUSTOM_MARKERS -> {
                                    Text(
                                        text = if (state.customMarkersMs.isEmpty()) {
                                            "No split points yet. Use Smart Split Recorder above or tap the waveform."
                                        } else {
                                            "${state.customMarkersMs.size} split point(s) active -> ${ranges.size} output clips"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Output Clips Preview (${ranges.size})",
                                style = MaterialTheme.typography.titleMedium
                            )
                            ranges.take(8).forEachIndexed { idx, (s, e) ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("Part ${idx + 1}", style = MaterialTheme.typography.labelLarge)
                                            Text(
                                                text = "${formatDuration(s)} -> ${formatDuration(e)} (${formatDuration(e - s)})",
                                                style = MonoTimestampStyle,
                                                color = MaterialTheme.colorScheme.tertiary
                                            )
                                        }
                                        Text(
                                            text = "From ${formatMinSecWords(s)} to ${formatMinSecWords(e)} • Length: ${formatMinSecWords(e - s)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            if (ranges.size > 8) {
                                Text(
                                    text = "+${ranges.size - 8} additional clips",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val formats = buildList {
                                if (NativeAudioBridge.isCoreFfmpegReady || track.isMp3) add(OutputFormat.MP3)
                                add(OutputFormat.M4A_AAC)
                                add(OutputFormat.WAV_PCM)
                                if (viewModel.encoderAvailability[OutputFormat.OGG_OPUS] == true) {
                                    add(OutputFormat.OGG_OPUS)
                                }
                            }
                            Text("Output Format", style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                formats.forEach { fmt ->
                                    FilterChip(
                                        selected = state.outputFormat == fmt,
                                        onClick = { viewModel.setSplitterFormat(fmt) },
                                        label = { Text(fmt.displayName) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = state.outputPrefix,
                                onValueChange = viewModel::setSplitterPrefix,
                                label = { Text("Clip Filename Prefix") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("splitter_prefix_input")
                            )

                            Button(
                                onClick = viewModel::exportSplit,
                                enabled = ranges.size >= 2,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("splitter_export_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (ranges.size >= 2) {
                                        "Split into ${ranges.size} Clips"
                                    } else {
                                        "Record or Choose Split Points First"
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
