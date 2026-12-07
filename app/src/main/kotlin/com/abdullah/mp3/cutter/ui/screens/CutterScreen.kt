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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.model.formatMinSecWords
import com.abdullah.mp3.cutter.ui.CutterUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.components.WaveformCutRecorderCanvas
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import com.abdullah.mp3.cutter.ui.theme.StudioMint
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CutterScreen(
    state: CutterUiState,
    playerState: PlayerState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val encoderAvailability by viewModel.encoderAvailability.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadCutterTrack(uri)
    }

    val launchPicker = { picker.launch(arrayOf("audio/*")) }
    var showEffects by remember { mutableStateOf(false) }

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
                    text = "Audio Cutter",
                    style = MaterialTheme.typography.headlineSmall
                )
            }

            val track = state.track
            if (track == null) {
                item {
                    EmptyAudioPickerCard(
                        title = "Select Audio to Cut",
                        subtitle = "Choose an audio file",
                        buttonLabel = "Choose File",
                        accentColor = MaterialTheme.colorScheme.primary,
                        isLoading = state.isLoadingTrack,
                        testTag = "cutter_pick_audio_btn",
                        onPickClick = launchPicker
                    )
                }
            } else {
                val cutterSourceId = "cutter_${track.id}"
                val isCutterPlaying =
                    playerState.activeSourceId == cutterSourceId && playerState.isPlaying
                val currentSliderMs = if (isCutterPlaying) {
                    playerState.positionMs.coerceIn(0L, track.durationMs)
                } else {
                    state.sliderPositionMs.coerceIn(0L, track.durationMs)
                }
                val liveCutRange = if (state.isCutRecordingActive && state.recordedCutStartMs != null) {
                    minOf(state.recordedCutStartMs, currentSliderMs) to maxOf(state.recordedCutStartMs, currentSliderMs)
                } else {
                    null
                }

                item {
                    SelectedTrackHeader(
                        track = track,
                        showPlayButton = false,
                        onChangeFile = launchPicker
                    )
                }

                item {
                    WaveformCutRecorderCanvas(
                        waveform = track.waveform,
                        durationMs = track.durationMs,
                        cutRangesMs = state.cutOutSegments.map { it.startMs to it.endMs },
                        activeCutRangeMs = liveCutRange,
                        playheadMs = currentSliderMs,
                        onTapPosition = viewModel::seekCutterSlider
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
                                text = "Record & Cut",
                                style = MaterialTheme.typography.titleMedium
                            )

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Slider(
                                    value = currentSliderMs.toFloat(),
                                    onValueChange = { viewModel.seekCutterSlider(it.toLong()) },
                                    valueRange = 0f..track.durationMs.coerceAtLeast(1L).toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.secondary,
                                        activeTrackColor = MaterialTheme.colorScheme.secondary
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("cutter_slider")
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
                                    onClick = viewModel::toggleCutterPlayback,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("cutter_play_pause_btn")
                                ) {
                                    Icon(
                                        imageVector = if (isCutterPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isCutterPlaying) "Pause" else "Play"
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isCutterPlaying) "Pause" else "Play")
                                }

                                val isArmedOrActive = state.isCutRecordingArmed || state.isCutRecordingActive
                                val recordBtnColors = if (isArmedOrActive) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                } else {
                                    ButtonDefaults.outlinedButtonColors()
                                }
                                OutlinedButton(
                                    onClick = viewModel::toggleRecordCuttingSound,
                                    colors = recordBtnColors,
                                    modifier = Modifier
                                        .weight(1.45f)
                                        .height(50.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("cutter_record_cut_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FiberManualRecord,
                                        contentDescription = "Record Cutting Sound",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = when {
                                            state.isCutRecordingActive -> "Recording..."
                                            state.isCutRecordingArmed -> "Tap Play"
                                            else -> "Record Cutting Sound"
                                        },
                                        maxLines = 1
                                    )
                                }
                            }

                            val startMark = state.recordedCutStartMs
                            val endMark = if (state.isCutRecordingActive) currentSliderMs else state.recordedCutEndMs
                            AnimatedVisibility(visible = state.isCutRecordingArmed || (startMark != null && endMark != null)) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = when {
                                            state.isCutRecordingActive && startMark != null ->
                                                "Cutting: ${formatMinSecWords(startMark)} -> ${formatMinSecWords(currentSliderMs)}"
                                            state.isCutRecordingArmed && startMark != null ->
                                                "Ready at ${formatMinSecWords(startMark)} • Tap Play"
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

                            val canCalculateCut = state.isCutRecordingActive ||
                                (state.recordedCutStartMs != null && state.recordedCutEndMs != null) ||
                                currentSliderMs >= 400L
                            Button(
                                onClick = viewModel::calculateAndCut,
                                enabled = canCalculateCut,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("cutter_calculate_and_cut_btn")
                            ) {
                                Icon(Icons.Rounded.ContentCut, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Calculate & Cut")
                            }

                            if (state.cutFeedbackMessage != null) {
                                Text(
                                    text = state.cutFeedbackMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }

                            AnimatedVisibility(visible = state.cutOutSegments.isNotEmpty()) {
                                val isCleanPreviewPlaying =
                                    playerState.activeSourceId == "cutter_clean_${track.id}" && playerState.isPlaying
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
                                                contentDescription = "Cut applied",
                                                tint = StudioMint,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = state.lastCutSummary ?: "Remaining: ${formatMinSecWords(state.totalKeptDurationMs())}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }

                                        state.cutOutSegments.forEachIndexed { idx, seg ->
                                            Surface(
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "Cut #${idx + 1}: ${formatMinSecWords(seg.startMs)} -> ${formatMinSecWords(seg.endMs)}",
                                                        style = MaterialTheme.typography.bodySmall
                                                    )
                                                    IconButton(
                                                        onClick = { viewModel.removeCutSegment(idx) },
                                                        modifier = Modifier.minimumInteractiveComponentSize()
                                                    ) {
                                                        Icon(
                                                            Icons.Rounded.Close,
                                                            contentDescription = "Undo cut #${idx + 1}",
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = viewModel::previewCleanCutterAudio,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("cutter_preview_selection_btn")
                                            ) {
                                                Icon(
                                                    imageVector = if (isCleanPreviewPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(if (isCleanPreviewPlaying) "Pause" else "Preview Clean")
                                            }
                                            TextButton(
                                                onClick = viewModel::clearAllCuts,
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("cutter_clear_cuts_btn")
                                            ) {
                                                Text("Reset")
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
                            val availableFormats = buildList {
                                val canNativeMp3 = NativeAudioBridge.isCoreFfmpegReady
                                val losslessMp3Ok = track.isMp3 && state.fadeInMs == 0L && state.fadeOutMs == 0L && kotlin.math.abs(state.volumeGain - 1f) < 0.02f
                                if (canNativeMp3 || losslessMp3Ok) {
                                    add(OutputFormat.MP3)
                                }
                                add(OutputFormat.M4A_AAC)
                                add(OutputFormat.WAV_PCM)
                                if (encoderAvailability[OutputFormat.OGG_OPUS] == true) {
                                    add(OutputFormat.OGG_OPUS)
                                }
                            }

                            Text("Format", style = MaterialTheme.typography.labelMedium)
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
                                Text("Quality", style = MaterialTheme.typography.labelMedium)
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

                            TextButton(
                                onClick = { showEffects = !showEffects },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Fade & Volume")
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = if (showEffects) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null
                                )
                            }

                            AnimatedVisibility(visible = showEffects) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                        Text("Volume", style = MaterialTheme.typography.labelMedium)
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

                            OutlinedTextField(
                                value = state.outputName,
                                onValueChange = viewModel::setCutterOutputName,
                                label = { Text("File Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cutter_filename_input")
                            )

                            Spacer(Modifier.height(4.dp))

                            Button(
                                onClick = viewModel::exportCut,
                                enabled = state.cutOutSegments.isNotEmpty(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("cutter_export_btn")
                            ) {
                                Icon(Icons.Rounded.ContentCut, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (state.cutOutSegments.isNotEmpty()) "Save Clean Audio"
                                    else "Cut a Section First"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
