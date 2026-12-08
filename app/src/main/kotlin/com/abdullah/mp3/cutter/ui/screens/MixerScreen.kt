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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.MixerDurationMode
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.ui.MixerUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.theme.MonoLabelSmall
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MixerScreen(
    state: MixerUiState,
    playerState: PlayerState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val encoderAvailability by viewModel.encoderAvailability.collectAsStateWithLifecycle()

    val voicePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadMixerVoiceTrack(uri)
    }
    val musicPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadMixerMusicTrack(uri)
    }

    val launchVoicePicker = { voicePicker.launch(arrayOf("*/*")) }
    val launchMusicPicker = { musicPicker.launch(arrayOf("*/*")) }

    val mixerFormats = listOf(
        OutputFormat.MP3,
        OutputFormat.M4A_AAC,
        OutputFormat.WAV_PCM,
        OutputFormat.FLAC,
        OutputFormat.OGG_OPUS
    )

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
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Audio Mixer",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "FFMPEG 6.1.0",
                                style = MonoLabelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Text(
                        text = "Blend voiceover or vocals with background music",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Track 1: Voice / Primary Audio
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Track 1 • Voice / Primary Audio",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    val voiceTrack = state.voiceTrack
                    if (voiceTrack == null) {
                        EmptyAudioPickerCard(
                            title = "Select Voice or Primary Track",
                            subtitle = "Pick speech, vocals, podcast, or main narration audio",
                            buttonLabel = "Choose Voice Track",
                            accentColor = MaterialTheme.colorScheme.primary,
                            isLoading = state.isLoadingVoice,
                            testTag = "mixer_pick_voice_btn",
                            onPickClick = launchVoicePicker
                        )
                    } else {
                        SelectedTrackHeader(
                            track = voiceTrack,
                            isPlaying = playerState.activeSourceId == voiceTrack.id && playerState.isPlaying,
                            onTogglePlay = { viewModel.toggleTrackPlayback(voiceTrack) },
                            onChangeFile = launchVoicePicker,
                            showPlayButton = true
                        )
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Voice Level", style = MaterialTheme.typography.labelLarge)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "${(state.voiceVolume * 100).roundToInt()}%",
                                            style = MonoTimestampStyle,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        IconButton(
                                            onClick = viewModel::clearMixerVoiceTrack,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("mixer_clear_voice_btn")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Remove voice track",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                Slider(
                                    value = state.voiceVolume,
                                    onValueChange = viewModel::setMixerVoiceVolume,
                                    valueRange = 0f..2.0f,
                                    modifier = Modifier.testTag("mixer_voice_volume_slider")
                                )
                            }
                        }
                    }
                }
            }

            // Track 2: Background Music
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Track 2 • Background Music",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }

                        if (state.voiceTrack != null && state.musicTrack != null) {
                            OutlinedButton(
                                onClick = viewModel::swapMixerTracks,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("mixer_swap_tracks_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapVert,
                                    contentDescription = "Swap tracks",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Swap")
                            }
                        }
                    }

                    val musicTrack = state.musicTrack
                    if (musicTrack == null) {
                        EmptyAudioPickerCard(
                            title = "Select Background Music",
                            subtitle = "Pick instrumental, beat, or ambient music to mix behind voice",
                            buttonLabel = "Choose Music Track",
                            accentColor = MaterialTheme.colorScheme.secondary,
                            isLoading = state.isLoadingMusic,
                            testTag = "mixer_pick_music_btn",
                            onPickClick = launchMusicPicker
                        )
                    } else {
                        SelectedTrackHeader(
                            track = musicTrack,
                            isPlaying = playerState.activeSourceId == musicTrack.id && playerState.isPlaying,
                            onTogglePlay = { viewModel.toggleTrackPlayback(musicTrack) },
                            onChangeFile = launchMusicPicker,
                            showPlayButton = true
                        )
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Music Level", style = MaterialTheme.typography.labelLarge)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "${(state.musicVolume * 100).roundToInt()}%",
                                            style = MonoTimestampStyle,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        IconButton(
                                            onClick = viewModel::clearMixerMusicTrack,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("mixer_clear_music_btn")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Remove music track",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                Slider(
                                    value = state.musicVolume,
                                    onValueChange = viewModel::setMixerMusicVolume,
                                    valueRange = 0f..2.0f,
                                    modifier = Modifier.testTag("mixer_music_volume_slider")
                                )
                            }
                        }
                    }
                }
            }

            // Mix Balance, Timing & Auto-Ducking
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text("Timing, Ducking & Fades", style = MaterialTheme.typography.titleMedium)
                        }

                        // Voice Intro Delay
                        Text("Voice Intro Delay (Music plays first)", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0L, 1000L, 2000L, 3000L, 5000L).forEach { delayMs ->
                                val sec = delayMs / 1000L
                                FilterChip(
                                    selected = state.voiceDelayMs == delayMs,
                                    onClick = { viewModel.setMixerVoiceDelay(delayMs) },
                                    label = { Text(if (delayMs == 0L) "No Delay" else "${sec}s") },
                                    modifier = Modifier.testTag("mixer_voice_delay_${sec}s")
                                )
                            }
                        }

                        // Music Start Offset
                        Text("Music Start Offset", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0L, 5000L, 10000L, 15000L, 30000L).forEach { offsetMs ->
                                val sec = offsetMs / 1000L
                                FilterChip(
                                    selected = state.musicOffsetMs == offsetMs,
                                    onClick = { viewModel.setMixerMusicOffset(offsetMs) },
                                    label = { Text(if (offsetMs == 0L) "Start (0s)" else "${sec}s") },
                                    modifier = Modifier.testTag("mixer_music_offset_${sec}s")
                                )
                            }
                        }

                        // Output Length Mode
                        Text("Output Length", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MixerDurationMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.durationMode == mode,
                                    onClick = { viewModel.setMixerDurationMode(mode) },
                                    label = { Text(mode.label) },
                                    modifier = Modifier.testTag("mixer_duration_${mode.name.lowercase()}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        // Auto-Ducking Switch
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Auto-Duck Music Under Voice", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Lowers music automatically when speech is heard",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.autoDuck,
                                onCheckedChange = viewModel::setMixerAutoDuck,
                                modifier = Modifier.testTag("mixer_auto_duck_switch")
                            )
                        }

                        // Loop Music Switch
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Loop Background Music", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Repeat music seamlessly if voice track is longer",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.loopMusic,
                                onCheckedChange = viewModel::setMixerLoopMusic,
                                modifier = Modifier.testTag("mixer_loop_music_switch")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        // Music Fade In / Fade Out
                        Text("Music Fade In", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0L, 1000L, 2000L, 3000L).forEach { ms ->
                                FilterChip(
                                    selected = state.musicFadeInMs == ms,
                                    onClick = { viewModel.setMixerMusicFadeIn(ms) },
                                    label = { Text(if (ms == 0L) "Off" else "${ms / 1000}s") }
                                )
                            }
                        }

                        Text("Music Fade Out", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0L, 1000L, 2000L, 3000L).forEach { ms ->
                                FilterChip(
                                    selected = state.musicFadeOutMs == ms,
                                    onClick = { viewModel.setMixerMusicFadeOut(ms) },
                                    label = { Text(if (ms == 0L) "Off" else "${ms / 1000}s") }
                                )
                            }
                        }
                    }
                }
            }

            // Export Card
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Export Mixed Audio", style = MaterialTheme.typography.titleMedium)
                            if (state.voiceTrack != null && state.musicTrack != null) {
                                val voiceSpan = state.voiceDelayMs + state.voiceTrack.durationMs
                                val musicSpan = (state.musicTrack.durationMs - state.musicOffsetMs).coerceAtLeast(0L)
                                val estDur = if (state.durationMode.matchVoice) {
                                    voiceSpan
                                } else {
                                    maxOf(voiceSpan, musicSpan)
                                }
                                Text(
                                    text = "Est. ${formatDuration(estDur)}",
                                    style = MonoTimestampStyle,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }

                        Text("Output Format", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            mixerFormats.forEach { fmt ->
                                val enabled = encoderAvailability[fmt] == true ||
                                    fmt in setOf(OutputFormat.M4A_AAC, OutputFormat.WAV_PCM, OutputFormat.OGG_OPUS)
                                FilterChip(
                                    selected = state.outputFormat == fmt,
                                    enabled = enabled,
                                    onClick = { viewModel.setMixerFormat(fmt) },
                                    label = { Text(fmt.displayName) },
                                    modifier = Modifier.testTag("mixer_format_${fmt.name.lowercase()}")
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
                                        onClick = { viewModel.setMixerBitrate(br) },
                                        label = { Text(br.label) }
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.outputName,
                            onValueChange = viewModel::setMixerOutputName,
                            label = { Text("Output File Name") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("mixer_filename_input")
                        )

                        val canMix = state.voiceTrack != null && state.musicTrack != null
                        Button(
                            onClick = viewModel::exportMix,
                            enabled = canMix,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("mixer_export_btn")
                        ) {
                            Icon(Icons.Rounded.GraphicEq, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (canMix) {
                                    "Mix & Export ${state.outputFormat.displayName}"
                                } else {
                                    "Select Both Tracks to Mix"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
