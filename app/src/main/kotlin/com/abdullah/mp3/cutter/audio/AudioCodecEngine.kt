package com.abdullah.mp3.cutter.audio

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.abdullah.mp3.cutter.model.AudioTrackInfo
import com.abdullah.mp3.cutter.model.ExportedAudio
import com.abdullah.mp3.cutter.model.Mp3BitrateMode
import com.abdullah.mp3.cutter.model.OperationType
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.VbrQualityOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object AudioCodecEngine {

    private const val TIMEOUT_US = 10_000L
    private const val PROGRESS_THROTTLE_MS = 150L
    private const val IO_BUFFER_SIZE = 65_536

    private class ProgressThrottler(
        private val delegate: (Float, String) -> Unit
    ) {
        private var lastPct: Int = -1
        private var lastStage: String = ""
        private var lastTimeMs: Long = 0L

        @Synchronized
        fun report(progress: Float, stage: String) {
            val clamped = progress.coerceIn(0f, 1f)
            val pct = (clamped * 100f).roundToInt()
            val now = System.currentTimeMillis()
            val boundary = clamped <= 0f || clamped >= 1f
            val stageChanged = stage != lastStage
            if (!boundary && !stageChanged && (pct == lastPct || now - lastTimeMs < PROGRESS_THROTTLE_MS)) {
                return
            }
            lastPct = pct
            lastStage = stage
            lastTimeMs = now
            delegate(clamped, stage)
        }
    }

    private suspend fun <T> withBackgroundAudio(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            val tid = runCatching { Process.myTid() }.getOrNull()
            val prevPriority = if (tid != null) runCatching { Process.getThreadPriority(tid) }.getOrNull() else null
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            try {
                block()
            } finally {
                if (prevPriority != null) {
                    runCatching { Process.setThreadPriority(prevPriority) }
                }
            }
        }

    suspend fun getEncoderAvailabilityMap(): Map<OutputFormat, Boolean> = withContext(Dispatchers.Default) {
        val codecInfos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }
            .getOrDefault(emptyArray())
        fun hasMime(mime: String): Boolean = codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        OutputFormat.entries.associateWith { format ->
            when {
                Build.VERSION.SDK_INT < format.minApiLevel -> false
                format == OutputFormat.AMRNB || format == OutputFormat.AMRWB -> hasMime(format.codecMime)
                NativeAudioBridge.isConverterFfmpegReady -> true
                else -> when (format) {
                    OutputFormat.WAV_PCM,
                    OutputFormat.MP3 -> true
                    OutputFormat.M4A_AAC,
                    OutputFormat.M4B_AAC,
                    OutputFormat.M4C_AAC,
                    OutputFormat.M4D_AAC,
                    OutputFormat.MP4_AAC -> hasMime(format.codecMime)
                    OutputFormat.OGG_OPUS -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMime(format.codecMime)
                    else -> false
                }
            }
        }
    }

    fun isEncoderAvailable(format: OutputFormat): Boolean {
        if (Build.VERSION.SDK_INT < format.minApiLevel) return false
        if (format == OutputFormat.AMRNB || format == OutputFormat.AMRWB) {
            return hasMediaCodecEncoder(format.codecMime)
        }
        if (NativeAudioBridge.isConverterFfmpegReady) return true
        return when (format) {
            OutputFormat.WAV_PCM,
            OutputFormat.MP3 -> true
            OutputFormat.M4A_AAC,
            OutputFormat.M4B_AAC,
            OutputFormat.M4C_AAC,
            OutputFormat.M4D_AAC,
            OutputFormat.MP4_AAC -> hasMediaCodecEncoder(format.codecMime)
            OutputFormat.OGG_OPUS -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMediaCodecEncoder(format.codecMime)
            else -> false
        }
    }

    private fun hasMediaCodecEncoder(mime: String): Boolean {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        return codecs.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    }

    suspend fun inspectTrack(context: Context, uri: Uri): AudioTrackInfo = withBackgroundAudio {
        var displayName = "audio_track.mp3"
        var sizeBytes = 0L

        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
                if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx)
            }
        }

        val mimeType = context.contentResolver.getType(uri) ?: guessMimeFromName(displayName)
        val extension = displayName.substringAfterLast('.', "").ifBlank {
            mimeToExtension(mimeType)
        }.lowercase()

        var durationMs = 0L
        var sampleRate = 44100
        var channelCount = 2
        var bitrateBps = 192_000

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (trackMime.startsWith("audio/")) {
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channelCount = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        bitrateBps = fmt.getInteger(MediaFormat.KEY_BIT_RATE)
                    }
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { extractor.release() }
        }

        if (durationMs <= 0L) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val br = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                if (br != null && br > 0) bitrateBps = br
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
        }

        if (durationMs <= 0L && NativeAudioBridge.isConverterFfmpegReady) {
            val probeExt = extension.ifBlank { "bin" }
            val probeFile = copyUriToTempFile(context, uri, "probe_${System.currentTimeMillis()}.$probeExt")
            try {
                val info = NativeAudioBridge.nativeProbeAudioInfo(probeFile.absolutePath)
                if (info != null && info.size >= 4) {
                    if (info[0] > 0L) durationMs = info[0]
                    if (info[1] > 0L) sampleRate = info[1].toInt()
                    if (info[2] > 0L) channelCount = info[2].toInt()
                    if (info[3] > 0L) bitrateBps = info[3].toInt()
                }
            } finally {
                probeFile.delete()
            }
        }

        if (sizeBytes <= 0L) {
            sizeBytes = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }?.coerceAtLeast(0L) ?: 0L
        }

        val waveform = extractWaveform(context, uri, durationMs, barCount = 120)

        AudioTrackInfo(
            id = UUID.randomUUID().toString(),
            uri = uri,
            displayName = displayName,
            extension = extension,
            mimeType = mimeType,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            sampleRate = sampleRate,
            channelCount = channelCount,
            bitrateBps = bitrateBps,
            waveform = waveform
        )
    }

    private fun extractWaveform(
        context: Context,
        uri: Uri,
        durationMs: Long,
        barCount: Int
    ): List<Float> {
        val peaks = FloatArray(barCount) { 0f }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioIndex < 0 || trackFormat == null) return fallbackWaveform(barCount)

            extractor.selectTrack(audioIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return fallbackWaveform(barCount)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val effectiveDurationUs = max(durationMs * 1000L, 1_000_000L)
            val stepUs = effectiveDurationUs / barCount
            val bufferInfo = MediaCodec.BufferInfo()
            var isFloatPcm = false

            // Sample up to barCount windows via fast seek for crisp visual amplitude
            for (bar in 0 until barCount) {
                val targetUs = bar * stepUs
                extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                codec.flush()

                var windowPeak = 0f
                var framesRead = 0
                var inputDone = false

                while (framesRead < 4) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)
                            val sampleSize = if (buf != null) extractor.readSampleData(buf, 0) else -1
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val outFmt = codec.outputFormat
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            isFloatPcm = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                    } else if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val amp = computeBufferRms(outBuf, isFloatPcm)
                            if (amp > windowPeak) windowPeak = amp
                            framesRead++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                        break
                    } else {
                        framesRead++
                    }
                }
                peaks[bar] = windowPeak
            }
        } catch (_: Exception) {
            return fallbackWaveform(barCount)
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            runCatching { extractor.release() }
        }

        val maxPeak = peaks.maxOrNull()?.takeIf { it > 0.001f } ?: return fallbackWaveform(barCount)
        return peaks.map { ((it / maxPeak) * 0.9f + 0.1f).coerceIn(0.1f, 1.0f) }
    }

    private fun computeBufferRms(buffer: ByteBuffer, isFloat: Boolean): Float {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        var count = 0
        if (isFloat) {
            val fb = buffer.asFloatBuffer()
            val step = max(1, fb.remaining() / 64)
            var i = 0
            while (i < fb.limit()) {
                val v = fb.get(i).toDouble().coerceIn(-1.0, 1.0)
                sumSq += v * v
                count++
                i += step
            }
        } else {
            val sb = buffer.asShortBuffer()
            val step = max(1, sb.remaining() / 64)
            var i = 0
            while (i < sb.limit()) {
                val v = sb.get(i).toDouble() / 32768.0
                sumSq += v * v
                count++
                i += step
            }
        }
        return if (count > 0) sqrt(sumSq / count).toFloat() else 0f
    }

    private fun fallbackWaveform(barCount: Int): List<Float> =
        List(barCount) { i ->
            val phase = (i % 16) / 16f
            (0.25f + 0.55f * abs(kotlin.math.sin(phase * Math.PI)).toFloat()).coerceIn(0.15f, 0.95f)
        }

    suspend fun cutAudio(
        context: Context,
        track: AudioTrackInfo,
        startMs: Long,
        endMs: Long,
        outputFormat: OutputFormat,
        bitrateBps: Int,
        fadeInMs: Long,
        fadeOutMs: Long,
        volumeGain: Float,
        outputBaseName: String,
        onProgress: (Float, String) -> Unit
    ): ExportedAudio = withBackgroundAudio {
        val throttledProgress = ProgressThrottler(onProgress)::report
        val safeStart = startMs.coerceIn(0L, track.durationMs)
        val safeEnd = endMs.coerceIn(safeStart + 200L, max(track.durationMs, safeStart + 200L))
        val cleanName = sanitizeFileName(outputBaseName) + "." + outputFormat.extension
        val tempOut = File(context.cacheDir, "cut_${System.currentTimeMillis()}.${outputFormat.extension}")

        try {
            if (outputFormat == OutputFormat.MP3 && NativeAudioBridge.isCoreFfmpegReady) {
                throttledProgress(0.05f, "Trimming MP3 via libffmpeg.so (FFmpeg 6.1.2)...")
                val srcExt = track.extension.ifBlank { "mp3" }
                val tempIn = copyUriToTempFile(context, track.uri, "src_${System.currentTimeMillis()}.$srcExt")
                try {
                    val rc = NativeAudioBridge.nativeCutMp3(
                        inputPath = tempIn.absolutePath,
                        outputPath = tempOut.absolutePath,
                        startMs = safeStart,
                        endMs = safeEnd,
                        fadeInMs = fadeInMs,
                        fadeOutMs = fadeOutMs,
                        volumeGain = volumeGain,
                        bitrateKbps = (bitrateBps / 1000).coerceIn(32, 320),
                        listener = NativeProgressListener { p, stage ->
                            throttledProgress(0.05f + p * 0.90f, stage.ifBlank { "Cutting MP3..." })
                        }
                    )
                    if (rc != 0) {
                        val errMsg = NativeAudioBridge.nativeGetCoreLastError().ifBlank { "FFmpeg error $rc" }
                        throw IllegalStateException(errMsg)
                    }
                    throttledProgress(0.96f, "Saving to device library...")
                    return@withBackgroundAudio saveExportedFile(
                        context = context,
                        sourceFile = tempOut,
                        fileName = cleanName,
                        mimeType = OutputFormat.MP3.mimeType,
                        formatLabel = OutputFormat.MP3.displayName,
                        durationMs = safeEnd - safeStart,
                        operationType = OperationType.CUT
                    )
                } finally {
                    tempIn.delete()
                }
            }

            val useLosslessMp3 = track.isMp3 &&
                outputFormat == OutputFormat.MP3 &&
                fadeInMs == 0L &&
                fadeOutMs == 0L &&
                abs(volumeGain - 1f) < 0.02f

            val exportedDurationMs: Long
            if (useLosslessMp3) {
                throttledProgress(0.1f, "Copying MP3 audio frames losslessly...")
                val tempIn = copyUriToTempFile(context, track.uri, "src_${System.currentTimeMillis()}.mp3")
                try {
                    exportedDurationMs = Mp3FrameEngine.cutMp3Lossless(tempIn, tempOut, safeStart, safeEnd) { p ->
                        throttledProgress(0.1f + p * 0.8f, "Cutting MP3 frames...")
                    }
                } finally {
                    tempIn.delete()
                }
            } else {
                val targetFormat = if (outputFormat == OutputFormat.MP3) OutputFormat.M4A_AAC else outputFormat
                val pcmFile = File(context.cacheDir, "pcm_${System.currentTimeMillis()}.raw")
                try {
                    throttledProgress(0.05f, "Decoding audio stream...")
                    val decoded = decodeUriToPcmFile(
                        context = context,
                        uri = track.uri,
                        startMs = safeStart,
                        endMs = safeEnd,
                        targetSampleRate = track.sampleRate.coerceIn(22050, 48000),
                        targetChannels = track.channelCount.coerceIn(1, 2),
                        outPcmFile = pcmFile
                    ) { p ->
                        throttledProgress(0.05f + p * 0.45f, "Decoding segment...")
                    }

                    if (fadeInMs > 0L || fadeOutMs > 0L || abs(volumeGain - 1f) >= 0.02f) {
                        throttledProgress(0.52f, "Applying fade & volume mastering...")
                        applyEffectsToPcmInPlace(
                            pcmFile = pcmFile,
                            sampleRate = decoded.sampleRate,
                            channels = decoded.channels,
                            fadeInMs = fadeInMs,
                            fadeOutMs = fadeOutMs,
                            gain = volumeGain
                        )
                    }

                    throttledProgress(0.60f, "Encoding to ${targetFormat.displayName}...")
                    encodePcmFile(
                        pcmFile = pcmFile,
                        outFile = tempOut,
                        sampleRate = decoded.sampleRate,
                        channels = decoded.channels,
                        bitrateBps = bitrateBps,
                        format = targetFormat
                    ) { p ->
                        throttledProgress(0.60f + p * 0.35f, "Encoding ${targetFormat.displayName}...")
                    }
                    exportedDurationMs = decoded.durationMs
                } finally {
                    pcmFile.delete()
                }

                val finalName = sanitizeFileName(outputBaseName) + "." + targetFormat.extension
                throttledProgress(0.96f, "Saving to device library...")
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = finalName,
                    mimeType = targetFormat.mimeType,
                    formatLabel = targetFormat.displayName,
                    durationMs = exportedDurationMs,
                    operationType = OperationType.CUT
                )
            }

            throttledProgress(0.96f, "Saving to device library...")
            saveExportedFile(
                context = context,
                sourceFile = tempOut,
                fileName = cleanName,
                mimeType = outputFormat.mimeType,
                formatLabel = outputFormat.displayName,
                durationMs = if (exportedDurationMs > 0) exportedDurationMs else (safeEnd - safeStart),
                operationType = OperationType.CUT
            )
        } finally {
            tempOut.delete()
        }
    }

    suspend fun cutKeepingRanges(
        context: Context,
        track: AudioTrackInfo,
        keepRangesMs: List<Pair<Long, Long>>,
        outputFormat: OutputFormat,
        bitrateBps: Int,
        fadeInMs: Long,
        fadeOutMs: Long,
        volumeGain: Float,
        outputBaseName: String,
        onProgress: (Float, String) -> Unit
    ): ExportedAudio = withBackgroundAudio {
        val throttledProgress = ProgressThrottler(onProgress)::report
        val validRanges = keepRangesMs
            .map { (s, e) -> s.coerceIn(0L, track.durationMs) to e.coerceIn(0L, track.durationMs) }
            .filter { (s, e) -> e - s >= 200L }
            .sortedBy { it.first }
        require(validRanges.isNotEmpty()) { "No remaining audio after cut." }

        if (validRanges.size == 1) {
            return@withBackgroundAudio cutAudio(
                context = context,
                track = track,
                startMs = validRanges[0].first,
                endMs = validRanges[0].second,
                outputFormat = outputFormat,
                bitrateBps = bitrateBps,
                fadeInMs = fadeInMs,
                fadeOutMs = fadeOutMs,
                volumeGain = volumeGain,
                outputBaseName = outputBaseName,
                onProgress = throttledProgress
            )
        }

        val totalKeptDurationMs = validRanges.sumOf { (s, e) -> e - s }
        val cleanBase = sanitizeFileName(outputBaseName)

        if (outputFormat == OutputFormat.MP3 && NativeAudioBridge.isCoreFfmpegReady) {
            val srcExt = track.extension.ifBlank { "mp3" }
            val tempIn = copyUriToTempFile(context, track.uri, "cut_src_${System.currentTimeMillis()}.$srcExt")
            val partFiles = validRanges.indices.map { idx ->
                File(context.cacheDir, "cut_keep_${idx}_${System.currentTimeMillis()}.mp3")
            }
            val tempOut = File(context.cacheDir, "cut_merged_${System.currentTimeMillis()}.mp3")
            try {
                throttledProgress(0.08f, "Cutting unwanted sections via FFmpeg...")
                val splitRc = NativeAudioBridge.nativeSplitMp3(
                    inputPath = tempIn.absolutePath,
                    startMsList = validRanges.map { it.first }.toLongArray(),
                    endMsList = validRanges.map { it.second }.toLongArray(),
                    outputPaths = partFiles.map { it.absolutePath }.toTypedArray(),
                    listener = NativeProgressListener { p, _ ->
                        throttledProgress(0.08f + p * 0.45f, "Removing selected audio...")
                    }
                )
                if (splitRc != 0) {
                    val errMsg = NativeAudioBridge.nativeGetCoreLastError().ifBlank { "FFmpeg error $splitRc" }
                    throw IllegalStateException(errMsg)
                }
                val mergeRc = NativeAudioBridge.nativeMergeMp3(
                    inputPaths = partFiles.map { it.absolutePath }.toTypedArray(),
                    outputPath = tempOut.absolutePath,
                    crossfadeMs = 0L,
                    bitrateKbps = (bitrateBps / 1000).coerceIn(32, 320),
                    listener = NativeProgressListener { p, _ ->
                        throttledProgress(0.55f + p * 0.40f, "Joining clean audio...")
                    }
                )
                if (mergeRc != 0) {
                    val errMsg = NativeAudioBridge.nativeGetCoreLastError().ifBlank { "FFmpeg merge error $mergeRc" }
                    throw IllegalStateException(errMsg)
                }
                throttledProgress(0.97f, "Saving clean audio...")
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = "$cleanBase.mp3",
                    mimeType = OutputFormat.MP3.mimeType,
                    formatLabel = OutputFormat.MP3.displayName,
                    durationMs = totalKeptDurationMs,
                    operationType = OperationType.CUT
                )
            } finally {
                tempIn.delete()
                partFiles.forEach { it.delete() }
                tempOut.delete()
            }
        }

        val useLosslessMp3 = track.isMp3 &&
            outputFormat == OutputFormat.MP3 &&
            fadeInMs == 0L &&
            fadeOutMs == 0L &&
            abs(volumeGain - 1f) < 0.02f

        if (useLosslessMp3) {
            val tempIn = copyUriToTempFile(context, track.uri, "cut_src_${System.currentTimeMillis()}.mp3")
            val tempOut = File(context.cacheDir, "cut_out_${System.currentTimeMillis()}.mp3")
            try {
                throttledProgress(0.1f, "Removing selected MP3 audio...")
                val exportedMs = Mp3FrameEngine.cutOutMp3Lossless(tempIn, tempOut, validRanges) { p ->
                    throttledProgress(0.1f + p * 0.85f, "Joining clean MP3 frames...")
                }
                throttledProgress(0.97f, "Saving clean audio...")
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = "$cleanBase.mp3",
                    mimeType = OutputFormat.MP3.mimeType,
                    formatLabel = OutputFormat.MP3.displayName,
                    durationMs = if (exportedMs > 0L) exportedMs else totalKeptDurationMs,
                    operationType = OperationType.CUT
                )
            } finally {
                tempIn.delete()
                tempOut.delete()
            }
        }

        val targetFormat = if (outputFormat == OutputFormat.MP3) OutputFormat.M4A_AAC else outputFormat
        val targetRate = track.sampleRate.coerceIn(22050, 48000)
        val targetChannels = track.channelCount.coerceIn(1, 2)
        val mergedPcm = File(context.cacheDir, "cut_merged_pcm_${System.currentTimeMillis()}.raw")
        val tempOut = File(context.cacheDir, "cut_out_${System.currentTimeMillis()}.${targetFormat.extension}")
        try {
            validRanges.forEachIndexed { idx, (kStart, kEnd) ->
                val partPcm = File(context.cacheDir, "cut_part_${idx}_${System.currentTimeMillis()}.raw")
                try {
                    val baseP = (idx.toFloat() / validRanges.size) * 0.55f
                    throttledProgress(baseP, "Processing kept segment ${idx + 1}/${validRanges.size}...")
                    decodeUriToPcmFile(
                        context = context,
                        uri = track.uri,
                        startMs = kStart,
                        endMs = kEnd,
                        targetSampleRate = targetRate,
                        targetChannels = targetChannels,
                        outPcmFile = partPcm
                    ) {}
                    BufferedOutputStream(FileOutputStream(mergedPcm, true), IO_BUFFER_SIZE).use { out ->
                        BufferedInputStream(FileInputStream(partPcm), IO_BUFFER_SIZE).use { input ->
                            input.copyTo(out, IO_BUFFER_SIZE)
                        }
                    }
                } finally {
                    partPcm.delete()
                }
            }

            if (fadeInMs > 0L || fadeOutMs > 0L || abs(volumeGain - 1f) >= 0.02f) {
                throttledProgress(0.58f, "Applying fade & volume...")
                applyEffectsToPcmInPlace(
                    pcmFile = mergedPcm,
                    sampleRate = targetRate,
                    channels = targetChannels,
                    fadeInMs = fadeInMs,
                    fadeOutMs = fadeOutMs,
                    gain = volumeGain
                )
            }

            throttledProgress(0.62f, "Encoding clean audio...")
            encodePcmFile(
                pcmFile = mergedPcm,
                outFile = tempOut,
                sampleRate = targetRate,
                channels = targetChannels,
                bitrateBps = bitrateBps,
                format = targetFormat
            ) { p ->
                throttledProgress(0.62f + p * 0.34f, "Encoding ${targetFormat.displayName}...")
            }

            val exportedMs = (mergedPcm.length() * 1000L) / (2L * targetChannels * targetRate)
            throttledProgress(0.97f, "Saving clean audio...")
            return@withBackgroundAudio saveExportedFile(
                context = context,
                sourceFile = tempOut,
                fileName = "$cleanBase.${targetFormat.extension}",
                mimeType = targetFormat.mimeType,
                formatLabel = targetFormat.displayName,
                durationMs = if (exportedMs > 0L) exportedMs else totalKeptDurationMs,
                operationType = OperationType.CUT
            )
        } finally {
            mergedPcm.delete()
            tempOut.delete()
        }
    }

    suspend fun mergeAudio(
        context: Context,
        tracks: List<AudioTrackInfo>,
        outputFormat: OutputFormat,
        bitrateBps: Int,
        crossfadeMs: Long,
        outputBaseName: String,
        onProgress: (Float, String) -> Unit
    ): ExportedAudio = withBackgroundAudio {
        val throttledProgress = ProgressThrottler(onProgress)::report
        require(tracks.size >= 2) { "Select at least 2 tracks to merge." }
        val tempOut = File(context.cacheDir, "merge_${System.currentTimeMillis()}.${outputFormat.extension}")

        try {
            if (outputFormat == OutputFormat.MP3 && NativeAudioBridge.isCoreFfmpegReady) {
                throttledProgress(0.05f, "Merging via libffmpeg.so (FFmpeg 6.1.2)...")
                val tempInputs = tracks.mapIndexed { idx, t ->
                    val ext = t.extension.ifBlank { "mp3" }
                    copyUriToTempFile(context, t.uri, "merge_in_${idx}_${System.currentTimeMillis()}.$ext")
                }
                try {
                    val rc = NativeAudioBridge.nativeMergeMp3(
                        inputPaths = tempInputs.map { it.absolutePath }.toTypedArray(),
                        outputPath = tempOut.absolutePath,
                        crossfadeMs = crossfadeMs,
                        bitrateKbps = (bitrateBps / 1000).coerceIn(32, 320),
                        listener = NativeProgressListener { p, stage ->
                            throttledProgress(0.05f + p * 0.90f, stage.ifBlank { "Merging MP3 streams..." })
                        }
                    )
                    if (rc != 0) {
                        val errMsg = NativeAudioBridge.nativeGetCoreLastError().ifBlank { "FFmpeg merge error $rc" }
                        throw IllegalStateException(errMsg)
                    }
                    val totalDur = (tracks.sumOf { it.durationMs } - (crossfadeMs * (tracks.size - 1))).coerceAtLeast(0L)
                    throttledProgress(0.96f, "Saving merged MP3...")
                    return@withBackgroundAudio saveExportedFile(
                        context = context,
                        sourceFile = tempOut,
                        fileName = sanitizeFileName(outputBaseName) + ".mp3",
                        mimeType = OutputFormat.MP3.mimeType,
                        formatLabel = OutputFormat.MP3.displayName,
                        durationMs = totalDur,
                        operationType = OperationType.MERGE
                    )
                } finally {
                    tempInputs.forEach { it.delete() }
                }
            }

            val allMp3 = tracks.all { it.isMp3 }
            if (allMp3 && outputFormat == OutputFormat.MP3 && crossfadeMs == 0L) {
                throttledProgress(0.1f, "Inspecting MP3 frame compatibility...")
                val tempInputs = tracks.mapIndexed { idx, t ->
                    copyUriToTempFile(context, t.uri, "merge_in_${idx}_${System.currentTimeMillis()}.mp3")
                }
                try {
                    if (Mp3FrameEngine.canMergeLosslessly(tempInputs)) {
                        throttledProgress(0.25f, "Merging MP3 frames losslessly...")
                        val dur = Mp3FrameEngine.mergeMp3Lossless(tempInputs, tempOut) { p ->
                            throttledProgress(0.25f + p * 0.7f, "Merging MP3 streams...")
                        }
                        return@withBackgroundAudio saveExportedFile(
                            context = context,
                            sourceFile = tempOut,
                            fileName = sanitizeFileName(outputBaseName) + ".mp3",
                            mimeType = OutputFormat.MP3.mimeType,
                            formatLabel = OutputFormat.MP3.displayName,
                            durationMs = dur.coerceAtLeast(tracks.sumOf { it.durationMs }),
                            operationType = OperationType.MERGE
                        )
                    }
                } finally {
                    tempInputs.forEach { it.delete() }
                }
            }

            // Universal PCM merge with crossfade support
            val targetFormat = if (outputFormat == OutputFormat.MP3) OutputFormat.M4A_AAC else outputFormat
            val sampleRate = tracks.first().sampleRate.coerceIn(22050, 48000)
            val channels = tracks.maxOf { it.channelCount }.coerceIn(1, 2)
            val mergedPcm = File(context.cacheDir, "merged_pcm_${System.currentTimeMillis()}.raw")
            var totalSamplesPerChannel = 0L

            try {
                tracks.forEachIndexed { idx, track ->
                    val trackPcm = File(context.cacheDir, "part_pcm_${idx}_${System.currentTimeMillis()}.raw")
                    try {
                        throttledProgress((idx.toFloat() / tracks.size) * 0.55f, "Decoding track ${idx + 1} of ${tracks.size}...")
                        decodeUriToPcmFile(
                            context = context,
                            uri = track.uri,
                            startMs = 0L,
                            endMs = Long.MAX_VALUE,
                            targetSampleRate = sampleRate,
                            targetChannels = channels,
                            outPcmFile = trackPcm
                        ) {}
                        totalSamplesPerChannel = appendPcmWithCrossfade(
                            mergedPcm = mergedPcm,
                            nextPcm = trackPcm,
                            sampleRate = sampleRate,
                            channels = channels,
                            crossfadeMs = if (idx == 0) 0L else crossfadeMs
                        )
                    } finally {
                        trackPcm.delete()
                    }
                }

                throttledProgress(0.6f, "Encoding merged audio to ${targetFormat.displayName}...")
                encodePcmFile(
                    pcmFile = mergedPcm,
                    outFile = tempOut,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitrateBps = bitrateBps,
                    format = targetFormat
                ) { p ->
                    throttledProgress(0.6f + p * 0.36f, "Encoding ${targetFormat.displayName}...")
                }

                val durationMs = (totalSamplesPerChannel * 1000L) / sampleRate
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = sanitizeFileName(outputBaseName) + "." + targetFormat.extension,
                    mimeType = targetFormat.mimeType,
                    formatLabel = targetFormat.displayName,
                    durationMs = durationMs,
                    operationType = OperationType.MERGE
                )
            } finally {
                mergedPcm.delete()
            }
        } finally {
            tempOut.delete()
        }
    }

    suspend fun splitAudio(
        context: Context,
        track: AudioTrackInfo,
        rangesMs: List<Pair<Long, Long>>,
        outputFormat: OutputFormat,
        bitrateBps: Int,
        outputPrefix: String,
        onProgress: (Float, String) -> Unit
    ): List<ExportedAudio> = withBackgroundAudio {
        val throttledProgress = ProgressThrottler(onProgress)::report
        require(rangesMs.isNotEmpty()) { "No split ranges defined." }
        val safePrefix = sanitizeFileName(outputPrefix)
        val exports = mutableListOf<ExportedAudio>()

        if (outputFormat == OutputFormat.MP3 && NativeAudioBridge.isCoreFfmpegReady) {
            val srcExt = track.extension.ifBlank { "mp3" }
            val tempIn = copyUriToTempFile(context, track.uri, "split_src_${System.currentTimeMillis()}.$srcExt")
            val tempOuts = rangesMs.indices.map { idx ->
                File(context.cacheDir, "split_out_${idx}_${System.currentTimeMillis()}.mp3")
            }
            try {
                throttledProgress(0.08f, "Splitting via libffmpeg.so (FFmpeg 6.1.2)...")
                val rc = NativeAudioBridge.nativeSplitMp3(
                    inputPath = tempIn.absolutePath,
                    startMsList = rangesMs.map { it.first }.toLongArray(),
                    endMsList = rangesMs.map { it.second }.toLongArray(),
                    outputPaths = tempOuts.map { it.absolutePath }.toTypedArray(),
                    listener = NativeProgressListener { p, stage ->
                        throttledProgress(0.08f + p * 0.72f, stage.ifBlank { "Splitting MP3 clips..." })
                    }
                )
                if (rc != 0) {
                    val errMsg = NativeAudioBridge.nativeGetCoreLastError().ifBlank { "FFmpeg split error $rc" }
                    throw IllegalStateException(errMsg)
                }
                tempOuts.forEachIndexed { idx, file ->
                    throttledProgress(0.8f + (idx.toFloat() / tempOuts.size) * 0.2f, "Saving clip ${idx + 1}/${tempOuts.size}...")
                    val clipName = if (rangesMs.size == 1) "${safePrefix}.mp3" else "${safePrefix}_part${idx + 1}.mp3"
                    exports += saveExportedFile(
                        context = context,
                        sourceFile = file,
                        fileName = clipName,
                        mimeType = OutputFormat.MP3.mimeType,
                        formatLabel = OutputFormat.MP3.displayName,
                        durationMs = (rangesMs[idx].second - rangesMs[idx].first).coerceAtLeast(0L),
                        operationType = OperationType.SPLIT
                    )
                }
                return@withBackgroundAudio exports
            } finally {
                tempIn.delete()
                tempOuts.forEach { it.delete() }
            }
        }

        if (track.isMp3 && outputFormat == OutputFormat.MP3) {
            val tempIn = copyUriToTempFile(context, track.uri, "split_src_${System.currentTimeMillis()}.mp3")
            val tempOuts = rangesMs.indices.map { idx ->
                File(context.cacheDir, "split_out_${idx}_${System.currentTimeMillis()}.mp3")
            }
            try {
                throttledProgress(0.15f, "Splitting MP3 into ${rangesMs.size} lossless clips...")
                val durations = Mp3FrameEngine.splitMp3Lossless(tempIn, rangesMs, tempOuts) { p ->
                    throttledProgress(0.15f + p * 0.65f, "Splitting MP3 frames...")
                }
                tempOuts.forEachIndexed { idx, file ->
                    throttledProgress(0.8f + (idx.toFloat() / tempOuts.size) * 0.2f, "Saving clip ${idx + 1}/${tempOuts.size}...")
                    val clipName = if (rangesMs.size == 1) "${safePrefix}.mp3" else "${safePrefix}_part${idx + 1}.mp3"
                    val dur = durations[idx].takeIf { it > 0L } ?: (rangesMs[idx].second - rangesMs[idx].first)
                    exports += saveExportedFile(
                        context = context,
                        sourceFile = file,
                        fileName = clipName,
                        mimeType = OutputFormat.MP3.mimeType,
                        formatLabel = OutputFormat.MP3.displayName,
                        durationMs = dur,
                        operationType = OperationType.SPLIT
                    )
                }
                return@withBackgroundAudio exports
            } finally {
                tempIn.delete()
                tempOuts.forEach { it.delete() }
            }
        }

        val targetFormat = if (outputFormat == OutputFormat.MP3) OutputFormat.M4A_AAC else outputFormat
        rangesMs.forEachIndexed { idx, (startMs, endMs) ->
            val partFile = File(context.cacheDir, "split_${idx}_${System.currentTimeMillis()}.${targetFormat.extension}")
            val pcmFile = File(context.cacheDir, "split_pcm_${idx}_${System.currentTimeMillis()}.raw")
            try {
                val baseP = idx.toFloat() / rangesMs.size
                val span = 1f / rangesMs.size
                throttledProgress(baseP, "Decoding clip ${idx + 1} of ${rangesMs.size}...")
                val decoded = decodeUriToPcmFile(
                    context = context,
                    uri = track.uri,
                    startMs = startMs,
                    endMs = endMs,
                    targetSampleRate = track.sampleRate.coerceIn(22050, 48000),
                    targetChannels = track.channelCount.coerceIn(1, 2),
                    outPcmFile = pcmFile
                ) {}
                throttledProgress(baseP + span * 0.5f, "Encoding clip ${idx + 1} of ${rangesMs.size}...")
                encodePcmFile(
                    pcmFile = pcmFile,
                    outFile = partFile,
                    sampleRate = decoded.sampleRate,
                    channels = decoded.channels,
                    bitrateBps = bitrateBps,
                    format = targetFormat
                ) {}
                val clipName = if (rangesMs.size == 1) {
                    "${safePrefix}.${targetFormat.extension}"
                } else {
                    "${safePrefix}_part${idx + 1}.${targetFormat.extension}"
                }
                exports += saveExportedFile(
                    context = context,
                    sourceFile = partFile,
                    fileName = clipName,
                    mimeType = targetFormat.mimeType,
                    formatLabel = targetFormat.displayName,
                    durationMs = decoded.durationMs,
                    operationType = OperationType.SPLIT
                )
            } finally {
                partFile.delete()
                pcmFile.delete()
            }
        }
        throttledProgress(1f, "All ${exports.size} clips exported!")
        exports
    }

    suspend fun convertAudio(
        context: Context,
        track: AudioTrackInfo,
        targetFormat: OutputFormat,
        bitrateBps: Int,
        sampleRateHz: Int,
        outputBaseName: String,
        bitrateMode: Mp3BitrateMode = Mp3BitrateMode.CBR,
        vbrQuality: VbrQualityOption = VbrQualityOption.V2,
        onProgress: (Float, String) -> Unit
    ): ExportedAudio = withBackgroundAudio {
        val throttledProgress = ProgressThrottler(onProgress)::report
        val tempOut = File(context.cacheDir, "conv_out_${System.currentTimeMillis()}.${targetFormat.extension}")

        if (targetFormat == OutputFormat.AMRNB || targetFormat == OutputFormat.AMRWB) {
            val isWideband = targetFormat == OutputFormat.AMRWB
            val amrRate = if (isWideband) 16_000 else 8_000
            val amrBitrateBps = snapAmrBitrateBps(bitrateBps, isWideband)
            val srcExt = track.extension.ifBlank { "bin" }
            val pcmFile = File(context.cacheDir, "conv_amr_pcm_${System.currentTimeMillis()}.raw")
            val tempIn = if (NativeAudioBridge.isConverterFfmpegReady) {
                copyUriToTempFile(context, track.uri, "conv_in_${System.currentTimeMillis()}.$srcExt")
            } else {
                null
            }
            try {
                throttledProgress(0.05f, "Decoding ${srcExt.uppercase()} for ${targetFormat.displayName}...")
                val durationMs: Long
                if (tempIn != null && NativeAudioBridge.isConverterFfmpegReady) {
                    val decRc = NativeAudioBridge.nativeDecodeToPcmFile(
                        inputPath = tempIn.absolutePath,
                        outputPcmPath = pcmFile.absolutePath,
                        targetSampleRateHz = amrRate,
                        targetChannels = 1,
                        listener = NativeProgressListener { p, stage ->
                            throttledProgress(0.05f + p * 0.45f, stage.ifBlank { "Decoding audio..." })
                        }
                    )
                    if (decRc != 0) {
                        val errMsg = NativeAudioBridge.nativeGetConverterLastError().ifBlank { "Decoder error $decRc" }
                        throw IllegalStateException(errMsg)
                    }
                    val pcmDurationMs = (pcmFile.length() * 1000L) / (2L * amrRate)
                    durationMs = if (pcmDurationMs > 0L) pcmDurationMs else track.durationMs
                } else {
                    val decoded = decodeUriToPcmFile(
                        context = context,
                        uri = track.uri,
                        startMs = 0L,
                        endMs = Long.MAX_VALUE,
                        targetSampleRate = amrRate,
                        targetChannels = 1,
                        outPcmFile = pcmFile
                    ) { p ->
                        throttledProgress(0.05f + p * 0.45f, "Decoding audio...")
                    }
                    durationMs = decoded.durationMs
                }

                throttledProgress(0.55f, "Encoding ${targetFormat.displayName}...")
                encodePcmToAmrFile(
                    pcmFile = pcmFile,
                    outFile = tempOut,
                    sampleRate = amrRate,
                    bitrateBps = amrBitrateBps,
                    isWideband = isWideband
                ) { p ->
                    throttledProgress(0.55f + p * 0.40f, "Encoding ${targetFormat.displayName}...")
                }

                val amrKbpsLabel = String.format(java.util.Locale.US, "%.1f", amrBitrateBps / 1000.0)
                throttledProgress(0.97f, "Saving ${targetFormat.displayName} file...")
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = sanitizeFileName(outputBaseName) + "." + targetFormat.extension,
                    mimeType = targetFormat.mimeType,
                    formatLabel = "${targetFormat.displayName} ${amrKbpsLabel}k",
                    durationMs = durationMs,
                    operationType = OperationType.CONVERT
                )
            } finally {
                tempIn?.delete()
                pcmFile.delete()
                tempOut.delete()
            }
        }

        if (NativeAudioBridge.isConverterFfmpegReady) {
            val srcExt = track.extension.ifBlank { "bin" }
            val tempIn = copyUriToTempFile(context, track.uri, "conv_in_${System.currentTimeMillis()}.$srcExt")
            try {
                val targetKbps = (bitrateBps / 1000).coerceIn(targetFormat.bitrateRangeKbps)
                val stageTitle = if (targetFormat == OutputFormat.MP3) {
                    "Transcoding ${srcExt.uppercase()} to MP3 (${bitrateMode.label})..."
                } else {
                    "Transcoding ${srcExt.uppercase()} to ${targetFormat.displayName}..."
                }
                throttledProgress(0.05f, stageTitle)
                val rc = NativeAudioBridge.nativeConvertAudio(
                    inputPath = tempIn.absolutePath,
                    outputPath = tempOut.absolutePath,
                    muxerName = targetFormat.ffmpegMuxerName,
                    codecName = targetFormat.ffmpegCodecName,
                    bitrateMode = bitrateMode.nativeCode,
                    bitrateKbps = targetKbps,
                    vbrQuality = vbrQuality.level,
                    sampleRateHz = sampleRateHz,
                    channels = track.channelCount.coerceIn(1, 2),
                    listener = NativeProgressListener { p, stage ->
                        throttledProgress(0.05f + p * 0.90f, stage.ifBlank { "Converting to ${targetFormat.displayName}..." })
                    }
                )
                if (rc != 0) {
                    val errMsg = NativeAudioBridge.nativeGetConverterLastError().ifBlank { "Converter error $rc" }
                    throw IllegalStateException(errMsg)
                }

                val formatLabel = when {
                    targetFormat == OutputFormat.MP3 -> when (bitrateMode) {
                        Mp3BitrateMode.VBR -> "MP3 V${vbrQuality.level}"
                        Mp3BitrateMode.ABR -> "MP3 ABR ${targetKbps}k"
                        Mp3BitrateMode.CBR -> "MP3 CBR ${targetKbps}k"
                    }
                    targetFormat.supportsBitrate -> "${targetFormat.displayName} ${targetKbps}k"
                    else -> targetFormat.displayName
                }

                val durationMs = if (track.durationMs > 0L) {
                    track.durationMs
                } else {
                    NativeAudioBridge.nativeProbeAudioInfo(tempOut.absolutePath)?.firstOrNull()?.takeIf { it > 0L } ?: 0L
                }

                throttledProgress(0.97f, "Saving converted ${targetFormat.displayName}...")
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = sanitizeFileName(outputBaseName) + "." + targetFormat.extension,
                    mimeType = targetFormat.mimeType,
                    formatLabel = formatLabel,
                    durationMs = durationMs,
                    operationType = OperationType.CONVERT
                )
            } finally {
                tempIn.delete()
                tempOut.delete()
            }
        }

        if (targetFormat == OutputFormat.MP3) {
            tempOut.delete()
            throw IllegalStateException(
                "Native libabrconverter.so (FFmpeg 6.1.0 + LAME) is not loaded in this debug build. Build via GitHub NDK workflow for native MP3 conversion, or select M4A / WAV / OGG."
            )
        }

        if (targetFormat !in setOf(
                OutputFormat.WAV_PCM,
                OutputFormat.M4A_AAC,
                OutputFormat.M4B_AAC,
                OutputFormat.M4C_AAC,
                OutputFormat.M4D_AAC,
                OutputFormat.MP4_AAC,
                OutputFormat.OGG_OPUS
            )
        ) {
            tempOut.delete()
            throw IllegalStateException(
                "${targetFormat.displayName} encoding requires native libabrconverter.so (FFmpeg 6.1.0)."
            )
        }

        val resolvedSampleRate = if (sampleRateHz > 0) sampleRateHz else track.sampleRate.coerceIn(8000, 48000)
        val pcmFile = File(context.cacheDir, "conv_pcm_${System.currentTimeMillis()}.raw")
        try {
            throttledProgress(0.05f, "Decoding ${track.extension.uppercase()} source...")
            val decoded = decodeUriToPcmFile(
                context = context,
                uri = track.uri,
                startMs = 0L,
                endMs = Long.MAX_VALUE,
                targetSampleRate = resolvedSampleRate,
                targetChannels = track.channelCount.coerceIn(1, 2),
                outPcmFile = pcmFile
            ) { p ->
                throttledProgress(0.05f + p * 0.50f, "Decoding audio...")
            }

            throttledProgress(0.58f, "Encoding to ${targetFormat.displayName}...")
            encodePcmFile(
                pcmFile = pcmFile,
                outFile = tempOut,
                sampleRate = decoded.sampleRate,
                channels = decoded.channels,
                bitrateBps = bitrateBps,
                format = targetFormat
            ) { p ->
                throttledProgress(0.58f + p * 0.38f, "Encoding ${targetFormat.displayName}...")
            }

            throttledProgress(0.97f, "Saving converted file...")
            saveExportedFile(
                context = context,
                sourceFile = tempOut,
                fileName = sanitizeFileName(outputBaseName) + "." + targetFormat.extension,
                mimeType = targetFormat.mimeType,
                formatLabel = targetFormat.displayName,
                durationMs = decoded.durationMs,
                operationType = OperationType.CONVERT
            )
        } finally {
            pcmFile.delete()
            tempOut.delete()
        }
    }

    suspend fun mixAudio(
        context: Context,
        voiceTrack: AudioTrackInfo,
        musicTrack: AudioTrackInfo,
        outputFormat: OutputFormat,
        bitrateBps: Int,
        voiceVolume: Float,
        musicVolume: Float,
        voiceDelayMs: Long,
        musicOffsetMs: Long,
        loopMusic: Boolean,
        matchVoiceDuration: Boolean,
        autoDuck: Boolean,
        musicFadeInMs: Long,
        musicFadeOutMs: Long,
        outputBaseName: String,
        onProgress: (Float, String) -> Unit
    ): ExportedAudio = withBackgroundAudio {
        val throttledProgress = ProgressThrottler(onProgress)::report
        val cleanBase = sanitizeFileName(outputBaseName)

        if (NativeAudioBridge.isConverterFfmpegReady) {
            val voiceExt = voiceTrack.extension.ifBlank { "bin" }
            val musicExt = musicTrack.extension.ifBlank { "bin" }
            val tempVoice = copyUriToTempFile(context, voiceTrack.uri, "mix_voice_${System.currentTimeMillis()}.$voiceExt")
            val tempMusic = copyUriToTempFile(context, musicTrack.uri, "mix_music_${System.currentTimeMillis()}.$musicExt")
            val tempOut = File(context.cacheDir, "mix_out_${System.currentTimeMillis()}.${outputFormat.extension}")
            try {
                val targetKbps = (bitrateBps / 1000).coerceIn(outputFormat.bitrateRangeKbps)
                throttledProgress(0.04f, "Mixing audio via FFmpeg 6.1.0 (libabrconverter.so)...")
                val rc = NativeAudioBridge.nativeMixAudio(
                    voicePath = tempVoice.absolutePath,
                    musicPath = tempMusic.absolutePath,
                    outputPath = tempOut.absolutePath,
                    muxerName = outputFormat.ffmpegMuxerName,
                    codecName = outputFormat.ffmpegCodecName,
                    bitrateKbps = targetKbps,
                    sampleRateHz = 0,
                    voiceVolume = voiceVolume,
                    musicVolume = musicVolume,
                    voiceDelayMs = voiceDelayMs.coerceAtLeast(0L),
                    musicOffsetMs = musicOffsetMs.coerceAtLeast(0L),
                    loopMusic = loopMusic,
                    matchVoiceDuration = matchVoiceDuration,
                    autoDuck = autoDuck,
                    musicFadeInMs = musicFadeInMs.coerceAtLeast(0L),
                    musicFadeOutMs = musicFadeOutMs.coerceAtLeast(0L),
                    listener = NativeProgressListener { p, stage ->
                        throttledProgress(0.04f + p * 0.91f, stage.ifBlank { "Mixing audio tracks..." })
                    }
                )
                if (rc != 0) {
                    val errMsg = NativeAudioBridge.nativeGetConverterLastError().ifBlank { "FFmpeg mixer error $rc" }
                    throw IllegalStateException(errMsg)
                }

                val probedDur = NativeAudioBridge.nativeProbeAudioInfo(tempOut.absolutePath)
                    ?.firstOrNull()?.takeIf { it > 0L }
                val fallbackDur = if (matchVoiceDuration) {
                    voiceDelayMs + voiceTrack.durationMs
                } else {
                    max(voiceDelayMs + voiceTrack.durationMs, (musicTrack.durationMs - musicOffsetMs).coerceAtLeast(0L))
                }
                val finalDur = probedDur ?: fallbackDur
                val formatLabel = if (outputFormat.supportsBitrate) {
                    "${outputFormat.displayName} ${targetKbps}k"
                } else {
                    outputFormat.displayName
                }

                throttledProgress(0.97f, "Saving mixed audio...")
                return@withBackgroundAudio saveExportedFile(
                    context = context,
                    sourceFile = tempOut,
                    fileName = "$cleanBase.${outputFormat.extension}",
                    mimeType = outputFormat.mimeType,
                    formatLabel = formatLabel,
                    durationMs = finalDur,
                    operationType = OperationType.MIX
                )
            } finally {
                tempVoice.delete()
                tempMusic.delete()
                tempOut.delete()
            }
        }

        // PCM Fallback when native libabrconverter.so is not present in debug environment
        val targetFormat = if (outputFormat == OutputFormat.MP3) OutputFormat.M4A_AAC else outputFormat
        val targetSr = max(voiceTrack.sampleRate, musicTrack.sampleRate).coerceIn(22050, 48000)
        val targetCh = max(voiceTrack.channelCount, musicTrack.channelCount).coerceIn(1, 2)
        val voicePcm = File(context.cacheDir, "mix_v_pcm_${System.currentTimeMillis()}.raw")
        val musicPcm = File(context.cacheDir, "mix_m_pcm_${System.currentTimeMillis()}.raw")
        val mixedPcm = File(context.cacheDir, "mix_out_pcm_${System.currentTimeMillis()}.raw")
        val tempOut = File(context.cacheDir, "mix_out_${System.currentTimeMillis()}.${targetFormat.extension}")

        try {
            throttledProgress(0.05f, "Decoding primary track...")
            val vInfo = decodeUriToPcmFile(
                context = context,
                uri = voiceTrack.uri,
                startMs = 0L,
                endMs = Long.MAX_VALUE,
                targetSampleRate = targetSr,
                targetChannels = targetCh,
                outPcmFile = voicePcm
            ) { p -> throttledProgress(0.05f + p * 0.25f, "Decoding primary track...") }

            throttledProgress(0.32f, "Decoding background music...")
            val mInfo = decodeUriToPcmFile(
                context = context,
                uri = musicTrack.uri,
                startMs = musicOffsetMs.coerceAtLeast(0L),
                endMs = Long.MAX_VALUE,
                targetSampleRate = targetSr,
                targetChannels = targetCh,
                outPcmFile = musicPcm
            ) { p -> throttledProgress(0.32f + p * 0.25f, "Decoding background music...") }

            throttledProgress(0.58f, "Mixing audio levels...")
            val delayFrames = (voiceDelayMs.coerceAtLeast(0L) * targetSr) / 1000L
            val voiceTotalFrames = vInfo.totalFrames
            val musicTotalFrames = mInfo.totalFrames
            val totalOutFrames = if (matchVoiceDuration) {
                delayFrames + voiceTotalFrames
            } else {
                max(delayFrames + voiceTotalFrames, musicTotalFrames)
            }.coerceAtLeast(1L)

            val fadeInFrames = (musicFadeInMs.coerceAtLeast(0L) * targetSr) / 1000L
            val fadeOutFrames = (musicFadeOutMs.coerceAtLeast(0L) * targetSr) / 1000L
            val bytesPerFrame = 2 * targetCh
            val chunkFrames = 4096
            val vBytes = ByteArray(chunkFrames * bytesPerFrame)
            val mBytes = ByteArray(chunkFrames * bytesPerFrame)
            val outBytes = ByteArray(chunkFrames * bytesPerFrame)

            RandomAccessFile(voicePcm, "r").use { vRaf ->
                RandomAccessFile(musicPcm, "r").use { mRaf ->
                    BufferedOutputStream(FileOutputStream(mixedPcm), IO_BUFFER_SIZE).use { outBos ->
                        var gf = 0L
                        var voiceEnv = 0f
                        var duckGain = 1f
                        var musicDone = false

                        while (gf < totalOutFrames) {
                            val framesThisIter = min(chunkFrames.toLong(), totalOutFrames - gf).toInt()
                            java.util.Arrays.fill(vBytes, 0.toByte())
                            java.util.Arrays.fill(mBytes, 0.toByte())

                            if (gf + framesThisIter > delayFrames) {
                                val leadSilence = max(0L, delayFrames - gf).toInt()
                                val needV = framesThisIter - leadSilence
                                val vRead = vRaf.read(vBytes, leadSilence * bytesPerFrame, needV * bytesPerFrame)
                                if (vRead < 0) {
                                    // EOF
                                }
                            }

                            if (!musicDone && musicTotalFrames > 0L) {
                                var mFilled = 0
                                val canLoop = loopMusic && (gf < delayFrames + voiceTotalFrames)
                                while (mFilled < framesThisIter) {
                                    val wantBytes = (framesThisIter - mFilled) * bytesPerFrame
                                    val got = mRaf.read(mBytes, mFilled * bytesPerFrame, wantBytes)
                                    if (got > 0) {
                                        mFilled += got / bytesPerFrame
                                    } else if (canLoop) {
                                        mRaf.seek(0L)
                                    } else {
                                        musicDone = true
                                        break
                                    }
                                }
                            }

                            for (f in 0 until framesThisIter) {
                                val curFrame = gf + f
                                var mFade = 1f
                                if (fadeInFrames > 0L && curFrame < fadeInFrames) {
                                    mFade *= (curFrame.toFloat() / fadeInFrames.toFloat()).coerceIn(0f, 1f)
                                }
                                if (fadeOutFrames > 0L && totalOutFrames > fadeOutFrames && curFrame >= totalOutFrames - fadeOutFrames) {
                                    val rem = (totalOutFrames - curFrame).coerceAtLeast(0L)
                                    mFade *= (rem.toFloat() / fadeOutFrames.toFloat()).coerceIn(0f, 1f)
                                }

                                if (autoDuck) {
                                    var peak = 0f
                                    for (c in 0 until targetCh) {
                                        val bIdx = (f * targetCh + c) * 2
                                        val vs = (((vBytes[bIdx + 1].toInt()) shl 8) or (vBytes[bIdx].toInt() and 0xFF)).toShort() / 32768f
                                        peak = max(peak, abs(vs))
                                    }
                                    val eCoeff = if (peak > voiceEnv) 0.002f else 0.0001f
                                    voiceEnv += eCoeff * (peak - voiceEnv)
                                    val targetDuck = if (voiceEnv > 0.018f) 0.30f else 1.0f
                                    val dCoeff = if (targetDuck < duckGain) 0.001f else 0.0001f
                                    duckGain += dCoeff * (targetDuck - duckGain)
                                } else {
                                    duckGain = 1f
                                }

                                val effMusic = musicVolume * mFade * duckGain
                                for (c in 0 until targetCh) {
                                    val bIdx = (f * targetCh + c) * 2
                                    val vs = (((vBytes[bIdx + 1].toInt()) shl 8) or (vBytes[bIdx].toInt() and 0xFF)).toShort() / 32768f
                                    val ms = (((mBytes[bIdx + 1].toInt()) shl 8) or (mBytes[bIdx].toInt() and 0xFF)).toShort() / 32768f
                                    var mixed = vs * voiceVolume + ms * effMusic
                                    val ax = abs(mixed)
                                    if (ax > 0.85f) {
                                        val lim = 0.85f + 0.15f * kotlin.math.tanh(((ax - 0.85f) / 0.15f).toDouble()).toFloat()
                                        mixed = if (mixed >= 0f) lim else -lim
                                    }
                                    val sInt = (mixed * 32767f).roundToInt().coerceIn(-32768, 32767)
                                    outBytes[bIdx] = (sInt and 0xFF).toByte()
                                    outBytes[bIdx + 1] = ((sInt ushr 8) and 0xFF).toByte()
                                }
                            }
                            outBos.write(outBytes, 0, framesThisIter * bytesPerFrame)
                            gf += framesThisIter
                            throttledProgress(0.58f + (gf.toFloat() / totalOutFrames) * 0.14f, "Mixing audio levels...")
                        }
                    }
                }
            }

            throttledProgress(0.74f, "Encoding mixed audio (${targetFormat.displayName})...")
            encodePcmFile(
                pcmFile = mixedPcm,
                outFile = tempOut,
                sampleRate = targetSr,
                channels = targetCh,
                bitrateBps = bitrateBps,
                format = targetFormat
            ) { p ->
                throttledProgress(0.74f + p * 0.22f, "Encoding ${targetFormat.displayName}...")
            }

            val exportedDurMs = (totalOutFrames * 1000L) / targetSr
            throttledProgress(0.97f, "Saving mixed audio...")
            saveExportedFile(
                context = context,
                sourceFile = tempOut,
                fileName = "$cleanBase.${targetFormat.extension}",
                mimeType = targetFormat.mimeType,
                formatLabel = targetFormat.displayName,
                durationMs = exportedDurMs,
                operationType = OperationType.MIX
            )
        } finally {
            voicePcm.delete()
            musicPcm.delete()
            mixedPcm.delete()
            tempOut.delete()
        }
    }

    private fun snapAmrBitrateBps(bitrateBps: Int, isWideband: Boolean): Int {
        val valid = if (isWideband) {
            intArrayOf(6600, 8850, 12650, 14250, 15850, 18250, 19850, 23050, 23850)
        } else {
            intArrayOf(4750, 5150, 5900, 6700, 7400, 7950, 10200, 12200)
        }
        return valid.minByOrNull { abs(it - bitrateBps) } ?: valid.last()
    }

    private fun encodePcmToAmrFile(
        pcmFile: File,
        outFile: File,
        sampleRate: Int,
        bitrateBps: Int,
        isWideband: Boolean,
        onProgress: (Float) -> Unit
    ) {
        val mime = if (isWideband) MediaFormat.MIMETYPE_AUDIO_AMR_WB else MediaFormat.MIMETYPE_AUDIO_AMR_NB
        val magicHeader = if (isWideband) "#!AMR-WB\n" else "#!AMR\n"
        var codec: MediaCodec? = null
        try {
            val mediaFormat = MediaFormat.createAudioFormat(mime, sampleRate, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
            }
            codec = MediaCodec.createEncoderByType(mime)
            codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val totalBytes = max(1L, pcmFile.length())
            var bytesRead = 0L
            var ptsUs = 0L
            var inputDone = false
            var outputDone = false
            val bufferInfo = MediaCodec.BufferInfo()
            val frameSamples = if (isWideband) 320 else 160
            val chunk = ByteArray(frameSamples * 2)

            BufferedInputStream(FileInputStream(pcmFile)).use { bis ->
                BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                    bos.write(magicHeader.toByteArray(Charsets.US_ASCII))
                    while (!outputDone) {
                        if (!inputDone) {
                            val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                            if (inIdx >= 0) {
                                val inBuf = codec.getInputBuffer(inIdx)!!
                                inBuf.clear()
                                val maxRead = min(chunk.size, inBuf.remaining())
                                val read = bis.read(chunk, 0, maxRead)
                                if (read <= 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    inBuf.put(chunk, 0, read)
                                    codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                                    val frames = read / 2
                                    ptsUs += (frames * 1_000_000L) / sampleRate
                                    bytesRead += read
                                    onProgress((bytesRead.toFloat() / totalBytes).coerceIn(0f, 0.99f))
                                }
                            }
                        }

                        val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                        if (outIdx >= 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null &&
                                (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                bufferInfo.size > 0
                            ) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val encoded = ByteArray(bufferInfo.size)
                                outBuf.get(encoded)
                                bos.write(encoded)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop(); codec?.release() }
        }
        onProgress(1f)
    }

    private data class DecodedPcmInfo(
        val sampleRate: Int,
        val channels: Int,
        val totalFrames: Long,
        val durationMs: Long
    )

    private fun decodeUriToPcmFile(
        context: Context,
        uri: Uri,
        startMs: Long,
        endMs: Long,
        targetSampleRate: Int,
        targetChannels: Int,
        outPcmFile: File,
        onProgress: (Float) -> Unit
    ): DecodedPcmInfo {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var srcSampleRate = targetSampleRate
        var srcChannels = targetChannels
        var isFloatPcm = false
        var totalDurationUs = 0L
        var writtenFrames = 0L

        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            require(trackIndex >= 0 && inputFormat != null) { "No audio track found in selected file." }
            extractor.selectTrack(trackIndex)

            if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                totalDurationUs = inputFormat.getLong(MediaFormat.KEY_DURATION)
            }
            if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }
            if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }

            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val startUs = startMs.coerceAtLeast(0L) * 1000L
            val endUs = if (endMs == Long.MAX_VALUE) Long.MAX_VALUE else endMs * 1000L
            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val spanUs = if (endUs != Long.MAX_VALUE) max(1L, endUs - startUs) else max(1L, totalDurationUs)

            BufferedOutputStream(FileOutputStream(outPcmFile)).use { bos ->
                val byteOut = ByteArray(16384)
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                            val sampleTime = extractor.sampleTime
                            if (sampleSize < 0 || (endUs != Long.MAX_VALUE && sampleTime > endUs + 200_000L)) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                                outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ) {
                                isFloatPcm = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                val ptsUs = bufferInfo.presentationTimeUs
                                if (ptsUs >= startUs - 50_000L && (endUs == Long.MAX_VALUE || ptsUs <= endUs)) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    val srcShorts = extractShorts(outBuf, isFloatPcm)
                                    val converted = convertChannelsAndResample(
                                        input = srcShorts,
                                        srcRate = srcSampleRate,
                                        srcCh = srcChannels,
                                        dstRate = targetSampleRate,
                                        dstCh = targetChannels
                                    )
                                    writeShortsLittleEndian(converted, bos, byteOut)
                                    writtenFrames += converted.size / targetChannels
                                    onProgress(((ptsUs - startUs).toFloat() / spanUs).coerceIn(0f, 0.99f))
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            runCatching { extractor.release() }
        }

        onProgress(1f)
        val actualDurationMs = (writtenFrames * 1000L) / targetSampleRate
        return DecodedPcmInfo(
            sampleRate = targetSampleRate,
            channels = targetChannels,
            totalFrames = writtenFrames,
            durationMs = actualDurationMs
        )
    }

    private fun extractShorts(buf: ByteBuffer, isFloat: Boolean): ShortArray {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        return if (isFloat) {
            val fb = buf.asFloatBuffer()
            ShortArray(fb.remaining()) { i ->
                (fb.get(i).coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            }
        } else {
            val sb = buf.asShortBuffer()
            ShortArray(sb.remaining()) { i -> sb.get(i) }
        }
    }

    private fun convertChannelsAndResample(
        input: ShortArray,
        srcRate: Int,
        srcCh: Int,
        dstRate: Int,
        dstCh: Int
    ): ShortArray {
        val safeSrcCh = srcCh.coerceAtLeast(1)
        val srcFrames = input.size / safeSrcCh
        if (srcFrames == 0) return ShortArray(0)

        // Step 1: Channel adaptation
        val channelAdjusted = if (safeSrcCh == dstCh) {
            input
        } else if (safeSrcCh == 1 && dstCh == 2) {
            ShortArray(srcFrames * 2).apply {
                for (f in 0 until srcFrames) {
                    val s = input[f]
                    this[f * 2] = s
                    this[f * 2 + 1] = s
                }
            }
        } else {
            ShortArray(srcFrames * dstCh).apply {
                for (f in 0 until srcFrames) {
                    if (dstCh == 1) {
                        var sum = 0
                        for (c in 0 until safeSrcCh) sum += input[f * safeSrcCh + c]
                        this[f] = (sum / safeSrcCh).toShort()
                    } else {
                        this[f * 2] = input[f * safeSrcCh]
                        this[f * 2 + 1] = input[f * safeSrcCh + min(1, safeSrcCh - 1)]
                    }
                }
            }
        }

        if (srcRate == dstRate) return channelAdjusted

        // Step 2: Linear interpolation resampler
        val dstFrames = max(1, ((srcFrames.toLong() * dstRate) / srcRate).toInt())
        val out = ShortArray(dstFrames * dstCh)
        val ratio = srcFrames.toDouble() / dstFrames.toDouble()
        for (f in 0 until dstFrames) {
            val srcPos = f * ratio
            val idx0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val idx1 = (idx0 + 1).coerceIn(0, srcFrames - 1)
            val frac = srcPos - idx0
            for (c in 0 until dstCh) {
                val s0 = channelAdjusted[idx0 * dstCh + c].toDouble()
                val s1 = channelAdjusted[idx1 * dstCh + c].toDouble()
                out[f * dstCh + c] = (s0 + (s1 - s0) * frac).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return out
    }

    private fun writeShortsLittleEndian(shorts: ShortArray, out: BufferedOutputStream, scratch: ByteArray) {
        var idx = 0
        while (idx < shorts.size) {
            var pos = 0
            while (idx < shorts.size && pos + 1 < scratch.size) {
                val v = shorts[idx].toInt()
                scratch[pos++] = (v and 0xFF).toByte()
                scratch[pos++] = ((v ushr 8) and 0xFF).toByte()
                idx++
            }
            out.write(scratch, 0, pos)
        }
    }

    private fun applyEffectsToPcmInPlace(
        pcmFile: File,
        sampleRate: Int,
        channels: Int,
        fadeInMs: Long,
        fadeOutMs: Long,
        gain: Float
    ) {
        val totalBytes = pcmFile.length()
        val totalFrames = totalBytes / (2L * channels)
        if (totalFrames <= 0L) return

        val fadeInFrames = (fadeInMs * sampleRate) / 1000L
        val fadeOutFrames = (fadeOutMs * sampleRate) / 1000L
        val tempFile = File(pcmFile.parentFile, "fx_${pcmFile.name}")

        DataInputStream(BufferedInputStream(FileInputStream(pcmFile))).use { dis ->
            BufferedOutputStream(FileOutputStream(tempFile)).use { bos ->
                val buf = ByteArray(8192)
                var frameIndex = 0L
                while (true) {
                    val read = dis.read(buf)
                    if (read <= 0) break
                    val sampleCount = read / 2
                    for (s in 0 until sampleCount) {
                        val b0 = buf[s * 2].toInt() and 0xFF
                        val b1 = buf[s * 2 + 1].toInt()
                        val rawSample = ((b1 shl 8) or b0).toShort().toFloat()

                        val currentFrame = frameIndex + (s / channels)
                        var env = gain
                        if (fadeInFrames > 0L && currentFrame < fadeInFrames) {
                            env *= (currentFrame.toFloat() / fadeInFrames.toFloat()).coerceIn(0f, 1f)
                        }
                        if (fadeOutFrames > 0L && currentFrame >= totalFrames - fadeOutFrames) {
                            val rem = (totalFrames - currentFrame).coerceAtLeast(0L)
                            env *= (rem.toFloat() / fadeOutFrames.toFloat()).coerceIn(0f, 1f)
                        }

                        val scaled = (rawSample * env).roundToInt().coerceIn(-32768, 32767)
                        buf[s * 2] = (scaled and 0xFF).toByte()
                        buf[s * 2 + 1] = ((scaled ushr 8) and 0xFF).toByte()
                    }
                    bos.write(buf, 0, read)
                    frameIndex += sampleCount / channels
                }
            }
        }
        tempFile.copyTo(pcmFile, overwrite = true)
        tempFile.delete()
    }

    private fun appendPcmWithCrossfade(
        mergedPcm: File,
        nextPcm: File,
        sampleRate: Int,
        channels: Int,
        crossfadeMs: Long
    ): Long {
        val bytesPerFrame = 2 * channels
        if (!mergedPcm.exists() || mergedPcm.length() == 0L || crossfadeMs <= 0L) {
            BufferedOutputStream(FileOutputStream(mergedPcm, true), IO_BUFFER_SIZE).use { out ->
                BufferedInputStream(FileInputStream(nextPcm), IO_BUFFER_SIZE).use { input ->
                    input.copyTo(out, IO_BUFFER_SIZE)
                }
            }
            return mergedPcm.length() / bytesPerFrame
        }

        val overlapFrames = ((crossfadeMs * sampleRate) / 1000L).toInt()
        val prevFrames = (mergedPcm.length() / bytesPerFrame).toInt()
        val nextFrames = (nextPcm.length() / bytesPerFrame).toInt()
        val actualOverlap = minOf(overlapFrames, prevFrames / 2, nextFrames / 2)

        if (actualOverlap <= 0) {
            BufferedOutputStream(FileOutputStream(mergedPcm, true), IO_BUFFER_SIZE).use { out ->
                BufferedInputStream(FileInputStream(nextPcm), IO_BUFFER_SIZE).use { input ->
                    input.copyTo(out, IO_BUFFER_SIZE)
                }
            }
            return mergedPcm.length() / bytesPerFrame
        }

        val overlapBytes = actualOverlap * bytesPerFrame
        val tailOffset = mergedPcm.length() - overlapBytes
        val prevTail = ByteArray(overlapBytes)
        val nextHead = ByteArray(overlapBytes)

        RandomAccessFile(mergedPcm, "rw").use { raf ->
            raf.seek(tailOffset)
            raf.readFully(prevTail)

            FileInputStream(nextPcm).use { nextIn ->
                nextIn.read(nextHead)
                val mixed = ByteArray(overlapBytes)
                for (f in 0 until actualOverlap) {
                    val t = f.toFloat() / actualOverlap.toFloat()
                    val wPrev = 1f - t
                    val wNext = t
                    for (c in 0 until channels) {
                        val byteIdx = (f * channels + c) * 2
                        val sPrev = (((prevTail[byteIdx + 1].toInt()) shl 8) or (prevTail[byteIdx].toInt() and 0xFF)).toShort().toFloat()
                        val sNext = (((nextHead[byteIdx + 1].toInt()) shl 8) or (nextHead[byteIdx].toInt() and 0xFF)).toShort().toFloat()
                        val sum = (sPrev * wPrev + sNext * wNext).roundToInt().coerceIn(-32768, 32767)
                        mixed[byteIdx] = (sum and 0xFF).toByte()
                        mixed[byteIdx + 1] = ((sum ushr 8) and 0xFF).toByte()
                    }
                }
                raf.seek(tailOffset)
                raf.write(mixed)
                raf.seek(raf.length())
                val restBuf = ByteArray(16384)
                while (true) {
                    val read = nextIn.read(restBuf)
                    if (read <= 0) break
                    raf.write(restBuf, 0, read)
                }
            }
        }
        return mergedPcm.length() / bytesPerFrame
    }

    private fun encodePcmFile(
        pcmFile: File,
        outFile: File,
        sampleRate: Int,
        channels: Int,
        bitrateBps: Int,
        format: OutputFormat,
        onProgress: (Float) -> Unit
    ) {
        if (format == OutputFormat.WAV_PCM) {
            writeWavFromPcm(pcmFile, outFile, sampleRate, channels, onProgress)
            return
        }

        val muxerFormat = when (format) {
            OutputFormat.M4A_AAC,
            OutputFormat.M4B_AAC,
            OutputFormat.M4C_AAC,
            OutputFormat.M4D_AAC,
            OutputFormat.MP4_AAC -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            OutputFormat.OGG_OPUS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                } else {
                    throw IllegalStateException("OGG Opus encoding requires Android 10 (API 29) or higher.")
                }
            }
            else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        }

        val encoderRate = if (format == OutputFormat.OGG_OPUS) 48_000 else sampleRate
        val effectivePcmFile = if (encoderRate != sampleRate) {
            resamplePcmFile(pcmFile, sampleRate, encoderRate, channels)
        } else {
            pcmFile
        }

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val mediaFormat = MediaFormat.createAudioFormat(format.codecMime, encoderRate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                if (format.codecMime == "audio/mp4a-latm") {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }

            codec = MediaCodec.createEncoderByType(format.codecMime)
            codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(outFile.absolutePath, muxerFormat)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()
            val totalBytes = max(1L, effectivePcmFile.length())
            var bytesRead = 0L
            var ptsUs = 0L
            var inputDone = false
            var outputDone = false
            val bytesPerFrame = 2 * channels

            BufferedInputStream(FileInputStream(effectivePcmFile)).use { bis ->
                val chunk = ByteArray(4096)
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val maxRead = min(chunk.size, inBuf.remaining())
                            val read = bis.read(chunk, 0, maxRead)
                            if (read <= 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.put(chunk, 0, read)
                                codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                                val frames = read / bytesPerFrame
                                ptsUs += (frames * 1_000_000L) / encoderRate
                                bytesRead += read
                                onProgress((bytesRead.toFloat() / totalBytes).coerceIn(0f, 0.99f))
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0) {
                                if (muxerStarted && trackIndex >= 0) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            runCatching {
                if (muxerStarted) muxer?.stop()
                muxer?.release()
            }
            if (effectivePcmFile != pcmFile) {
                effectivePcmFile.delete()
            }
        }
        onProgress(1f)
    }

    private fun resamplePcmFile(srcFile: File, srcRate: Int, dstRate: Int, channels: Int): File {
        val dstFile = File(srcFile.parentFile, "resamp_${System.currentTimeMillis()}.raw")
        val bytesPerFrame = 2 * channels.coerceAtLeast(1)
        val chunkFrames = 8192
        val inBuffer = ByteArray(chunkFrames * bytesPerFrame)
        val scratchOut = ByteArray(16384)
        var remainderBytes = 0

        BufferedInputStream(FileInputStream(srcFile), IO_BUFFER_SIZE).use { bis ->
            BufferedOutputStream(FileOutputStream(dstFile), IO_BUFFER_SIZE).use { bos ->
                while (true) {
                    val read = bis.read(inBuffer, remainderBytes, inBuffer.size - remainderBytes)
                    if (read <= 0 && remainderBytes == 0) break
                    val totalBytes = remainderBytes + max(0, read)
                    val completeFrames = totalBytes / bytesPerFrame
                    val usableBytes = completeFrames * bytesPerFrame
                    if (usableBytes > 0) {
                        val totalShorts = usableBytes / 2
                        val srcShorts = ShortArray(totalShorts) { i ->
                            (((inBuffer[i * 2 + 1].toInt()) shl 8) or (inBuffer[i * 2].toInt() and 0xFF)).toShort()
                        }
                        val resampled = convertChannelsAndResample(srcShorts, srcRate, channels, dstRate, channels)
                        writeShortsLittleEndian(resampled, bos, scratchOut)
                    }
                    remainderBytes = totalBytes - usableBytes
                    if (remainderBytes > 0 && usableBytes > 0) {
                        System.arraycopy(inBuffer, usableBytes, inBuffer, 0, remainderBytes)
                    }
                    if (read <= 0) break
                }
            }
        }
        return dstFile
    }

    private fun writeWavFromPcm(
        pcmFile: File,
        outFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit
    ) {
        val dataSize = pcmFile.length()
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2

        DataOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { out ->
            out.writeBytes("RIFF")
            out.writeInt(Integer.reverseBytes((36 + dataSize).toInt()))
            out.writeBytes("WAVE")
            out.writeBytes("fmt ")
            out.writeInt(Integer.reverseBytes(16))
            out.writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            out.writeShort(java.lang.Short.reverseBytes(channels.toShort()).toInt())
            out.writeInt(Integer.reverseBytes(sampleRate))
            out.writeInt(Integer.reverseBytes(byteRate))
            out.writeShort(java.lang.Short.reverseBytes(blockAlign.toShort()).toInt())
            out.writeShort(java.lang.Short.reverseBytes(16.toShort()).toInt())
            out.writeBytes("data")
            out.writeInt(Integer.reverseBytes(dataSize.toInt()))

            BufferedInputStream(FileInputStream(pcmFile)).use { input ->
                val buf = ByteArray(16384)
                var copied = 0L
                val total = max(1L, dataSize)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    copied += read
                    onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }
        onProgress(1f)
    }

    private fun saveExportedFile(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        formatLabel: String,
        durationMs: Long,
        operationType: OperationType
    ): ExportedAudio {
        val exportsDir = File(context.filesDir, "exports").apply { mkdirs() }
        val uniqueName = ensureUniqueFileName(exportsDir, fileName)
        val internalTarget = File(exportsDir, uniqueName)
        sourceFile.copyTo(internalTarget, overwrite = true)

        var mediaStoreUri: String? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, uniqueName)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/MP3 Cutter")
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                if (itemUri != null) {
                    resolver.openOutputStream(itemUri)?.use { out ->
                        BufferedInputStream(internalTarget.inputStream(), IO_BUFFER_SIZE).use { input ->
                            input.copyTo(out, IO_BUFFER_SIZE)
                        }
                    }
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    resolver.update(itemUri, values, null, null)
                    mediaStoreUri = itemUri.toString()
                }
            }
        }

        return ExportedAudio(
            id = UUID.randomUUID().toString(),
            fileName = uniqueName,
            internalFilePath = internalTarget.absolutePath,
            mediaStoreUri = mediaStoreUri,
            formatLabel = formatLabel,
            mimeType = mimeType,
            durationMs = durationMs,
            sizeBytes = internalTarget.length(),
            createdAtMs = System.currentTimeMillis(),
            operationType = operationType
        )
    }

    private fun ensureUniqueFileName(dir: File, desired: String): String {
        if (!File(dir, desired).exists()) return desired
        val dotIdx = desired.lastIndexOf('.')
        val base = if (dotIdx > 0) desired.substring(0, dotIdx) else desired
        val ext = if (dotIdx > 0) desired.substring(dotIdx) else ""
        var counter = 1
        while (File(dir, "${base}_$counter$ext").exists()) {
            counter++
        }
        return "${base}_$counter$ext"
    }

    private fun copyUriToTempFile(context: Context, uri: Uri, tempName: String): File {
        val tempFile = File(context.cacheDir, tempName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedOutputStream(FileOutputStream(tempFile), IO_BUFFER_SIZE).use { output ->
                input.copyTo(output, IO_BUFFER_SIZE)
            }
        } ?: throw IllegalStateException("Unable to read selected audio file.")
        return tempFile
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return cleaned.ifBlank { "audio_${System.currentTimeMillis()}" }
    }

    private fun guessMimeFromName(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "mp3", "mp2", "mp1" -> "audio/mpeg"
            "m4a", "m4b", "m4c", "m4d", "m4r", "m4p", "mp4", "alac" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav", "w64" -> "audio/wav"
            "wv" -> "audio/x-wavpack"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "wma", "asf" -> "audio/x-ms-wma"
            "amr", "amrnb" -> "audio/amr"
            "awb", "amrwb" -> "audio/amr-wb"
            "3gp", "3g2", "3ga" -> "audio/3gpp"
            "aiff", "aif", "aifc" -> "audio/aiff"
            "au", "snd" -> "audio/basic"
            "caf" -> "audio/x-caf"
            "ac3" -> "audio/ac3"
            "eac3" -> "audio/eac3"
            "tta" -> "audio/x-tta"
            "mka" -> "audio/x-matroska"
            "webm" -> "audio/webm"
            "ape", "tak", "mpc", "shn", "dsf", "dff", "mov" -> "audio/*"
            else -> "audio/*"
        }

    private fun mimeToExtension(mime: String): String =
        when {
            mime.contains("mpeg-L2") -> "mp2"
            mime.contains("mpeg") -> "mp3"
            mime.contains("aac") -> "aac"
            mime.contains("mp4") -> "m4a"
            mime.contains("w64") -> "w64"
            mime.contains("wavpack") -> "wv"
            mime.contains("wav") || mime.contains("wave") -> "wav"
            mime.contains("opus") -> "opus"
            mime.contains("ogg") -> "ogg"
            mime.contains("flac") -> "flac"
            mime.contains("wma") -> "wma"
            mime.contains("amr-wb") -> "awb"
            mime.contains("amr") -> "amr"
            mime.contains("3gpp") -> "3gp"
            mime.contains("aiff") -> "aiff"
            mime.contains("basic") -> "au"
            mime.contains("caf") -> "caf"
            mime.contains("eac3") -> "eac3"
            mime.contains("ac3") -> "ac3"
            mime.contains("tta") -> "tta"
            mime.contains("matroska") -> "mka"
            mime.contains("webm") -> "webm"
            else -> "m4a"
        }
}
