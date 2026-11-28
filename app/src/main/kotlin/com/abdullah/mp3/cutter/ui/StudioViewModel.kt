package com.abdullah.mp3.cutter.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.abdullah.mp3.cutter.audio.AudioCodecEngine
import com.abdullah.mp3.cutter.audio.AudioPreviewPlayer
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.data.ExportsRepository
import com.abdullah.mp3.cutter.model.AudioTrackInfo
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.ExportedAudio
import com.abdullah.mp3.cutter.model.Mp3BitrateMode
import com.abdullah.mp3.cutter.model.Mp3EncodingSpecs
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.ProcessingState
import com.abdullah.mp3.cutter.model.SampleRateOption
import com.abdullah.mp3.cutter.model.SplitMode
import com.abdullah.mp3.cutter.model.VbrQualityOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class CutterUiState(
    val track: AudioTrackInfo? = null,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val outputFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val volumeGain: Float = 1.0f,
    val outputName: String = "",
    val isLoadingTrack: Boolean = false
)

data class MergerUiState(
    val tracks: List<AudioTrackInfo> = emptyList(),
    val crossfadeMs: Long = 0L,
    val outputFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val outputName: String = "merged_mix",
    val isLoadingTracks: Boolean = false
)

data class SplitterUiState(
    val track: AudioTrackInfo? = null,
    val mode: SplitMode = SplitMode.EQUAL_PARTS,
    val equalParts: Int = 3,
    val fixedIntervalSec: Int = 30,
    val customMarkersMs: List<Long> = emptyList(),
    val outputFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val outputPrefix: String = "",
    val isLoadingTrack: Boolean = false
) {
    fun computeRanges(): List<Pair<Long, Long>> =
        com.abdullah.mp3.cutter.model.computeSplitRanges(
            durationMs = track?.durationMs ?: 0L,
            mode = mode,
            equalParts = equalParts,
            fixedIntervalSec = fixedIntervalSec,
            customMarkersMs = customMarkersMs
        )
}

data class ConverterUiState(
    val track: AudioTrackInfo? = null,
    val targetFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val mp3BitrateMode: Mp3BitrateMode = Mp3BitrateMode.ABR,
    val mp3BitrateKbps: Int = 192,
    val vbrQuality: VbrQualityOption = VbrQualityOption.V2,
    val sampleRate: SampleRateOption = SampleRateOption.HZ_44100,
    val outputName: String = "",
    val isLoadingTrack: Boolean = false
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val repository = ExportsRepository(appContext)
    private val player = AudioPreviewPlayer(viewModelScope)

    val playerState: StateFlow<PlayerState> = player.state

    private val _cutter = MutableStateFlow(CutterUiState())
    val cutter: StateFlow<CutterUiState> = _cutter.asStateFlow()

    private val _merger = MutableStateFlow(MergerUiState())
    val merger: StateFlow<MergerUiState> = _merger.asStateFlow()

    private val _splitter = MutableStateFlow(SplitterUiState())
    val splitter: StateFlow<SplitterUiState> = _splitter.asStateFlow()

    private val _converter = MutableStateFlow(ConverterUiState())
    val converter: StateFlow<ConverterUiState> = _converter.asStateFlow()

    private val _exports = MutableStateFlow<List<ExportedAudio>>(emptyList())
    val exports: StateFlow<List<ExportedAudio>> = _exports.asStateFlow()

    private val _processing = MutableStateFlow<ProcessingState>(ProcessingState.Idle)
    val processing: StateFlow<ProcessingState> = _processing.asStateFlow()

    val encoderAvailability: Map<OutputFormat, Boolean> = OutputFormat.entries.associateWith {
        AudioCodecEngine.isEncoderAvailable(it)
    }

    init {
        refreshExports()
    }

    fun refreshExports() {
        viewModelScope.launch {
            _exports.value = repository.loadAll()
        }
    }

    fun dismissProcessingState() {
        _processing.value = ProcessingState.Idle
    }

    // --- Cutter Actions ---
    fun loadCutterTrack(uri: Uri) {
        viewModelScope.launch {
            _cutter.update { it.copy(isLoadingTrack = true) }
            runCatching {
                AudioCodecEngine.inspectTrack(appContext, uri)
            }.onSuccess { info ->
                val base = info.displayName.substringBeforeLast('.') + "_cut"
                val defaultFmt = if (info.isMp3) OutputFormat.MP3 else OutputFormat.M4A_AAC
                _cutter.value = CutterUiState(
                    track = info,
                    startMs = 0L,
                    endMs = info.durationMs,
                    outputFormat = defaultFmt,
                    outputName = base,
                    isLoadingTrack = false
                )
            }.onFailure { err ->
                _cutter.update { it.copy(isLoadingTrack = false) }
                _processing.value = ProcessingState.Error(err.message ?: "Unable to read audio file.")
            }
        }
    }

    fun updateCutterRange(startMs: Long, endMs: Long) {
        val dur = _cutter.value.track?.durationMs ?: return
        val clampedStart = startMs.coerceIn(0L, maxOf(0L, dur - 200L))
        val clampedEnd = endMs.coerceIn(clampedStart + 200L, dur)
        _cutter.update { it.copy(startMs = clampedStart, endMs = clampedEnd) }
    }

    fun nudgeCutterStart(deltaMs: Long) {
        val state = _cutter.value
        val dur = state.track?.durationMs ?: return
        val newStart = (state.startMs + deltaMs).coerceIn(0L, maxOf(0L, state.endMs - 200L))
        _cutter.update { it.copy(startMs = newStart.coerceAtMost(dur)) }
    }

    fun nudgeCutterEnd(deltaMs: Long) {
        val state = _cutter.value
        val dur = state.track?.durationMs ?: return
        val newEnd = (state.endMs + deltaMs).coerceIn(minOf(dur, state.startMs + 200L), dur)
        _cutter.update { it.copy(endMs = newEnd) }
    }

    fun setCutterFormat(format: OutputFormat) {
        _cutter.update { it.copy(outputFormat = format) }
    }

    fun setCutterBitrate(bitrate: BitrateOption) {
        _cutter.update { it.copy(bitrate = bitrate) }
    }

    fun setCutterFadeIn(ms: Long) {
        _cutter.update { it.copy(fadeInMs = ms) }
    }

    fun setCutterFadeOut(ms: Long) {
        _cutter.update { it.copy(fadeOutMs = ms) }
    }

    fun setCutterGain(gain: Float) {
        _cutter.update { it.copy(volumeGain = gain.coerceIn(0.5f, 2.0f)) }
    }

    fun setCutterOutputName(name: String) {
        _cutter.update { it.copy(outputName = name) }
    }

    fun previewCutterSelection() {
        val state = _cutter.value
        val track = state.track ?: return
        player.playUri(
            context = appContext,
            sourceId = "cutter_${track.id}",
            title = track.displayName,
            uri = track.uri,
            startMs = state.startMs,
            endMs = state.endMs
        )
    }

    fun exportCut() {
        val state = _cutter.value
        val track = state.track ?: return
        player.stop()
        viewModelScope.launch {
            _processing.value = ProcessingState.Running(0f, "Preparing audio cutter...")
            runCatching {
                AudioCodecEngine.cutAudio(
                    context = appContext,
                    track = track,
                    startMs = state.startMs,
                    endMs = state.endMs,
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    fadeInMs = state.fadeInMs,
                    fadeOutMs = state.fadeOutMs,
                    volumeGain = state.volumeGain,
                    outputBaseName = state.outputName.ifBlank { "cut_audio" }
                ) { p, stage ->
                    _processing.value = ProcessingState.Running(p, stage)
                }
            }.onSuccess { exported ->
                _exports.value = repository.addExports(listOf(exported))
                _processing.value = ProcessingState.Success(
                    outputs = listOf(exported),
                    summary = "Trimmed clip saved as ${exported.fileName}"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Failed to cut audio.")
            }
        }
    }

    // --- Merger Actions ---
    fun addMergerTracks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _merger.update { it.copy(isLoadingTracks = true) }
            val loaded = mutableListOf<AudioTrackInfo>()
            for (uri in uris) {
                runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                    .onSuccess { loaded += it }
            }
            _merger.update { cur ->
                val mergedList = cur.tracks + loaded
                val defaultFmt = if (mergedList.isNotEmpty() && mergedList.all { it.isMp3 } && cur.crossfadeMs == 0L) {
                    OutputFormat.MP3
                } else {
                    OutputFormat.M4A_AAC
                }
                cur.copy(
                    tracks = mergedList,
                    outputFormat = defaultFmt,
                    isLoadingTracks = false
                )
            }
        }
    }

    fun moveMergerTrack(index: Int, direction: Int) {
        _merger.update { cur ->
            val list = cur.tracks.toMutableList()
            val target = index + direction
            if (index in list.indices && target in list.indices) {
                val item = list.removeAt(index)
                list.add(target, item)
            }
            cur.copy(tracks = list)
        }
    }

    fun removeMergerTrack(id: String) {
        _merger.update { cur -> cur.copy(tracks = cur.tracks.filterNot { it.id == id }) }
    }

    fun setMergerCrossfade(ms: Long) {
        _merger.update { cur ->
            val fmt = if (ms > 0L && cur.outputFormat == OutputFormat.MP3) OutputFormat.M4A_AAC else cur.outputFormat
            cur.copy(crossfadeMs = ms, outputFormat = fmt)
        }
    }

    fun setMergerFormat(format: OutputFormat) {
        _merger.update { it.copy(outputFormat = format) }
    }

    fun setMergerBitrate(bitrate: BitrateOption) {
        _merger.update { it.copy(bitrate = bitrate) }
    }

    fun setMergerOutputName(name: String) {
        _merger.update { it.copy(outputName = name) }
    }

    fun exportMerge() {
        val state = _merger.value
        if (state.tracks.size < 2) return
        player.stop()
        viewModelScope.launch {
            _processing.value = ProcessingState.Running(0f, "Initializing track merger...")
            runCatching {
                AudioCodecEngine.mergeAudio(
                    context = appContext,
                    tracks = state.tracks,
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    crossfadeMs = state.crossfadeMs,
                    outputBaseName = state.outputName.ifBlank { "merged_audio" }
                ) { p, stage ->
                    _processing.value = ProcessingState.Running(p, stage)
                }
            }.onSuccess { exported ->
                _exports.value = repository.addExports(listOf(exported))
                _processing.value = ProcessingState.Success(
                    outputs = listOf(exported),
                    summary = "Merged ${state.tracks.size} tracks into ${exported.fileName}"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Failed to merge tracks.")
            }
        }
    }

    // --- Splitter Actions ---
    fun loadSplitterTrack(uri: Uri) {
        viewModelScope.launch {
            _splitter.update { it.copy(isLoadingTrack = true) }
            runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                .onSuccess { info ->
                    val prefix = info.displayName.substringBeforeLast('.')
                    val defaultFmt = if (info.isMp3) OutputFormat.MP3 else OutputFormat.M4A_AAC
                    _splitter.value = SplitterUiState(
                        track = info,
                        outputFormat = defaultFmt,
                        outputPrefix = prefix,
                        customMarkersMs = listOf(info.durationMs / 2L),
                        isLoadingTrack = false
                    )
                }.onFailure { err ->
                    _splitter.update { it.copy(isLoadingTrack = false) }
                    _processing.value = ProcessingState.Error(err.message ?: "Unable to read audio file.")
                }
        }
    }

    fun setSplitMode(mode: SplitMode) {
        _splitter.update { it.copy(mode = mode) }
    }

    fun setSplitEqualParts(parts: Int) {
        _splitter.update { it.copy(equalParts = parts.coerceIn(2, 12)) }
    }

    fun setSplitFixedInterval(sec: Int) {
        _splitter.update { it.copy(fixedIntervalSec = sec.coerceIn(5, 300)) }
    }

    fun toggleCustomSplitMarker(ms: Long) {
        _splitter.update { cur ->
            val dur = cur.track?.durationMs ?: return@update cur
            val safeMs = ms.coerceIn(500L, maxOf(500L, dur - 500L))
            val existing = cur.customMarkersMs.firstOrNull { kotlin.math.abs(it - safeMs) < 1200L }
            val updated = if (existing != null) {
                cur.customMarkersMs - existing
            } else {
                (cur.customMarkersMs + safeMs).sorted()
            }
            cur.copy(customMarkersMs = updated)
        }
    }

    fun setSplitterFormat(format: OutputFormat) {
        _splitter.update { it.copy(outputFormat = format) }
    }

    fun setSplitterPrefix(prefix: String) {
        _splitter.update { it.copy(outputPrefix = prefix) }
    }

    fun exportSplit() {
        val state = _splitter.value
        val track = state.track ?: return
        val ranges = state.computeRanges()
        if (ranges.isEmpty()) return
        player.stop()
        viewModelScope.launch {
            _processing.value = ProcessingState.Running(0f, "Preparing audio splitter...")
            runCatching {
                AudioCodecEngine.splitAudio(
                    context = appContext,
                    track = track,
                    rangesMs = ranges,
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    outputPrefix = state.outputPrefix.ifBlank { "split_clip" }
                ) { p, stage ->
                    _processing.value = ProcessingState.Running(p, stage)
                }
            }.onSuccess { outputs ->
                _exports.value = repository.addExports(outputs)
                _processing.value = ProcessingState.Success(
                    outputs = outputs,
                    summary = "Exported ${outputs.size} split clips"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Failed to split audio.")
            }
        }
    }

    // --- Converter Actions ---
    fun loadConverterTrack(uri: Uri) {
        viewModelScope.launch {
            _converter.update { it.copy(isLoadingTrack = true) }
            runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                .onSuccess { info ->
                    val base = info.displayName.substringBeforeLast('.') + "_converted"
                    _converter.value = ConverterUiState(
                        track = info,
                        targetFormat = OutputFormat.MP3,
                        outputName = base,
                        isLoadingTrack = false
                    )
                }.onFailure { err ->
                    _converter.update { it.copy(isLoadingTrack = false) }
                    _processing.value = ProcessingState.Error(err.message ?: "Unable to read audio file.")
                }
        }
    }

    fun setConverterTargetFormat(format: OutputFormat) {
        _converter.update { it.copy(targetFormat = format) }
    }

    fun setConverterBitrate(bitrate: BitrateOption) {
        _converter.update { it.copy(bitrate = bitrate) }
    }

    fun setConverterMp3BitrateMode(mode: Mp3BitrateMode) {
        _converter.update { cur ->
            val adjustedKbps = when (mode) {
                Mp3BitrateMode.CBR -> {
                    val valid = Mp3EncodingSpecs.validCbrBitratesForSampleRate(cur.sampleRate.hz)
                    valid.minByOrNull { kotlin.math.abs(it - cur.mp3BitrateKbps) } ?: 192
                }
                Mp3BitrateMode.ABR -> {
                    cur.mp3BitrateKbps.coerceIn(Mp3EncodingSpecs.validAbrRangeForSampleRate(cur.sampleRate.hz))
                }
                Mp3BitrateMode.VBR -> cur.mp3BitrateKbps
            }
            cur.copy(mp3BitrateMode = mode, mp3BitrateKbps = adjustedKbps)
        }
    }

    fun setConverterMp3BitrateKbps(kbps: Int) {
        _converter.update { cur ->
            val clamped = when (cur.mp3BitrateMode) {
                Mp3BitrateMode.CBR -> {
                    val valid = Mp3EncodingSpecs.validCbrBitratesForSampleRate(cur.sampleRate.hz)
                    valid.minByOrNull { kotlin.math.abs(it - kbps) } ?: kbps.coerceIn(8, 320)
                }
                Mp3BitrateMode.ABR -> {
                    kbps.coerceIn(Mp3EncodingSpecs.validAbrRangeForSampleRate(cur.sampleRate.hz))
                }
                Mp3BitrateMode.VBR -> kbps.coerceIn(16, 320)
            }
            cur.copy(mp3BitrateKbps = clamped)
        }
    }

    fun setConverterVbrQuality(quality: VbrQualityOption) {
        _converter.update { it.copy(vbrQuality = quality) }
    }

    fun setConverterSampleRate(rate: SampleRateOption) {
        _converter.update { cur ->
            val adjustedKbps = when {
                cur.targetFormat != OutputFormat.MP3 -> cur.mp3BitrateKbps
                cur.mp3BitrateMode == Mp3BitrateMode.CBR -> {
                    val valid = Mp3EncodingSpecs.validCbrBitratesForSampleRate(rate.hz)
                    valid.minByOrNull { kotlin.math.abs(it - cur.mp3BitrateKbps) } ?: 192
                }
                cur.mp3BitrateMode == Mp3BitrateMode.ABR -> {
                    cur.mp3BitrateKbps.coerceIn(Mp3EncodingSpecs.validAbrRangeForSampleRate(rate.hz))
                }
                else -> cur.mp3BitrateKbps
            }
            cur.copy(sampleRate = rate, mp3BitrateKbps = adjustedKbps)
        }
    }

    fun setConverterOutputName(name: String) {
        _converter.update { it.copy(outputName = name) }
    }

    fun exportConvert() {
        val state = _converter.value
        val track = state.track ?: return
        player.stop()
        viewModelScope.launch {
            _processing.value = ProcessingState.Running(0f, "Initializing format converter...")
            runCatching {
                val targetBitrateBps = if (state.targetFormat == OutputFormat.MP3) {
                    state.mp3BitrateKbps * 1000
                } else {
                    state.bitrate.bps
                }
                AudioCodecEngine.convertAudio(
                    context = appContext,
                    track = track,
                    targetFormat = state.targetFormat,
                    bitrateBps = targetBitrateBps,
                    sampleRateHz = state.sampleRate.hz,
                    outputBaseName = state.outputName.ifBlank { "converted_audio" },
                    bitrateMode = state.mp3BitrateMode,
                    vbrQuality = state.vbrQuality
                ) { p, stage ->
                    _processing.value = ProcessingState.Running(p, stage)
                }
            }.onSuccess { exported ->
                _exports.value = repository.addExports(listOf(exported))
                _processing.value = ProcessingState.Success(
                    outputs = listOf(exported),
                    summary = "Converted to ${exported.formatLabel}: ${exported.fileName}"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Conversion failed.")
            }
        }
    }

    // --- Playback & File Actions ---
    fun toggleTrackPlayback(track: AudioTrackInfo) {
        player.playUri(appContext, track.id, track.displayName, track.uri)
    }

    fun toggleExportPlayback(item: ExportedAudio) {
        val file = File(item.internalFilePath)
        if (!file.exists()) return
        player.playFile(item.id, item.fileName, file)
    }

    fun pauseOrResume() {
        val cur = player.state.value
        if (cur.isPlaying) player.pause() else player.resumeCurrent()
    }

    fun seekPlayback(ms: Long) {
        player.seekTo(ms)
    }

    fun stopPlayback() {
        player.stop()
    }

    fun deleteExport(item: ExportedAudio) {
        if (player.state.value.activeSourceId == item.id) {
            player.stop()
        }
        viewModelScope.launch {
            _exports.value = repository.deleteExport(item)
        }
    }

    fun shareExport(context: Context, item: ExportedAudio) {
        val file = File(item.internalFilePath)
        if (!file.exists()) return
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share ${item.fileName}"))
    }

    fun saveCopyToUri(item: ExportedAudio, destUri: Uri) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val src = File(item.internalFilePath)
                if (!src.exists()) return@withContext
                appContext.contentResolver.openOutputStream(destUri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                }
            }
        }
    }

    override fun onCleared() {
        player.stop()
        super.onCleared()
    }
}
