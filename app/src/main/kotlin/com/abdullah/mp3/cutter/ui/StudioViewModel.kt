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
import com.abdullah.mp3.cutter.audio.NativeAudioBridge
import com.abdullah.mp3.cutter.audio.PlayerState
import com.abdullah.mp3.cutter.data.ExportsRepository
import com.abdullah.mp3.cutter.model.AudioTrackInfo
import com.abdullah.mp3.cutter.model.BitrateOption
import com.abdullah.mp3.cutter.model.ExportedAudio
import com.abdullah.mp3.cutter.model.MixerDurationMode
import com.abdullah.mp3.cutter.model.Mp3BitrateMode
import com.abdullah.mp3.cutter.model.Mp3EncodingSpecs
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.ProcessingState
import com.abdullah.mp3.cutter.model.RecordedSplitSegment
import com.abdullah.mp3.cutter.model.SampleRateOption
import com.abdullah.mp3.cutter.model.VbrQualityOption
import com.abdullah.mp3.cutter.model.computeKeptRangesAfterCuts
import com.abdullah.mp3.cutter.model.formatMinSecWords
import com.abdullah.mp3.cutter.model.mergeCutSegments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

data class CutterUiState(
    val track: AudioTrackInfo? = null,
    val sliderPositionMs: Long = 0L,
    val isCutRecordingArmed: Boolean = false,
    val isCutRecordingActive: Boolean = false,
    val recordedCutStartMs: Long? = null,
    val recordedCutEndMs: Long? = null,
    val cutOutSegments: List<RecordedSplitSegment> = emptyList(),
    val lastCutSummary: String? = null,
    val cutFeedbackMessage: String? = null,
    val outputFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val volumeGain: Float = 1.0f,
    val outputName: String = "",
    val isLoadingTrack: Boolean = false
) {
    fun computeKeptRanges(): List<Pair<Long, Long>> =
        computeKeptRangesAfterCuts(
            durationMs = track?.durationMs ?: 0L,
            cutOutSegments = cutOutSegments
        )

    fun totalKeptDurationMs(): Long = computeKeptRanges().sumOf { (s, e) -> (e - s).coerceAtLeast(0L) }
}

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
    val sliderPositionMs: Long = 0L,
    val isSplitRecordingArmed: Boolean = false,
    val isSplitRecordingActive: Boolean = false,
    val recordedStartMs: Long? = null,
    val recordedEndMs: Long? = null,
    val splitSegment: RecordedSplitSegment? = null,
    val lastCalculatedSummary: String? = null,
    val recordFeedbackMessage: String? = null,
    val outputFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val outputPrefix: String = "",
    val isLoadingTrack: Boolean = false
)

data class ConverterUiState(
    val track: AudioTrackInfo? = null,
    val targetFormat: OutputFormat = OutputFormat.MP3,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val mp3BitrateMode: Mp3BitrateMode = Mp3BitrateMode.ABR,
    val mp3BitrateKbps: Int = 192,
    val customBitrateKbps: Int = 192,
    val bitrateInputText: String = "192",
    val vbrQuality: VbrQualityOption = VbrQualityOption.V2,
    val sampleRate: SampleRateOption = SampleRateOption.HZ_44100,
    val outputName: String = "",
    val isLoadingTrack: Boolean = false
)

data class MixerUiState(
    val voiceTrack: AudioTrackInfo? = null,
    val musicTrack: AudioTrackInfo? = null,
    val voiceVolume: Float = 1.0f,
    val musicVolume: Float = 0.35f,
    val voiceDelayMs: Long = 0L,
    val musicOffsetMs: Long = 0L,
    val loopMusic: Boolean = true,
    val durationMode: MixerDurationMode = MixerDurationMode.MATCH_VOICE,
    val autoDuck: Boolean = true,
    val musicFadeInMs: Long = 1000L,
    val musicFadeOutMs: Long = 2000L,
    val outputFormat: OutputFormat = if (NativeAudioBridge.isConverterFfmpegReady) OutputFormat.MP3 else OutputFormat.M4A_AAC,
    val bitrate: BitrateOption = BitrateOption.KBPS_192,
    val outputName: String = "mixed_audio",
    val isLoadingVoice: Boolean = false,
    val isLoadingMusic: Boolean = false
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

    private val _mixer = MutableStateFlow(MixerUiState())
    val mixer: StateFlow<MixerUiState> = _mixer.asStateFlow()

    private val _exports = MutableStateFlow<List<ExportedAudio>>(emptyList())
    val exports: StateFlow<List<ExportedAudio>> = _exports.asStateFlow()

    private val _processing = MutableStateFlow<ProcessingState>(ProcessingState.Idle)
    val processing: StateFlow<ProcessingState> = _processing.asStateFlow()

    private val _encoderAvailability = MutableStateFlow(
        OutputFormat.entries.associateWith {
            it == OutputFormat.MP3 || it == OutputFormat.WAV_PCM || it == OutputFormat.M4A_AAC
        }
    )
    val encoderAvailability: StateFlow<Map<OutputFormat, Boolean>> = _encoderAvailability.asStateFlow()

    private var wasSplitterPlaying = false
    private var wasCutterPlaying = false

    private var lastProgressPct: Int = -1
    private var lastProgressStage: String = ""
    private var lastProgressTimeMs: Long = 0L
    private val progressThrottleLock = Any()

    init {
        refreshExports()
        viewModelScope.launch(Dispatchers.Default) {
            _encoderAvailability.value = AudioCodecEngine.getEncoderAvailabilityMap()
        }
        viewModelScope.launch {
            player.state.collect { pState ->
                // Splitter live slider sync
                val sCur = _splitter.value
                val sTrack = sCur.track
                val splitterSourceId = sTrack?.let { "splitter_${it.id}" }
                if (sTrack != null && pState.activeSourceId == splitterSourceId) {
                    if (pState.isPlaying) {
                        wasSplitterPlaying = true
                        _splitter.update {
                            if (it.track?.id == sTrack.id) {
                                it.copy(sliderPositionMs = pState.positionMs.coerceIn(0L, sTrack.durationMs))
                            } else {
                                it
                            }
                        }
                    } else if (wasSplitterPlaying) {
                        wasSplitterPlaying = false
                        val pos = if (pState.positionMs == 0L && sCur.sliderPositionMs > 1000L) {
                            sTrack.durationMs
                        } else {
                            pState.positionMs.coerceIn(0L, sTrack.durationMs)
                        }
                        _splitter.update {
                            if (it.track?.id == sTrack.id) {
                                it.copy(
                                    sliderPositionMs = pos,
                                    recordedEndMs = if (it.isSplitRecordingActive) pos else it.recordedEndMs,
                                    isSplitRecordingActive = false
                                )
                            } else {
                                it
                            }
                        }
                    }
                } else {
                    wasSplitterPlaying = false
                }

                // Cutter live slider sync
                val cCur = _cutter.value
                val cTrack = cCur.track
                val cutterSourceId = cTrack?.let { "cutter_${it.id}" }
                if (cTrack != null && pState.activeSourceId == cutterSourceId) {
                    if (pState.isPlaying) {
                        wasCutterPlaying = true
                        _cutter.update {
                            if (it.track?.id == cTrack.id) {
                                it.copy(sliderPositionMs = pState.positionMs.coerceIn(0L, cTrack.durationMs))
                            } else {
                                it
                            }
                        }
                    } else if (wasCutterPlaying) {
                        wasCutterPlaying = false
                        val pos = if (pState.positionMs == 0L && cCur.sliderPositionMs > 1000L) {
                            cTrack.durationMs
                        } else {
                            pState.positionMs.coerceIn(0L, cTrack.durationMs)
                        }
                        _cutter.update {
                            if (it.track?.id == cTrack.id) {
                                it.copy(
                                    sliderPositionMs = pos,
                                    recordedCutEndMs = if (it.isCutRecordingActive) pos else it.recordedCutEndMs,
                                    isCutRecordingActive = false
                                )
                            } else {
                                it
                            }
                        }
                    }
                } else {
                    wasCutterPlaying = false
                }
            }
        }
    }

    private fun resetProgressThrottle() {
        synchronized(progressThrottleLock) {
            lastProgressPct = -1
            lastProgressStage = ""
            lastProgressTimeMs = 0L
        }
    }

    private fun emitProcessingProgress(progress: Float, stage: String) {
        val clamped = progress.coerceIn(0f, 1f)
        val pct = (clamped * 100f).roundToInt()
        val now = System.currentTimeMillis()
        val shouldEmit = synchronized(progressThrottleLock) {
            val boundary = clamped <= 0f || clamped >= 1f
            val stageChanged = stage != lastProgressStage
            if (!boundary && !stageChanged && (pct == lastProgressPct || now - lastProgressTimeMs < 150L)) {
                false
            } else {
                lastProgressPct = pct
                lastProgressStage = stage
                lastProgressTimeMs = now
                true
            }
        }
        if (shouldEmit) {
            _processing.value = ProcessingState.Running(clamped, stage)
        }
    }

    fun refreshExports() {
        viewModelScope.launch(Dispatchers.IO) {
            _exports.value = repository.loadAll()
        }
    }

    fun dismissProcessingState() {
        _processing.value = ProcessingState.Idle
    }

    // --- Cutter Actions (Record-Based Cutting) ---
    fun loadCutterTrack(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _cutter.update { it.copy(isLoadingTrack = true) }
            runCatching {
                AudioCodecEngine.inspectTrack(appContext, uri)
            }.onSuccess { info ->
                val curPlayerId = player.state.value.activeSourceId
                if (curPlayerId?.startsWith("cutter_") == true) {
                    player.stop()
                }
                val base = info.displayName.substringBeforeLast('.') + "_cut"
                val defaultFmt = if (info.isMp3) OutputFormat.MP3 else OutputFormat.M4A_AAC
                _cutter.value = CutterUiState(
                    track = info,
                    sliderPositionMs = 0L,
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

    fun seekCutterSlider(ms: Long) {
        val cur = _cutter.value
        val track = cur.track ?: return
        val clamped = ms.coerceIn(0L, track.durationMs)
        val cutterSourceId = "cutter_${track.id}"
        if (player.state.value.activeSourceId == cutterSourceId) {
            player.seekTo(clamped)
        }
        val isPlayingCutter = player.state.value.activeSourceId == cutterSourceId && player.state.value.isPlaying
        _cutter.update {
            it.copy(
                sliderPositionMs = clamped,
                recordedCutStartMs = if (it.isCutRecordingArmed && !isPlayingCutter && it.recordedCutEndMs == null) {
                    clamped
                } else {
                    it.recordedCutStartMs
                },
                cutFeedbackMessage = null
            )
        }
    }

    fun toggleRecordOrCalculateCut() {
        val cur = _cutter.value
        val track = cur.track ?: return
        val cutterSourceId = "cutter_${track.id}"
        val pState = player.state.value
        val isPlayingCutter = pState.activeSourceId == cutterSourceId && pState.isPlaying
        val currentPos = if (pState.activeSourceId == cutterSourceId) {
            pState.positionMs.coerceIn(0L, track.durationMs)
        } else {
            cur.sliderPositionMs.coerceIn(0L, track.durationMs)
        }

        val hasPendingRecordedRange = cur.recordedCutStartMs != null && cur.recordedCutEndMs != null
        if (cur.isCutRecordingActive || hasPendingRecordedRange) {
            calculateAndCut()
            return
        }

        _cutter.update {
            it.copy(
                isCutRecordingArmed = true,
                isCutRecordingActive = true,
                recordedCutStartMs = currentPos,
                recordedCutEndMs = null,
                cutFeedbackMessage = null
            )
        }
        if (!isPlayingCutter) {
            player.playUriFrom(
                context = appContext,
                sourceId = cutterSourceId,
                title = track.displayName,
                uri = track.uri,
                positionMs = currentPos
            )
        }
    }

    fun cancelCutRecording() {
        _cutter.update {
            it.copy(
                isCutRecordingArmed = false,
                isCutRecordingActive = false,
                recordedCutStartMs = null,
                recordedCutEndMs = null,
                cutFeedbackMessage = null
            )
        }
    }

    fun toggleCutterPlayback() {
        val cur = _cutter.value
        val track = cur.track ?: return
        val cutterSourceId = "cutter_${track.id}"
        val pState = player.state.value
        val isPlayingCutter = pState.activeSourceId == cutterSourceId && pState.isPlaying

        if (isPlayingCutter) {
            val pausePos = pState.positionMs.coerceIn(0L, track.durationMs)
            wasCutterPlaying = false
            player.pause()
            _cutter.update {
                it.copy(
                    sliderPositionMs = pausePos,
                    recordedCutEndMs = if (it.isCutRecordingArmed || it.isCutRecordingActive) pausePos else it.recordedCutEndMs,
                    isCutRecordingActive = false
                )
            }
        } else {
            val startPos = cur.sliderPositionMs.coerceIn(0L, track.durationMs)
            if (cur.isCutRecordingArmed) {
                _cutter.update {
                    it.copy(
                        isCutRecordingActive = true,
                        recordedCutStartMs = it.recordedCutStartMs ?: startPos,
                        recordedCutEndMs = null,
                        cutFeedbackMessage = null
                    )
                }
            }
            player.playUriFrom(
                context = appContext,
                sourceId = cutterSourceId,
                title = track.displayName,
                uri = track.uri,
                positionMs = startPos
            )
        }
    }

    fun calculateAndCut() {
        val cur = _cutter.value
        val track = cur.track ?: return
        val cutterSourceId = "cutter_${track.id}"
        val pState = player.state.value
        val isPlayingCutter = pState.activeSourceId == cutterSourceId && pState.isPlaying

        val liveEndPos = if (isPlayingCutter) {
            val nowPos = pState.positionMs.coerceIn(0L, track.durationMs)
            wasCutterPlaying = false
            player.pause()
            nowPos
        } else {
            cur.recordedCutEndMs ?: cur.sliderPositionMs.coerceIn(0L, track.durationMs)
        }

        val startCandidate = cur.recordedCutStartMs ?: 0L
        val cutStart = minOf(startCandidate, liveEndPos).coerceIn(0L, track.durationMs)
        val cutEnd = maxOf(startCandidate, liveEndPos).coerceIn(0L, track.durationMs)
        val cutLen = cutEnd - cutStart

        if (cutLen < 400L) {
            _cutter.update {
                it.copy(
                    sliderPositionMs = liveEndPos,
                    isCutRecordingActive = false,
                    cutFeedbackMessage = "Play at least 1 second of the sound you want to cut."
                )
            }
            return
        }

        val candidateMerged = mergeCutSegments(
            segments = cur.cutOutSegments + RecordedSplitSegment(cutStart, cutEnd),
            durationMs = track.durationMs
        )
        val candidateKept = computeKeptRangesAfterCuts(track.durationMs, candidateMerged)
        if (candidateKept.isEmpty()) {
            _cutter.update {
                it.copy(
                    isCutRecordingActive = false,
                    cutFeedbackMessage = "Cannot remove the entire audio track."
                )
            }
            return
        }

        val keptDur = candidateKept.sumOf { (s, e) -> e - s }
        val summary = "Cut ${formatMinSecWords(cutStart)} to ${formatMinSecWords(cutEnd)} • Remaining: ${formatMinSecWords(keptDur)}"

        _cutter.update {
            it.copy(
                sliderPositionMs = cutEnd.coerceIn(0L, track.durationMs),
                isCutRecordingArmed = false,
                isCutRecordingActive = false,
                recordedCutStartMs = null,
                recordedCutEndMs = null,
                cutOutSegments = candidateMerged,
                lastCutSummary = summary,
                cutFeedbackMessage = null
            )
        }
    }

    fun removeCutSegment(index: Int) {
        _cutter.update { cur ->
            val track = cur.track ?: return@update cur
            val next = cur.cutOutSegments.toMutableList()
            if (index in next.indices) {
                next.removeAt(index)
            }
            val merged = mergeCutSegments(next, track.durationMs)
            val keptDur = computeKeptRangesAfterCuts(track.durationMs, merged).sumOf { (s, e) -> e - s }
            cur.copy(
                cutOutSegments = merged,
                lastCutSummary = if (merged.isEmpty()) null else "${merged.size} cut(s) • Remaining: ${formatMinSecWords(keptDur)}",
                cutFeedbackMessage = null
            )
        }
    }

    fun clearAllCuts() {
        _cutter.update {
            it.copy(
                cutOutSegments = emptyList(),
                lastCutSummary = null,
                isCutRecordingArmed = false,
                isCutRecordingActive = false,
                recordedCutStartMs = null,
                recordedCutEndMs = null,
                cutFeedbackMessage = null
            )
        }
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

    fun previewCleanCutterAudio() {
        val state = _cutter.value
        val track = state.track ?: return
        val kept = state.computeKeptRanges()
        if (kept.isEmpty()) return
        val skipRanges = state.cutOutSegments.map { it.startMs to it.endMs }
        val previewSourceId = "cutter_clean_${track.id}"
        player.playUri(
            context = appContext,
            sourceId = previewSourceId,
            title = "${track.displayName} (Clean)",
            uri = track.uri,
            startMs = kept.first().first,
            endMs = kept.last().second,
            skipRanges = skipRanges
        )
    }

    fun exportCut() {
        val state = _cutter.value
        val track = state.track ?: return
        val keepRanges = state.computeKeptRanges()
        if (keepRanges.isEmpty()) return
        player.stop()
        resetProgressThrottle()
        viewModelScope.launch(Dispatchers.IO) {
            emitProcessingProgress(0f, "Cutting selected audio...")
            runCatching {
                AudioCodecEngine.cutKeepingRanges(
                    context = appContext,
                    track = track,
                    keepRangesMs = keepRanges,
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    fadeInMs = state.fadeInMs,
                    fadeOutMs = state.fadeOutMs,
                    volumeGain = state.volumeGain,
                    outputBaseName = state.outputName.ifBlank { "cut_audio" }
                ) { p, stage ->
                    emitProcessingProgress(p, stage)
                }
            }.onSuccess { exported ->
                _exports.value = repository.addExports(listOf(exported))
                _processing.value = ProcessingState.Success(
                    outputs = listOf(exported),
                    summary = "Saved clean audio: ${exported.fileName}"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Failed to cut audio.")
            }
        }
    }

    // --- Merger Actions ---
    fun addMergerTracks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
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
        resetProgressThrottle()
        viewModelScope.launch(Dispatchers.IO) {
            emitProcessingProgress(0f, "Initializing track merger...")
            runCatching {
                AudioCodecEngine.mergeAudio(
                    context = appContext,
                    tracks = state.tracks,
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    crossfadeMs = state.crossfadeMs,
                    outputBaseName = state.outputName.ifBlank { "merged_audio" }
                ) { p, stage ->
                    emitProcessingProgress(p, stage)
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

    // --- Splitter Actions (Single Smart Split Only) ---
    fun loadSplitterTrack(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _splitter.update { it.copy(isLoadingTrack = true) }
            runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                .onSuccess { info ->
                    val curPlayerId = player.state.value.activeSourceId
                    if (curPlayerId?.startsWith("splitter_") == true) {
                        player.stop()
                    }
                    val prefix = info.displayName.substringBeforeLast('.') + "_split"
                    val defaultFmt = if (info.isMp3) OutputFormat.MP3 else OutputFormat.M4A_AAC
                    _splitter.value = SplitterUiState(
                        track = info,
                        outputFormat = defaultFmt,
                        outputPrefix = prefix,
                        sliderPositionMs = 0L,
                        isLoadingTrack = false
                    )
                }.onFailure { err ->
                    _splitter.update { it.copy(isLoadingTrack = false) }
                    _processing.value = ProcessingState.Error(err.message ?: "Unable to read audio file.")
                }
        }
    }

    fun seekSplitterSlider(ms: Long) {
        val cur = _splitter.value
        val track = cur.track ?: return
        val clamped = ms.coerceIn(0L, track.durationMs)
        val splitterSourceId = "splitter_${track.id}"
        if (player.state.value.activeSourceId == splitterSourceId) {
            player.seekTo(clamped)
        }
        val isPlayingSplitter = player.state.value.activeSourceId == splitterSourceId && player.state.value.isPlaying
        _splitter.update {
            it.copy(
                sliderPositionMs = clamped,
                recordedStartMs = if (it.isSplitRecordingArmed && !isPlayingSplitter && it.recordedEndMs == null) {
                    clamped
                } else {
                    it.recordedStartMs
                },
                recordFeedbackMessage = null
            )
        }
    }

    fun toggleRecordSplitTime() {
        val cur = _splitter.value
        val track = cur.track ?: return
        val splitterSourceId = "splitter_${track.id}"
        val pState = player.state.value
        val isPlayingSplitter = pState.activeSourceId == splitterSourceId && pState.isPlaying
        val currentPos = if (pState.activeSourceId == splitterSourceId) {
            pState.positionMs.coerceIn(0L, track.durationMs)
        } else {
            cur.sliderPositionMs.coerceIn(0L, track.durationMs)
        }

        if (!cur.isSplitRecordingArmed && !cur.isSplitRecordingActive) {
            _splitter.update {
                it.copy(
                    isSplitRecordingArmed = true,
                    isSplitRecordingActive = isPlayingSplitter,
                    recordedStartMs = currentPos,
                    recordedEndMs = null,
                    recordFeedbackMessage = null
                )
            }
        } else {
            _splitter.update {
                it.copy(
                    isSplitRecordingArmed = false,
                    isSplitRecordingActive = false,
                    recordedStartMs = null,
                    recordedEndMs = null,
                    recordFeedbackMessage = null
                )
            }
        }
    }

    fun toggleSplitterPlayback() {
        val cur = _splitter.value
        val track = cur.track ?: return
        val splitterSourceId = "splitter_${track.id}"
        val pState = player.state.value
        val isPlayingSplitter = pState.activeSourceId == splitterSourceId && pState.isPlaying

        if (isPlayingSplitter) {
            val pausePos = pState.positionMs.coerceIn(0L, track.durationMs)
            wasSplitterPlaying = false
            player.pause()
            _splitter.update {
                it.copy(
                    sliderPositionMs = pausePos,
                    recordedEndMs = if (it.isSplitRecordingArmed || it.isSplitRecordingActive) pausePos else it.recordedEndMs,
                    isSplitRecordingActive = false
                )
            }
        } else {
            val startPos = cur.sliderPositionMs.coerceIn(0L, track.durationMs)
            if (cur.isSplitRecordingArmed) {
                _splitter.update {
                    it.copy(
                        isSplitRecordingActive = true,
                        recordedStartMs = startPos,
                        recordedEndMs = null,
                        recordFeedbackMessage = null
                    )
                }
            }
            wasSplitterPlaying = true
            player.playUriFrom(
                context = appContext,
                sourceId = splitterSourceId,
                title = track.displayName,
                uri = track.uri,
                positionMs = startPos
            )
        }
    }

    fun calculateSplitTime() {
        val cur = _splitter.value
        val track = cur.track ?: return
        val splitterSourceId = "splitter_${track.id}"
        val pState = player.state.value
        val isPlayingSplitter = pState.activeSourceId == splitterSourceId && pState.isPlaying

        val liveEndPos = if (isPlayingSplitter) {
            val nowPos = pState.positionMs.coerceIn(0L, track.durationMs)
            wasSplitterPlaying = false
            player.pause()
            nowPos
        } else {
            cur.recordedEndMs ?: cur.sliderPositionMs.coerceIn(0L, track.durationMs)
        }

        val startCandidate = cur.recordedStartMs ?: 0L
        val startMs = minOf(startCandidate, liveEndPos).coerceIn(0L, track.durationMs)
        val endMs = maxOf(startCandidate, liveEndPos).coerceIn(0L, track.durationMs)
        val segLength = endMs - startMs

        if (segLength < 500L) {
            _splitter.update {
                it.copy(
                    sliderPositionMs = liveEndPos,
                    isSplitRecordingActive = false,
                    recordFeedbackMessage = "Play at least 1 second before calculating."
                )
            }
            return
        }

        val singleSplit = RecordedSplitSegment(startMs, endMs)
        val summary = "From ${formatMinSecWords(startMs)} to ${formatMinSecWords(endMs)} (${formatMinSecWords(segLength)})"

        _splitter.update {
            it.copy(
                sliderPositionMs = liveEndPos,
                isSplitRecordingArmed = false,
                isSplitRecordingActive = false,
                recordedStartMs = startMs,
                recordedEndMs = endMs,
                splitSegment = singleSplit,
                lastCalculatedSummary = summary,
                recordFeedbackMessage = null
            )
        }
    }

    fun previewSplitterSegment() {
        val state = _splitter.value
        val track = state.track ?: return
        val seg = state.splitSegment ?: return
        player.playUri(
            context = appContext,
            sourceId = "splitter_preview_${track.id}",
            title = "${track.displayName} (Split)",
            uri = track.uri,
            startMs = seg.startMs,
            endMs = seg.endMs
        )
    }

    fun clearCalculatedSplit() {
        _splitter.update {
            it.copy(
                splitSegment = null,
                lastCalculatedSummary = null,
                isSplitRecordingArmed = false,
                isSplitRecordingActive = false,
                recordedStartMs = null,
                recordedEndMs = null,
                recordFeedbackMessage = null
            )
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
        val seg = state.splitSegment ?: return
        player.stop()
        resetProgressThrottle()
        viewModelScope.launch(Dispatchers.IO) {
            emitProcessingProgress(0f, "Saving split clip...")
            runCatching {
                AudioCodecEngine.splitAudio(
                    context = appContext,
                    track = track,
                    rangesMs = listOf(seg.startMs to seg.endMs),
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    outputPrefix = state.outputPrefix.ifBlank { "split_clip" }
                ) { p, stage ->
                    emitProcessingProgress(p, stage)
                }
            }.onSuccess { outputs ->
                _exports.value = repository.addExports(outputs)
                val firstName = outputs.firstOrNull()?.fileName ?: "split clip"
                _processing.value = ProcessingState.Success(
                    outputs = outputs,
                    summary = "Saved split clip: $firstName"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Failed to split audio.")
            }
        }
    }

    // --- Converter Actions ---
    fun loadConverterTrack(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _converter.update { it.copy(isLoadingTrack = true) }
            runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                .onSuccess { info ->
                    val base = info.displayName.substringBeforeLast('.') + "_converted"
                    _converter.value = ConverterUiState(
                        track = info,
                        targetFormat = OutputFormat.MP3,
                        mp3BitrateKbps = 192,
                        customBitrateKbps = 192,
                        bitrateInputText = "192",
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
        _converter.update { cur ->
            val nextCustomBitrate = format.defaultBitrateKbps
            val nextText = if (format == OutputFormat.MP3) {
                cur.mp3BitrateKbps.toString()
            } else {
                nextCustomBitrate.toString()
            }
            val nextSampleRate = when (format) {
                OutputFormat.OPUS,
                OutputFormat.OGG_OPUS,
                OutputFormat.WEBM -> SampleRateOption.HZ_48000
                OutputFormat.AMRNB -> SampleRateOption.HZ_8000
                OutputFormat.AMRWB -> SampleRateOption.HZ_16000
                OutputFormat.AC3,
                OutputFormat.EAC3,
                OutputFormat.MP2,
                OutputFormat.OGG_VORBIS -> if (cur.sampleRate.hz in 1..31_999) {
                    SampleRateOption.HZ_44100
                } else {
                    cur.sampleRate
                }
                else -> if (cur.sampleRate.hz in 1..22_049 && format != OutputFormat.MP3) {
                    SampleRateOption.HZ_44100
                } else {
                    cur.sampleRate
                }
            }
            cur.copy(
                targetFormat = format,
                customBitrateKbps = nextCustomBitrate,
                bitrateInputText = nextText,
                sampleRate = nextSampleRate
            )
        }
    }

    fun setConverterBitrate(bitrate: BitrateOption) {
        val kbps = bitrate.bps / 1000
        _converter.update { cur ->
            val clamped = kbps.coerceIn(cur.targetFormat.bitrateRangeKbps)
            cur.copy(
                bitrate = bitrate,
                customBitrateKbps = clamped,
                bitrateInputText = if (cur.targetFormat == OutputFormat.MP3) cur.bitrateInputText else clamped.toString()
            )
        }
    }

    fun setConverterCustomBitrateKbps(kbps: Int) {
        _converter.update { cur ->
            val clamped = kbps.coerceIn(cur.targetFormat.bitrateRangeKbps)
            cur.copy(
                customBitrateKbps = clamped,
                bitrateInputText = clamped.toString()
            )
        }
    }

    fun setConverterBitrateText(rawText: String) {
        val filtered = rawText.filter { it.isDigit() }.take(3)
        val parsed = filtered.toIntOrNull()
        _converter.update { cur ->
            if (cur.targetFormat == OutputFormat.MP3) {
                val updatedKbps = if (parsed != null) {
                    when (cur.mp3BitrateMode) {
                        Mp3BitrateMode.CBR -> {
                            val valid = Mp3EncodingSpecs.validCbrBitratesForSampleRate(cur.sampleRate.hz)
                            valid.minByOrNull { kotlin.math.abs(it - parsed) } ?: parsed.coerceIn(8, 320)
                        }
                        Mp3BitrateMode.ABR -> {
                            parsed.coerceIn(Mp3EncodingSpecs.validAbrRangeForSampleRate(cur.sampleRate.hz))
                        }
                        Mp3BitrateMode.VBR -> cur.mp3BitrateKbps
                    }
                } else {
                    cur.mp3BitrateKbps
                }
                cur.copy(
                    bitrateInputText = filtered,
                    mp3BitrateKbps = updatedKbps
                )
            } else {
                val updatedKbps = parsed?.coerceIn(cur.targetFormat.bitrateRangeKbps) ?: cur.customBitrateKbps
                cur.copy(
                    bitrateInputText = filtered,
                    customBitrateKbps = updatedKbps
                )
            }
        }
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
            cur.copy(
                mp3BitrateMode = mode,
                mp3BitrateKbps = adjustedKbps,
                bitrateInputText = adjustedKbps.toString()
            )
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
            cur.copy(
                mp3BitrateKbps = clamped,
                bitrateInputText = clamped.toString()
            )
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
            cur.copy(
                sampleRate = rate,
                mp3BitrateKbps = adjustedKbps,
                bitrateInputText = if (cur.targetFormat == OutputFormat.MP3) adjustedKbps.toString() else cur.bitrateInputText
            )
        }
    }

    fun setConverterOutputName(name: String) {
        _converter.update { it.copy(outputName = name) }
    }

    fun exportConvert() {
        val state = _converter.value
        val track = state.track ?: return
        player.stop()
        resetProgressThrottle()
        viewModelScope.launch(Dispatchers.IO) {
            emitProcessingProgress(0f, "Initializing format converter...")
            runCatching {
                val parsedInput = state.bitrateInputText.toIntOrNull()
                val targetBitrateKbps = if (state.targetFormat == OutputFormat.MP3) {
                    val raw = parsedInput ?: state.mp3BitrateKbps
                    when (state.mp3BitrateMode) {
                        Mp3BitrateMode.CBR -> {
                            val valid = Mp3EncodingSpecs.validCbrBitratesForSampleRate(state.sampleRate.hz)
                            valid.minByOrNull { kotlin.math.abs(it - raw) } ?: 192
                        }
                        Mp3BitrateMode.ABR -> {
                            raw.coerceIn(Mp3EncodingSpecs.validAbrRangeForSampleRate(state.sampleRate.hz))
                        }
                        Mp3BitrateMode.VBR -> state.mp3BitrateKbps
                    }
                } else {
                    (parsedInput ?: state.customBitrateKbps).coerceIn(state.targetFormat.bitrateRangeKbps)
                }
                AudioCodecEngine.convertAudio(
                    context = appContext,
                    track = track,
                    targetFormat = state.targetFormat,
                    bitrateBps = targetBitrateKbps * 1000,
                    sampleRateHz = state.sampleRate.hz,
                    outputBaseName = state.outputName.ifBlank { "converted_audio" },
                    bitrateMode = state.mp3BitrateMode,
                    vbrQuality = state.vbrQuality
                ) { p, stage ->
                    emitProcessingProgress(p, stage)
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

    // --- Mixer Actions (FFmpeg 6.1.0 Audio Mixer) ---
    fun loadMixerVoiceTrack(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _mixer.update { it.copy(isLoadingVoice = true) }
            runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                .onSuccess { info ->
                    val oldVoiceId = _mixer.value.voiceTrack?.id
                    if (oldVoiceId != null && player.state.value.activeSourceId == oldVoiceId) {
                        player.stop()
                    }
                    _mixer.update { cur ->
                        val suggestedName = if (cur.outputName.isBlank() || cur.outputName == "mixed_audio") {
                            info.displayName.substringBeforeLast('.') + "_mix"
                        } else {
                            cur.outputName
                        }
                        cur.copy(
                            voiceTrack = info,
                            outputName = suggestedName,
                            isLoadingVoice = false
                        )
                    }
                }.onFailure { err ->
                    _mixer.update { it.copy(isLoadingVoice = false) }
                    _processing.value = ProcessingState.Error(err.message ?: "Unable to read primary audio file.")
                }
        }
    }

    fun loadMixerMusicTrack(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _mixer.update { it.copy(isLoadingMusic = true) }
            runCatching { AudioCodecEngine.inspectTrack(appContext, uri) }
                .onSuccess { info ->
                    val oldMusicId = _mixer.value.musicTrack?.id
                    if (oldMusicId != null && player.state.value.activeSourceId == oldMusicId) {
                        player.stop()
                    }
                    _mixer.update { cur ->
                        cur.copy(
                            musicTrack = info,
                            isLoadingMusic = false
                        )
                    }
                }.onFailure { err ->
                    _mixer.update { it.copy(isLoadingMusic = false) }
                    _processing.value = ProcessingState.Error(err.message ?: "Unable to read background music file.")
                }
        }
    }

    fun clearMixerVoiceTrack() {
        val oldId = _mixer.value.voiceTrack?.id
        if (oldId != null && player.state.value.activeSourceId == oldId) {
            player.stop()
        }
        _mixer.update { it.copy(voiceTrack = null) }
    }

    fun clearMixerMusicTrack() {
        val oldId = _mixer.value.musicTrack?.id
        if (oldId != null && player.state.value.activeSourceId == oldId) {
            player.stop()
        }
        _mixer.update { it.copy(musicTrack = null) }
    }

    fun swapMixerTracks() {
        _mixer.update { cur ->
            cur.copy(
                voiceTrack = cur.musicTrack,
                musicTrack = cur.voiceTrack
            )
        }
    }

    fun setMixerVoiceVolume(volume: Float) {
        _mixer.update { it.copy(voiceVolume = volume.coerceIn(0f, 2.0f)) }
    }

    fun setMixerMusicVolume(volume: Float) {
        _mixer.update { it.copy(musicVolume = volume.coerceIn(0f, 2.0f)) }
    }

    fun setMixerVoiceDelay(ms: Long) {
        _mixer.update { it.copy(voiceDelayMs = ms.coerceAtLeast(0L)) }
    }

    fun setMixerMusicOffset(ms: Long) {
        _mixer.update { it.copy(musicOffsetMs = ms.coerceAtLeast(0L)) }
    }

    fun setMixerLoopMusic(loop: Boolean) {
        _mixer.update { it.copy(loopMusic = loop) }
    }

    fun setMixerDurationMode(mode: MixerDurationMode) {
        _mixer.update { it.copy(durationMode = mode) }
    }

    fun setMixerAutoDuck(enabled: Boolean) {
        _mixer.update { it.copy(autoDuck = enabled) }
    }

    fun setMixerMusicFadeIn(ms: Long) {
        _mixer.update { it.copy(musicFadeInMs = ms.coerceAtLeast(0L)) }
    }

    fun setMixerMusicFadeOut(ms: Long) {
        _mixer.update { it.copy(musicFadeOutMs = ms.coerceAtLeast(0L)) }
    }

    fun setMixerFormat(format: OutputFormat) {
        _mixer.update { it.copy(outputFormat = format) }
    }

    fun setMixerBitrate(bitrate: BitrateOption) {
        _mixer.update { it.copy(bitrate = bitrate) }
    }

    fun setMixerOutputName(name: String) {
        _mixer.update { it.copy(outputName = name) }
    }

    fun exportMix() {
        val state = _mixer.value
        val voice = state.voiceTrack ?: return
        val music = state.musicTrack ?: return
        player.stop()
        resetProgressThrottle()
        viewModelScope.launch(Dispatchers.IO) {
            emitProcessingProgress(0f, "Initializing FFmpeg 6.1.0 audio mixer...")
            runCatching {
                AudioCodecEngine.mixAudio(
                    context = appContext,
                    voiceTrack = voice,
                    musicTrack = music,
                    outputFormat = state.outputFormat,
                    bitrateBps = state.bitrate.bps,
                    voiceVolume = state.voiceVolume,
                    musicVolume = state.musicVolume,
                    voiceDelayMs = state.voiceDelayMs,
                    musicOffsetMs = state.musicOffsetMs,
                    loopMusic = state.loopMusic,
                    matchVoiceDuration = state.durationMode.matchVoice,
                    autoDuck = state.autoDuck,
                    musicFadeInMs = state.musicFadeInMs,
                    musicFadeOutMs = state.musicFadeOutMs,
                    outputBaseName = state.outputName.ifBlank { "mixed_audio" }
                ) { p, stage ->
                    emitProcessingProgress(p, stage)
                }
            }.onSuccess { exported ->
                _exports.value = repository.addExports(listOf(exported))
                _processing.value = ProcessingState.Success(
                    outputs = listOf(exported),
                    summary = "Mixed voice & music into ${exported.fileName}"
                )
            }.onFailure { err ->
                _processing.value = ProcessingState.Error(err.message ?: "Audio mixing failed.")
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
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
            val src = File(item.internalFilePath)
            if (!src.exists()) return@launch
            appContext.contentResolver.openOutputStream(destUri)?.use { out ->
                src.inputStream().use { it.copyTo(out, 65_536) }
            }
        }
    }

    override fun onCleared() {
        player.close()
        super.onCleared()
    }
}
