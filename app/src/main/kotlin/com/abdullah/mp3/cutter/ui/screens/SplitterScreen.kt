package com.abdullah.mp3.cutter.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.SplitMode
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.ui.SplitterUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.components.WaveformSplitCanvas
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle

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
                    text = "Split long tracks into equal clips, fixed durations, or custom waveform pins.",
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

                item {
                    SelectedTrackHeader(
                        track = track,
                        isPlaying = playerState.activeSourceId == track.id && playerState.isPlaying,
                        onTogglePlay = { viewModel.toggleTrackPlayback(track) },
                        onChangeFile = launchPicker
                    )
                }

                item {
                    WaveformSplitCanvas(
                        waveform = track.waveform,
                        durationMs = track.durationMs,
                        rangesMs = ranges,
                        interactiveMarkers = state.mode == SplitMode.CUSTOM_MARKERS,
                        onTapPosition = viewModel::toggleCustomSplitMarker
                    )
                    if (state.mode == SplitMode.CUSTOM_MARKERS) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Tap anywhere on the waveform to add or remove a split pin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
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
                                    selected = state.mode == SplitMode.EQUAL_PARTS,
                                    onClick = { viewModel.setSplitMode(SplitMode.EQUAL_PARTS) },
                                    label = { Text("Equal Parts") }
                                )
                                FilterChip(
                                    selected = state.mode == SplitMode.FIXED_INTERVAL,
                                    onClick = { viewModel.setSplitMode(SplitMode.FIXED_INTERVAL) },
                                    label = { Text("Fixed Duration") }
                                )
                                FilterChip(
                                    selected = state.mode == SplitMode.CUSTOM_MARKERS,
                                    onClick = { viewModel.setSplitMode(SplitMode.CUSTOM_MARKERS) },
                                    label = { Text("Custom Pins") }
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
                                }
                                SplitMode.CUSTOM_MARKERS -> {
                                    Text(
                                        text = "${state.customMarkersMs.size} split pin(s) placed -> ${ranges.size} output clips",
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
                            ranges.take(6).forEachIndexed { idx, (s, e) ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Part ${idx + 1}", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            text = "${formatDuration(s)} -> ${formatDuration(e)} (${formatDuration(e - s)})",
                                            style = MonoTimestampStyle,
                                            color = MaterialTheme.colorScheme.tertiary
                                        )
                                    }
                                }
                            }
                            if (ranges.size > 6) {
                                Text(
                                    text = "+${ranges.size - 6} additional clips",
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
                                enabled = ranges.isNotEmpty(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("splitter_export_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Split into ${ranges.size} Clips")
                            }
                        }
                    }
                }
            }
        }
    }
}
