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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.model.formatFileSize
import com.abdullah.mp3.cutter.ui.MergerUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.theme.MonoLabelSmall
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MergerScreen(
    state: MergerUiState,
    playerState: PlayerState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val multiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addMergerTracks(uris)
    }

    val launchPicker = {
        multiPicker.launch(arrayOf("audio/*"))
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = "Audio Merger",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Combine multiple MP3, M4A, WAV, or OGG tracks in any order with optional crossfade.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.tracks.isEmpty()) {
                item {
                    EmptyAudioPickerCard(
                        title = "Add Audio Tracks to Merge",
                        subtitle = "Select 2 or more tracks from your device",
                        buttonLabel = "Select Audio Files",
                        accentColor = MaterialTheme.colorScheme.secondary,
                        isLoading = state.isLoadingTracks,
                        testTag = "merger_pick_tracks_btn",
                        onPickClick = launchPicker
                    )
                }
            } else {
                item {
                    val totalDuration = state.tracks.sumOf { it.durationMs }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${state.tracks.size} Tracks Queued",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "Total ${formatDuration(totalDuration)}",
                                style = MonoTimestampStyle,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                itemsIndexed(state.tracks, key = { _, item -> item.id }) { index, track ->
                    val isPlaying = playerState.activeSourceId == track.id && playerState.isPlaying
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = "#${index + 1}",
                                    style = MonoTimestampStyle,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${track.extension.uppercase()} • ${formatDuration(track.durationMs)} • ${formatFileSize(track.sizeBytes)}",
                                    style = MonoLabelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { viewModel.toggleTrackPlayback(track) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play"
                                )
                            }
                            IconButton(
                                onClick = { viewModel.moveMergerTrack(index, -1) },
                                enabled = index > 0,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move track up")
                            }
                            IconButton(
                                onClick = { viewModel.moveMergerTrack(index, 1) },
                                enabled = index < state.tracks.lastIndex,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move track down")
                            }
                            IconButton(
                                onClick = { viewModel.removeMergerTrack(track.id) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Remove track")
                            }
                        }
                    }
                }

                item {
                    OutlinedButton(
                        onClick = launchPicker,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("merger_add_more_btn")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Add More Tracks")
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
                            Text("Transition & Export", style = MaterialTheme.typography.titleMedium)

                            Text("Crossfade Between Tracks", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(0L to "Gapless", 1000L to "1s", 2000L to "2s", 3000L to "3s").forEach { (ms, label) ->
                                    FilterChip(
                                        selected = state.crossfadeMs == ms,
                                        onClick = { viewModel.setMergerCrossfade(ms) },
                                        label = { Text(label) }
                                    )
                                }
                            }

                            val allMp3 = state.tracks.all { it.isMp3 }
                            val formats = buildList {
                                if (NativeAudioBridge.isCoreFfmpegReady || (allMp3 && state.crossfadeMs == 0L)) {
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
                                formats.forEach { fmt ->
                                    FilterChip(
                                        selected = state.outputFormat == fmt,
                                        onClick = { viewModel.setMergerFormat(fmt) },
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
                                            onClick = { viewModel.setMergerBitrate(br) },
                                            label = { Text(br.label) }
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = state.outputName,
                                onValueChange = viewModel::setMergerOutputName,
                                label = { Text("Merged File Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("merger_filename_input")
                            )

                            Spacer(Modifier.height(4.dp))

                            Button(
                                onClick = viewModel::exportMerge,
                                enabled = state.tracks.size >= 2,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("merger_export_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.CallMerge, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (state.tracks.size >= 2) "Merge ${state.tracks.size} Tracks"
                                    else "Add at least 2 tracks"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
