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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abdullah.mp3.cutter.audio.PlayerState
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
    val encoderAvailability by viewModel.encoderAvailability.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadConverterTrack(uri)
    }
    val launchPicker = {
        picker.launch(arrayOf("*/*"))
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
                    text = "Format Converter",
                    style = MaterialTheme.typography.headlineSmall
                )
            }

            val track = state.track
            if (track == null) {
                item {
                    EmptyAudioPickerCard(
                        title = "Select Audio to Convert",
                        subtitle = "Supports MP3, M4A, M4B, M4C, M4D, FLAC, OGG, OPUS, WMA, AMRNB, AMRWB, WAV & more",
                        buttonLabel = "Choose File",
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
                        onChangeFile = launchPicker,
                        showPlayButton = true
                    )
                }

                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TelemetryBadge("FORMAT", track.extension.uppercase())
                            TelemetryBadge("LENGTH", formatDuration(track.durationMs))
                            TelemetryBadge("RATE", "${track.sampleRate / 1000.0} kHz")
                            TelemetryBadge("SIZE", formatFileSize(track.sizeBytes))
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Target Format", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${OutputFormat.converterTargets().size} formats (FFmpeg 6.1.0)",
                            style = MonoLabelSmall,
                            color = StudioMint
                        )
                    }
                    Spacer(Modifier.height(8.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutputFormat.converterTargets().forEach { fmt ->
                            val supported = encoderAvailability[fmt] == true
                            val isSelected = state.targetFormat == fmt
                            Surface(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(14.dp))
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(
                                                2.dp,
                                                StudioMint,
                                                RoundedCornerShape(14.dp)
                                            )
                                        } else {
                                            Modifier.border(
                                                1.dp,
                                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                                RoundedCornerShape(14.dp)
                                            )
                                        }
                                    )
                                    .clickable(enabled = supported) {
                                        viewModel.setConverterTargetFormat(fmt)
                                    }
                                    .testTag("converter_format_${fmt.name.lowercase()}"),
                                color = when {
                                    isSelected -> StudioMint.copy(alpha = 0.16f)
                                    supported -> MaterialTheme.colorScheme.surfaceContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f)
                                },
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = fmt.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (supported) {
                                            if (isSelected) StudioMint else MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                        }
                                    )
                                    Surface(
                                        color = StudioMint.copy(alpha = if (supported) 0.16f else 0.08f),
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = if (supported) ".${fmt.extension}" else "FFMPEG",
                                            style = MonoLabelSmall,
                                            color = if (supported) StudioMint else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "Selected",
                                            tint = StudioMint,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    val selectedFmt = state.targetFormat
                    val selectedSupported = encoderAvailability[selectedFmt] == true
                    Surface(
                        color = StudioMint.copy(alpha = 0.10f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, StudioMint.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${selectedFmt.displayName} (.${selectedFmt.extension})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = StudioMint
                                )
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = StudioMint.copy(alpha = 0.20f),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = if (selectedSupported) selectedFmt.badge else "FFMPEG NDK",
                                        style = MonoLabelSmall,
                                        color = StudioMint,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = selectedFmt.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
                                        OutlinedTextField(
                                            value = state.bitrateInputText,
                                            onValueChange = viewModel::setConverterBitrateText,
                                            label = { Text("Custom ABR Bitrate (${abrRange.first}–${abrRange.last} kbps)") },
                                            suffix = { Text("kbps") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            supportingText = {
                                                Text("Type any bitrate between ${abrRange.first} and ${abrRange.last} kbps or pick a preset below.")
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("converter_bitrate_input")
                                        )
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
                                        OutlinedTextField(
                                            value = state.bitrateInputText,
                                            onValueChange = viewModel::setConverterBitrateText,
                                            label = { Text("Custom CBR Bitrate (${validCbr.first()}–${validCbr.last()} kbps)") },
                                            suffix = { Text("kbps") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            supportingText = {
                                                Text("Nearest valid MP3 CBR frame rate (${state.mp3BitrateKbps} kbps) will be applied.")
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("converter_bitrate_input")
                                        )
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
                                val range = state.targetFormat.bitrateRangeKbps
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Target Bitrate", style = MaterialTheme.typography.labelMedium)
                                    Text(
                                        text = "${state.customBitrateKbps} kbps",
                                        style = MonoTimestampStyle,
                                        color = StudioMint
                                    )
                                }
                                OutlinedTextField(
                                    value = state.bitrateInputText,
                                    onValueChange = viewModel::setConverterBitrateText,
                                    label = { Text("Enter Bitrate (${range.first}–${range.last} kbps)") },
                                    suffix = { Text("kbps") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    supportingText = {
                                        val note = when (state.targetFormat) {
                                            OutputFormat.AMRNB -> "AMR-NB snaps to standard speech rates (4.75–12.2 kbps)."
                                            OutputFormat.AMRWB -> "AMR-WB snaps to HD voice rates (6.6–23.85 kbps)."
                                            else -> "Valid range for ${state.targetFormat.displayName}: ${range.first}–${range.last} kbps."
                                        }
                                        Text(note)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("converter_bitrate_input")
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    state.targetFormat.presetBitratesKbps.forEach { kbps ->
                                        FilterChip(
                                            selected = state.customBitrateKbps == kbps,
                                            onClick = { viewModel.setConverterCustomBitrateKbps(kbps) },
                                            label = { Text("${kbps}k") }
                                        )
                                    }
                                }
                            } else {
                                Surface(
                                    color = StudioMint.copy(alpha = 0.12f),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "${state.targetFormat.displayName} is lossless — preserves full audio fidelity without bitrate compression.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StudioMint,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }

                            Text("Sample Rate", style = MaterialTheme.typography.labelMedium)
                            when (state.targetFormat) {
                                OutputFormat.AMRNB -> {
                                    Text(
                                        text = "Fixed at 8 kHz mono (AMR-NB voice standard).",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StudioMint
                                    )
                                }
                                OutputFormat.AMRWB -> {
                                    Text(
                                        text = "Fixed at 16 kHz mono (AMR-WB HD voice standard).",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StudioMint
                                    )
                                }
                                OutputFormat.OPUS,
                                OutputFormat.OGG_OPUS,
                                OutputFormat.WEBM -> {
                                    Text(
                                        text = "Opus natively encodes at 48 kHz for best clarity.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StudioMint
                                    )
                                }
                                else -> {
                                    val sampleRates = when (state.targetFormat) {
                                        OutputFormat.MP3 -> SampleRateOption.entries
                                        OutputFormat.AC3,
                                        OutputFormat.EAC3,
                                        OutputFormat.MP2,
                                        OutputFormat.OGG_VORBIS -> listOf(
                                            SampleRateOption.AUTO,
                                            SampleRateOption.HZ_32000,
                                            SampleRateOption.HZ_44100,
                                            SampleRateOption.HZ_48000
                                        )
                                        else -> listOf(
                                            SampleRateOption.AUTO,
                                            SampleRateOption.HZ_16000,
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
