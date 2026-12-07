package com.abdullah.mp3.cutter.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.AudioTrackInfo
import com.abdullah.mp3.cutter.model.ExportedAudio
import com.abdullah.mp3.cutter.model.ProcessingState
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.model.formatFileSize
import com.abdullah.mp3.cutter.ui.theme.MonoLabelSmall
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import com.abdullah.mp3.cutter.ui.theme.StudioMint

@Composable
fun SelectedTrackHeader(
    track: AudioTrackInfo,
    isPlaying: Boolean = false,
    onTogglePlay: () -> Unit = {},
    onChangeFile: () -> Unit,
    showPlayButton: Boolean = true,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AudioFile,
                    contentDescription = "Audio track",
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${track.extension.uppercase()} • ${formatDuration(track.durationMs)} • ${track.sampleRate / 1000} kHz • ${formatFileSize(track.sizeBytes)}",
                    style = MonoLabelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (showPlayButton) {
                IconButton(
                    onClick = onTogglePlay,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("track_preview_play_btn")
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            TextButton(
                onClick = onChangeFile,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("change_audio_file_btn")
            ) {
                Text("Change")
            }
        }
    }
}

@Composable
fun EmptyAudioPickerCard(
    title: String,
    subtitle: String,
    buttonLabel: String,
    accentColor: Color,
    isLoading: Boolean,
    testTag: String,
    onPickClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .border(
                width = 1.5.dp,
                brush = Brush.linearGradient(
                    listOf(accentColor.copy(alpha = 0.6f), MaterialTheme.colorScheme.outline)
                ),
                shape = RoundedCornerShape(24.dp)
            )
            .clickable(enabled = !isLoading, onClick = onPickClick)
            .testTag(testTag),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AudioFile,
                    contentDescription = title,
                    tint = accentColor,
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            if (isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth(0.65f)
                        .clearAndSetSemantics {},
                    color = accentColor
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Analyzing audio waveform...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Button(
                    onClick = onPickClick,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(buttonLabel)
                }
            }
        }
    }
}

@Composable
fun MiniPlayerBanner(
    playerState: PlayerState,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(visible = playerState.activeSourceId != null) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 4.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onTogglePause,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playerState.isPlaying) "Pause" else "Resume",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = playerState.activeTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatDuration(playerState.positionMs)} / ${formatDuration(playerState.durationMs)}",
                        style = MonoTimestampStyle,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                IconButton(
                    onClick = onStop,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Stop playback"
                    )
                }
            }
        }
    }
}

@Composable
fun ProcessingOverlayDialog(
    state: ProcessingState,
    onPlayExport: (ExportedAudio) -> Unit,
    onShareExport: (ExportedAudio) -> Unit,
    onSaveCopy: (ExportedAudio) -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        ProcessingState.Idle -> Unit
        is ProcessingState.Running -> {
            val animatedProgress by animateFloatAsState(
                targetValue = state.progress.coerceIn(0f, 1f),
                label = "export_progress"
            )
            val percent = (state.progress.coerceIn(0f, 1f) * 100).toInt()
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Processing Audio") },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = state.stage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(16.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clearAndSetSemantics {
                                    contentDescription = "Processing audio in background"
                                }
                        ) {
                            LinearProgressIndicator(
                                progress = { animatedProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .clearAndSetSemantics {}
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "$percent%",
                                style = MonoTimestampStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                confirmButton = {}
            )
        }
        is ProcessingState.Success -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Export complete",
                        tint = StudioMint,
                        modifier = Modifier.size(36.dp)
                    )
                },
                title = { Text("Export Complete") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = state.summary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        state.outputs.take(4).forEach { item ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.fileName,
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${item.formatLabel} • ${formatDuration(item.durationMs)} • ${formatFileSize(item.sizeBytes)}",
                                            style = MonoLabelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onPlayExport(item) }) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play ${item.fileName}")
                                    }
                                    IconButton(onClick = { onShareExport(item) }) {
                                        Icon(Icons.Rounded.Share, contentDescription = "Share ${item.fileName}")
                                    }
                                    IconButton(onClick = { onSaveCopy(item) }) {
                                        Icon(Icons.Rounded.SaveAlt, contentDescription = "Save copy of ${item.fileName}")
                                    }
                                }
                            }
                        }
                        if (state.outputs.size > 4) {
                            Text(
                                text = "+${state.outputs.size - 4} more files available in Exports tab",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("export_done_btn")
                    ) {
                        Text("Done")
                    }
                }
            )
        }
        is ProcessingState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = "Error",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(34.dp)
                    )
                },
                title = { Text("Processing Error") },
                text = { Text(state.message, style = MaterialTheme.typography.bodyMedium) },
                confirmButton = {
                    OutlinedButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Close")
                    }
                }
            )
        }
    }
}
