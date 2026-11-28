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
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.ui.CutterUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.components.WaveformRangeEditor
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CutterScreen(
    state: CutterUiState,
    playerState: PlayerState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadCutterTrack(uri)
    }

    val launchPicker = {
        picker.launch(arrayOf("audio/*"))
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    text = "Audio Cutter & Trimmer",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Drag handles or tap fine-tune buttons for frame-accurate trimming.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val track = state.track
            if (track == null) {
                item {
                    EmptyAudioPickerCard(
                        title = "Select Audio to Cut",
                        subtitle = "Supports MP3, M4A, AAC, WAV, OGG, OPUS, and FLAC",
                        buttonLabel = "Choose Audio File",
                        accentColor = MaterialTheme.colorScheme.primary,
                        isLoading = state.isLoadingTrack,
                        testTag = "cutter_pick_audio_btn",
                        onPickClick = launchPicker
                    )
                }
            } else {
                item {
                    SelectedTrackHeader(
                        track = track,
                        isPlaying = playerState.activeSourceId == track.id && playerState.isPlaying,
                        onTogglePlay = { viewModel.toggleTrackPlayback(track) },
                        onChangeFile = launchPicker
                    )
                }

                item {
                    val isCutterPreviewPlaying =
                        playerState.activeSourceId == "cutter_${track.id}" && playerState.isPlaying
                    WaveformRangeEditor(
                        waveform = track.waveform,
                        durationMs = track.durationMs,
                        startMs = state.startMs,
                        endMs = state.endMs,
                        playheadMs = if (playerState.activeSourceId?.contains(track.id) == true) {
                            playerState.positionMs
                        } else {
                            state.startMs
                        },
                        isPlaying = isCutterPreviewPlaying,
                        onRangeChange = viewModel::updateCutterRange,
                        onSeek = viewModel::seekPlayback
                    )
                }

                item {
                    // Fine-tune start / end steppers + preview selection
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
                            FineTuneRow(
                                label = "Start Time",
                                value = formatDuration(state.startMs, includeMillis = true),
                                onMinus1s = { viewModel.nudgeCutterStart(-1000L) },
                                onMinus100ms = { viewModel.nudgeCutterStart(-100L) },
                                onPlus100ms = { viewModel.nudgeCutterStart(100L) },
                                onPlus1s = { viewModel.nudgeCutterStart(1000L) }
                            )
                            FineTuneRow(
                                label = "End Time",
                                value = formatDuration(state.endMs, includeMillis = true),
                                onMinus1s = { viewModel.nudgeCutterEnd(-1000L) },
                                onMinus100ms = { viewModel.nudgeCutterEnd(-100L) },
                                onPlus100ms = { viewModel.nudgeCutterEnd(100L) },
                                onPlus1s = { viewModel.nudgeCutterEnd(1000L) }
                            )

                            OutlinedButton(
                                onClick = viewModel::previewCutterSelection,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("cutter_preview_selection_btn")
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Preview Trimmed Range")
                            }
                        }
                    }
                }

                item {
                    // Mastering FX: Fade In, Fade Out, Gain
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
                            Text("Fade & Volume Mastering", style = MaterialTheme.typography.titleMedium)

                            Text("Fade In", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(0L to "Off", 1000L to "1s", 2000L to "2s", 3000L to "3s").forEach { (ms, label) ->
                                    FilterChip(
                                        selected = state.fadeInMs == ms,
                                        onClick = { viewModel.setCutterFadeIn(ms) },
                                        label = { Text(label) }
                                    )
                                }
                            }

                            Text("Fade Out", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(0L to "Off", 1000L to "1s", 2000L to "2s", 3000L to "3s").forEach { (ms, label) ->
                                    FilterChip(
                                        selected = state.fadeOutMs == ms,
                                        onClick = { viewModel.setCutterFadeOut(ms) },
                                        label = { Text(label) }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Volume Gain", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    text = "${(state.volumeGain * 100).roundToInt()}%",
                                    style = MonoTimestampStyle,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            Slider(
                                value = state.volumeGain,
                                onValueChange = viewModel::setCutterGain,
                                valueRange = 0.5f..2.0f
                            )
                        }
                    }
                }

                item {
                    // Output Settings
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
                            Text("Export Settings", style = MaterialTheme.typography.titleMedium)

                            val availableFormats = buildList {
                                val canNativeMp3 = NativeAudioBridge.isCoreFfmpegReady
                                val losslessMp3Ok = track.isMp3 && state.fadeInMs == 0L && state.fadeOutMs == 0L && kotlin.math.abs(state.volumeGain - 1f) < 0.02f
                                if (canNativeMp3 || losslessMp3Ok) {
                                    add(OutputFormat.MP3)
                                }
                                add(OutputFormat.M4A_AAC)
                                add(OutputFormat.WAV_PCM)
                                if (viewModel.encoderAvailability[OutputFormat.OGG_OPUS] == true) {
                                    add(OutputFormat.OGG_OPUS)
                                }
                            }

                            Text("Output Format", style = MaterialTheme.typography.labelMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                availableFormats.forEach { fmt ->
                                    FilterChip(
                                        selected = state.outputFormat == fmt,
                                        onClick = { viewModel.setCutterFormat(fmt) },
                                        label = { Text(fmt.displayName) }
                                    )
                                }
                            }

                            if (state.outputFormat.supportsBitrate) {
                                Text("Bitrate", style = MaterialTheme.typography.labelMedium)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    BitrateOption.entries.forEach { br ->
                                        FilterChip(
                                            selected = state.bitrate == br,
                                            onClick = { viewModel.setCutterBitrate(br) },
                                            label = { Text(br.label) }
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = state.outputName,
                                onValueChange = viewModel::setCutterOutputName,
                                label = { Text("Output File Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cutter_filename_input")
                            )

                            Spacer(Modifier.height(4.dp))

                            Button(
                                onClick = viewModel::exportCut,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("cutter_export_btn")
                            ) {
                                Icon(Icons.Rounded.ContentCut, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Cut & Export Audio")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FineTuneRow(
    label: String,
    value: String,
    onMinus1s: () -> Unit,
    onMinus100ms: () -> Unit,
    onPlus100ms: () -> Unit,
    onPlus1s: () -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MonoTimestampStyle, color = MaterialTheme.colorScheme.primary)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onMinus1s, modifier = Modifier.minimumInteractiveComponentSize()) { Text("-1s") }
            TextButton(onClick = onMinus100ms, modifier = Modifier.minimumInteractiveComponentSize()) { Text("-0.1s") }
            TextButton(onClick = onPlus100ms, modifier = Modifier.minimumInteractiveComponentSize()) { Text("+0.1s") }
            TextButton(onClick = onPlus1s, modifier = Modifier.minimumInteractiveComponentSize()) { Text("+1s") }
        }
    }
}
