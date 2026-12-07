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
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.model.formatMinSecWords
import com.abdullah.mp3.cutter.ui.SplitterUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.components.WaveformSplitCanvas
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
    val encoderAvailability by viewModel.encoderAvailability.collectAsStateWithLifecycle()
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
            }

            val track = state.track
            if (track == null) {
                item {
                    EmptyAudioPickerCard(
                        title = "Select Audio to Split",
                        subtitle = "Keep only the part you want",
                        buttonLabel = "Choose File",
                        accentColor = MaterialTheme.colorScheme.tertiary,
                        isLoading = state.isLoadingTrack,
                        testTag = "splitter_pick_audio_btn",
                        onPickClick = launchPicker
                    )
                }
            } else {
                val splitterSourceId = "splitter_${track.id}"
                val isSplitterPlaying =
                    playerState.activeSourceId == splitterSourceId && playerState.isPlaying
                val currentSliderMs = if (isSplitterPlaying) {
                    playerState.positionMs.coerceIn(0L, track.durationMs)
                } else {
                    state.sliderPositionMs.coerceIn(0L, track.durationMs)
                }
                val liveRange = if (state.isSplitRecordingActive && state.recordedStartMs != null) {
                    minOf(state.recordedStartMs, currentSliderMs) to maxOf(state.recordedStartMs, currentSliderMs)
                } else {
                    null
                }
                val selectedRange = state.splitSegment?.let { it.startMs to it.endMs }

                item {
                    SelectedTrackHeader(
                        track = track,
                        showPlayButton = false,
                        onChangeFile = launchPicker
                    )
                }

                item {
                    WaveformSplitCanvas(
                        waveform = track.waveform,
                        durationMs = track.durationMs,
                        selectedRangeMs = selectedRange,
                        activeRangeMs = liveRange,
                        onTapPosition = viewModel::seekSplitterSlider,
                        playheadMs = currentSliderMs
                    )
                }

                item {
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
                            Text(
                                text = "Smart Split",
                                style = MaterialTheme.typography.titleMedium
                            )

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
                                        contentDescription = if (isSplitterPlaying) "Pause" else "Play"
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
                                        contentDescription = "Record Split Time",
                                        tint = if (isArmedOrActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = when {
                                            state.isSplitRecordingActive -> "Recording..."
                                            state.isSplitRecordingArmed -> "Tap Play"
                                            else -> "Record Split Time"
                                        },
                                        maxLines = 1
                                    )
                                }
                            }

                            val startMark = state.recordedStartMs
                            val endMark = if (state.isSplitRecordingActive) currentSliderMs else state.recordedEndMs
                            AnimatedVisibility(visible = state.isSplitRecordingArmed || (startMark != null && endMark != null && state.splitSegment == null)) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = when {
                                            state.isSplitRecordingActive && startMark != null ->
                                                "Recording: ${formatMinSecWords(startMark)} -> ${formatMinSecWords(currentSliderMs)}"
                                            state.isSplitRecordingArmed && startMark != null ->
                                                "Ready from ${formatMinSecWords(startMark)} • Tap Play"
                                            startMark != null && endMark != null ->
                                                "${formatMinSecWords(startMark)} -> ${formatMinSecWords(endMark)}"
                                            else -> ""
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }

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

                            AnimatedVisibility(visible = state.splitSegment != null && state.lastCalculatedSummary != null) {
                                val isPreviewPlaying =
                                    playerState.activeSourceId == "splitter_preview_${track.id}" && playerState.isPlaying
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
                                                contentDescription = "Split ready",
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
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = viewModel::previewSplitterSegment,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("splitter_preview_btn")
                                            ) {
                                                Icon(
                                                    imageVector = if (isPreviewPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(if (isPreviewPlaying) "Pause" else "Preview")
                                            }
                                            TextButton(
                                                onClick = viewModel::clearCalculatedSplit,
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("splitter_clear_splits_btn")
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Close,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("Clear")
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
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val formats = buildList {
                                if (NativeAudioBridge.isCoreFfmpegReady || track.isMp3) add(OutputFormat.MP3)
                                add(OutputFormat.M4A_AAC)
                                add(OutputFormat.WAV_PCM)
                                if (encoderAvailability[OutputFormat.OGG_OPUS] == true) {
                                    add(OutputFormat.OGG_OPUS)
                                }
                            }
                            Text("Format", style = MaterialTheme.typography.labelMedium)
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
                                label = { Text("File Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("splitter_prefix_input")
                            )

                            Button(
                                onClick = viewModel::exportSplit,
                                enabled = state.splitSegment != null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("splitter_export_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (state.splitSegment != null) "Save Split Audio"
                                    else "Calculate Split Time First"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
