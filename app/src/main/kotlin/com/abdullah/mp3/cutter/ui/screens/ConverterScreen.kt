package com.abdullah.mp3.cutter.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.Mp3BitrateMode
import com.abdullah.mp3.cutter.model.Mp3EncodingSpecs
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.SampleRateOption
import com.abdullah.mp3.cutter.model.VbrQualityOption
import com.abdullah.mp3.cutter.model.formatDuration
import com.abdullah.mp3.cutter.model.formatFileSize
import com.abdullah.mp3.cutter.ui.ConverterUiState
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.EmptyAudioPickerCard
import com.abdullah.mp3.cutter.ui.components.SelectedTrackHeader
import com.abdullah.mp3.cutter.ui.theme.MonoLabelSmall
import com.abdullah.mp3.cutter.ui.theme.MonoTimestampStyle
import com.abdullah.mp3.cutter.ui.theme.StudioMint
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConverterScreen(
    state: ConverterUiState,
    playerState: PlayerState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadConverterTrack(uri)
    }
    val launchPicker = {
        picker.launch(arrayOf("audio/*", "application/ogg", "application/octet-stream"))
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
                    text = "Audio Format Converter",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Convert OGG, OPUS, M4A, AAC, FLAC, WMA, WAV, AMR, WV and more to MP3 (ABR, VBR, CBR) or studio formats.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    color = StudioMint.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = NativeAudioBridge.converterEngineSummary(),
                        style = MonoLabelSmall,
                        color = StudioMint,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            val track = state.track
            if (track == null) {
                item {
                    EmptyAudioPickerCard(
                        title = "Select Audio to Convert",
                        subtitle = "Supports OGG, OPUS, M4A, AAC, FLAC, WMA, WAV, AMR, WV, MP3 & more",
                        buttonLabel = "Choose Audio File",
                        accentColor = StudioMint,
                        isLoading = state.isLoadingTrack,
                        testTag = "converter_pick_audio_btn",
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
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Source Stream Telemetry", style = MaterialTheme.typography.titleSmall)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                TelemetryBadge("FORMAT", track.extension.uppercase())
                                TelemetryBadge("DURATION", formatDuration(track.durationMs))
                                TelemetryBadge("RATE", "${track.sampleRate / 1000.0} kHz")
                                TelemetryBadge("SIZE", formatFileSize(track.sizeBytes))
                            }
                        }
                    }
                }

                item {
                    Text("Target Format", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutputFormat.converterTargets().forEach { fmt ->
                            val supported = viewModel.encoderAvailability[fmt] == true
                            val isSelected = state.targetFormat == fmt
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(
                                                2.dp,
                                                StudioMint,
                                                RoundedCornerShape(18.dp)
                                            )
                                        } else Modifier
                                    )
                                    .clickable(enabled = supported) {
                                        viewModel.setConverterTargetFormat(fmt)
                                    }
                                    .testTag("converter_format_${fmt.extension}"),
                                color = if (isSelected) {
                                    StudioMint.copy(alpha = 0.12f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = fmt.displayName,
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Surface(
                                                color = StudioMint.copy(alpha = 0.18f),
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = if (supported) fmt.badge else "API ${fmt.minApiLevel}+",
                                                    style = MonoLabelSmall,
                                                    color = StudioMint,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = fmt.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "Selected",
                                            tint = StudioMint
                                        )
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
                            Text("Quality, Sample Rate & Filename", style = MaterialTheme.typography.titleMedium)

                            if (state.targetFormat == OutputFormat.MP3) {
                                Text("MP3 Bitrate Mode", style = MaterialTheme.typography.labelMedium)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Mp3BitrateMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = state.mp3BitrateMode == mode,
                                            onClick = { viewModel.setConverterMp3BitrateMode(mode) },
                                            label = { Text(mode.label) },
                                            modifier = Modifier.testTag("converter_mode_${mode.name.lowercase()}")
                                        )
                                    }
                                }
                                Text(
                                    text = state.mp3BitrateMode.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                when (state.mp3BitrateMode) {
                                    Mp3BitrateMode.ABR -> {
                                        val abrRange = Mp3EncodingSpecs.validAbrRangeForSampleRate(state.sampleRate.hz)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Target ABR Bitrate", style = MaterialTheme.typography.labelMedium)
                                            Text(
                                                text = "${state.mp3BitrateKbps} kbps",
                                                style = MonoTimestampStyle,
                                                color = StudioMint
                                            )
                                        }
                                        Slider(
                                            value = state.mp3BitrateKbps.coerceIn(abrRange).toFloat(),
                                            onValueChange = { viewModel.setConverterMp3BitrateKbps(it.roundToInt()) },
                                            valueRange = abrRange.first.toFloat()..abrRange.last.toFloat()
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Mp3EncodingSpecs.abrPresetsKbps.filter { it in abrRange }.forEach { kbps ->
                                                FilterChip(
                                                    selected = state.mp3BitrateKbps == kbps,
                                                    onClick = { viewModel.setConverterMp3BitrateKbps(kbps) },
                                                    label = { Text("${kbps}k") }
                                                )
                                            }
                                        }
                                    }
                                    Mp3BitrateMode.VBR -> {
                                        Text("VBR Quality Preset (LAME V0–V9)", style = MaterialTheme.typography.labelMedium)
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            VbrQualityOption.entries.forEach { preset ->
                                                FilterChip(
                                                    selected = state.vbrQuality == preset,
                                                    onClick = { viewModel.setConverterVbrQuality(preset) },
                                                    label = { Text(preset.label) }
                                                )
                                            }
                                        }
                                        Text(
                                            text = "Range: ${state.vbrQuality.rangeNote}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = StudioMint
                                        )
                                    }
                                    Mp3BitrateMode.CBR -> {
                                        val validCbr = Mp3EncodingSpecs.validCbrBitratesForSampleRate(state.sampleRate.hz)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("CBR Constant Bitrate", style = MaterialTheme.typography.labelMedium)
                                            Text(
                                                text = "${state.mp3BitrateKbps} kbps",
                                                style = MonoTimestampStyle,
                                                color = StudioMint
                                            )
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            validCbr.forEach { kbps ->
                                                FilterChip(
                                                    selected = state.mp3BitrateKbps == kbps,
                                                    onClick = { viewModel.setConverterMp3BitrateKbps(kbps) },
                                                    label = { Text("${kbps}k") }
                                                )
                                            }
                                        }
                                        Text(
                                            text = if (state.sampleRate.hz in 1..31_999) {
                                                "MPEG-2/2.5 (${state.sampleRate.label}) supports 8–160 kbps CBR."
                                            } else {
                                                "MPEG-1 (32/44.1/48 kHz) supports 32–320 kbps CBR. Choose <=24 kHz for 8–24 kbps."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            } else if (state.targetFormat.supportsBitrate) {
                                Text("Target Bitrate", style = MaterialTheme.typography.labelMedium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BitrateOption.entries.forEach { br ->
                                        FilterChip(
                                            selected = state.bitrate == br,
                                            onClick = { viewModel.setConverterBitrate(br) },
                                            label = { Text(br.label) }
                                        )
                                    }
                                }
                            }

                            Text("Sample Rate", style = MaterialTheme.typography.labelMedium)
                            val sampleRates = if (state.targetFormat == OutputFormat.MP3) {
                                SampleRateOption.entries
                            } else {
                                listOf(
                                    SampleRateOption.AUTO,
                                    SampleRateOption.HZ_22050,
                                    SampleRateOption.HZ_32000,
                                    SampleRateOption.HZ_44100,
                                    SampleRateOption.HZ_48000
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                sampleRates.forEach { sr ->
                                    FilterChip(
                                        selected = state.sampleRate == sr,
                                        onClick = { viewModel.setConverterSampleRate(sr) },
                                        label = { Text(sr.label) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = state.outputName,
                                onValueChange = viewModel::setConverterOutputName,
                                label = { Text("Output File Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("converter_filename_input")
                            )

                            Spacer(Modifier.height(4.dp))

                            Button(
                                onClick = viewModel::exportConvert,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("converter_export_btn")
                            ) {
                                Icon(Icons.Rounded.SwapHoriz, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Convert to ${state.targetFormat.displayName}")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryBadge(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(label, style = MonoLabelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MonoTimestampStyle, color = StudioMint)
    }
}
