package com.abdullah.mp3.cutter.audio

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * Pure-Kotlin MPEG-1 / MPEG-2 / MPEG-2.5 Audio frame parser for lossless MP3 cutting,
 * splitting, and merging without re-encoding, using bounded streaming I/O so large files
 * never exhaust memory.
 */
object Mp3FrameEngine {

    private const val STREAM_BUFFER_SIZE = 65_536
    private const val FRAME_GUARD_BYTES = 4_096
    private const val PROGRESS_INTERVAL_MS = 150L

    data class Mp3FrameHeader(
        val versionId: Int,       // 0=2.5, 2=2, 3=1
        val layer: Int,           // 1=III, 2=II, 3=I
        val bitrateBps: Int,
        val sampleRate: Int,
        val padding: Int,
        val channelMode: Int,     // 3=Mono, others=Stereo/Dual
        val frameSize: Int,
        val samplesPerFrame: Int
    ) {
        val durationMs: Double
            get() = (samplesPerFrame.toDouble() * 1000.0) / sampleRate.toDouble()
        val channelCount: Int
            get() = if (channelMode == 3) 1 else 2
    }

    data class Mp3Metadata(
        val durationMs: Long,
        val sampleRate: Int,
        val channelCount: Int,
        val bitrateBps: Int,
        val frameCount: Int
    )

    private val bitrateV1L1 = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0)
    private val bitrateV1L2 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0)
    private val bitrateV1L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val bitrateV2L1 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0)
    private val bitrateV2L23 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

    private val sampleRatesV1 = intArrayOf(44100, 48000, 32000, 0)
    private val sampleRatesV2 = intArrayOf(22050, 24000, 16000, 0)
    private val sampleRatesV25 = intArrayOf(11025, 12000, 8000, 0)

    fun parseFrameHeader(bytes: ByteArray, offset: Int, limit: Int = bytes.size): Mp3FrameHeader? {
        if (offset + 4 > limit) return null
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF

        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null

        val versionId = (b1 ushr 3) and 0x03
        val layer = (b1 ushr 1) and 0x03
        val bitrateIndex = (b2 ushr 4) and 0x0F
        val sampleRateIndex = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01
        val channelMode = (b3 ushr 6) and 0x03

        if (versionId == 1 || layer == 0 || bitrateIndex == 0 || bitrateIndex == 15 || sampleRateIndex == 3) {
            return null
        }

        val sampleRate = when (versionId) {
            3 -> sampleRatesV1[sampleRateIndex]
            2 -> sampleRatesV2[sampleRateIndex]
            0 -> sampleRatesV25[sampleRateIndex]
            else -> 0
        }
        if (sampleRate == 0) return null

        val bitrateKbps = when {
            versionId == 3 && layer == 3 -> bitrateV1L1[bitrateIndex]
            versionId == 3 && layer == 2 -> bitrateV1L2[bitrateIndex]
            versionId == 3 && layer == 1 -> bitrateV1L3[bitrateIndex]
            versionId != 3 && layer == 3 -> bitrateV2L1[bitrateIndex]
            else -> bitrateV2L23[bitrateIndex]
        }
        if (bitrateKbps <= 0) return null
        val bitrateBps = bitrateKbps * 1000

        val samplesPerFrame = when {
            layer == 3 -> 384
            layer == 2 -> 1152
            versionId == 3 && layer == 1 -> 1152
            else -> 576
        }

        val frameSize = when {
            layer == 3 -> ((12 * bitrateBps / sampleRate) + padding) * 4
            versionId == 3 -> ((144 * bitrateBps) / sampleRate) + padding
            else -> ((72 * bitrateBps) / sampleRate) + padding
        }

        if (frameSize < 4) return null

        return Mp3FrameHeader(
            versionId = versionId,
            layer = layer,
            bitrateBps = bitrateBps,
            sampleRate = sampleRate,
            padding = padding,
            channelMode = channelMode,
            frameSize = frameSize,
            samplesPerFrame = samplesPerFrame
        )
    }

    private fun computeAudioBounds(raf: RandomAccessFile, fileLen: Long): Pair<Long, Long> {
        var start = 0L
        if (fileLen >= 10L) {
            val id3Header = ByteArray(10)
            raf.seek(0L)
            if (raf.read(id3Header) == 10 &&
                id3Header[0] == 'I'.code.toByte() &&
                id3Header[1] == 'D'.code.toByte() &&
                id3Header[2] == '3'.code.toByte()
            ) {
                val flags = id3Header[5].toInt() and 0xFF
                val size = ((id3Header[6].toInt() and 0x7F) shl 21) or
                    ((id3Header[7].toInt() and 0x7F) shl 14) or
                    ((id3Header[8].toInt() and 0x7F) shl 7) or
                    (id3Header[9].toInt() and 0x7F)
                val footerSize = if ((flags and 0x10) != 0) 10L else 0L
                start = min(fileLen, 10L + size.toLong() + footerSize)
            }
        }
        var end = fileLen
        if (end - start >= 128L) {
            val tagHeader = ByteArray(3)
            raf.seek(end - 128L)
            if (raf.read(tagHeader) == 3 &&
                tagHeader[0] == 'T'.code.toByte() &&
                tagHeader[1] == 'A'.code.toByte() &&
                tagHeader[2] == 'G'.code.toByte()
            ) {
                end -= 128L
            }
        }
        return start to end
    }

    private fun isXingOrInfoFrame(data: ByteArray, offset: Int, frameSize: Int, limit: Int): Boolean {
        val searchEnd = min(limit, offset + min(frameSize, 64))
        for (i in offset until (searchEnd - 3)) {
            val s0 = data[i].toInt().toChar()
            val s1 = data[i + 1].toInt().toChar()
            val s2 = data[i + 2].toInt().toChar()
            val s3 = data[i + 3].toInt().toChar()
            if ((s0 == 'X' && s1 == 'i' && s2 == 'n' && s3 == 'g') ||
                (s0 == 'I' && s1 == 'n' && s2 == 'f' && s3 == 'o')
            ) {
                return true
            }
        }
        return false
    }

    private inline fun streamMp3Frames(
        file: File,
        crossinline onProgress: (Float) -> Unit = {},
        crossinline onFrame: (buffer: ByteArray, offset: Int, header: Mp3FrameHeader) -> Boolean
    ) {
        if (!file.exists()) return
        RandomAccessFile(file, "r").use { raf ->
            val fileLen = raf.length()
            val (boundStart, boundEnd) = computeAudioBounds(raf, fileLen)
            if (boundEnd - boundStart < 4L) return

            raf.seek(boundStart)
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var buffered = 0
            var pos = 0
            var bytesRemaining = boundEnd - boundStart
            var eofReached = false
            var firstAudioFrame = true
            val spanBytes = (boundEnd - boundStart).coerceAtLeast(1L)
            var absoluteConsumed = 0L
            var lastReportedPct = -1
            var lastReportedTime = 0L

            while (true) {
                if (!eofReached && buffered - pos < FRAME_GUARD_BYTES) {
                    val leftover = buffered - pos
                    if (leftover > 0 && pos > 0) {
                        System.arraycopy(buffer, pos, buffer, 0, leftover)
                    }
                    buffered = leftover
                    pos = 0
                    while (buffered < buffer.size && bytesRemaining > 0L) {
                        val toRead = min(buffer.size - buffered, bytesRemaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        val read = raf.read(buffer, buffered, toRead)
                        if (read <= 0) {
                            bytesRemaining = 0L
                            break
                        }
                        buffered += read
                        bytesRemaining -= read.toLong()
                    }
                    if (bytesRemaining <= 0L) {
                        eofReached = true
                    }
                }

                if (pos + 4 > buffered) break
                if (!eofReached && buffered - pos < FRAME_GUARD_BYTES) continue

                val header = parseFrameHeader(buffer, pos, buffered)
                if (header != null && pos + header.frameSize <= buffered) {
                    val nextPos = pos + header.frameSize
                    val validChain = (eofReached && nextPos + 4 > buffered) ||
                        parseFrameHeader(buffer, nextPos, buffered) != null
                    if (validChain) {
                        if (firstAudioFrame && isXingOrInfoFrame(buffer, pos, header.frameSize, buffered)) {
                            firstAudioFrame = false
                            pos = nextPos
                            absoluteConsumed += header.frameSize
                            continue
                        }
                        firstAudioFrame = false
                        val keepGoing = onFrame(buffer, pos, header)
                        pos = nextPos
                        absoluteConsumed += header.frameSize

                        val frac = (absoluteConsumed.toFloat() / spanBytes.toFloat()).coerceIn(0f, 0.99f)
                        val pct = (frac * 100f).toInt()
                        val now = System.currentTimeMillis()
                        if (pct != lastReportedPct && now - lastReportedTime >= PROGRESS_INTERVAL_MS) {
                            lastReportedPct = pct
                            lastReportedTime = now
                            onProgress(frac)
                        }

                        if (!keepGoing) break
                        continue
                    }
                }
                pos++
                absoluteConsumed++
            }
        }
    }

    fun inspectMp3(file: File): Mp3Metadata? {
        var totalMs = 0.0
        var firstHeader: Mp3FrameHeader? = null
        var totalBitrate = 0L
        var frames = 0

        streamMp3Frames(file) { _, _, header ->
            if (firstHeader == null) firstHeader = header
            totalMs += header.durationMs
            totalBitrate += header.bitrateBps
            frames++
            true
        }

        val header = firstHeader ?: return null
        return Mp3Metadata(
            durationMs = totalMs.toLong(),
            sampleRate = header.sampleRate,
            channelCount = header.channelCount,
            bitrateBps = if (frames > 0) (totalBitrate / frames).toInt() else header.bitrateBps,
            frameCount = frames
        )
    }

    fun cutMp3Lossless(
        inputFile: File,
        outputFile: File,
        startMs: Long,
        endMs: Long,
        onProgress: (Float) -> Unit
    ): Long {
        var currentMs = 0.0
        var exportedMs = 0.0

        BufferedOutputStream(FileOutputStream(outputFile), STREAM_BUFFER_SIZE).use { out ->
            streamMp3Frames(inputFile, onProgress = onProgress) { buffer, offset, header ->
                val frameStartMs = currentMs
                val frameEndMs = currentMs + header.durationMs
                if (frameEndMs > startMs && frameStartMs < endMs) {
                    out.write(buffer, offset, header.frameSize)
                    exportedMs += header.durationMs
                }
                currentMs = frameEndMs
                currentMs < endMs
            }
        }
        onProgress(1f)
        return exportedMs.toLong()
    }

    fun cutOutMp3Lossless(
        inputFile: File,
        outputFile: File,
        keepRangesMs: List<Pair<Long, Long>>,
        onProgress: (Float) -> Unit
    ): Long {
        if (keepRangesMs.isEmpty()) return 0L
        val sortedRanges = keepRangesMs.sortedBy { it.first }
        val maxEndMs = sortedRanges.maxOf { it.second }
        var currentMs = 0.0
        var exportedMs = 0.0

        BufferedOutputStream(FileOutputStream(outputFile), STREAM_BUFFER_SIZE).use { out ->
            streamMp3Frames(inputFile, onProgress = onProgress) { buffer, offset, header ->
                val frameStartMs = currentMs
                val frameEndMs = currentMs + header.durationMs
                val shouldKeep = sortedRanges.any { (kStart, kEnd) ->
                    frameEndMs > kStart && frameStartMs < kEnd
                }
                if (shouldKeep) {
                    out.write(buffer, offset, header.frameSize)
                    exportedMs += header.durationMs
                }
                currentMs = frameEndMs
                currentMs < maxEndMs
            }
        }
        onProgress(1f)
        return exportedMs.toLong()
    }

    fun splitMp3Lossless(
        inputFile: File,
        rangesMs: List<Pair<Long, Long>>,
        outputFiles: List<File>,
        onProgress: (Float) -> Unit
    ): List<Long> {
        require(rangesMs.size == outputFiles.size)
        val streams: List<OutputStream> = outputFiles.map {
            BufferedOutputStream(FileOutputStream(it), STREAM_BUFFER_SIZE)
        }
        val durations = DoubleArray(rangesMs.size)
        val maxEndMs = rangesMs.maxOfOrNull { it.second } ?: 0L

        try {
            var currentMs = 0.0
            streamMp3Frames(inputFile, onProgress = onProgress) { buffer, offset, header ->
                val frameStart = currentMs
                val frameEnd = currentMs + header.durationMs

                for (idx in rangesMs.indices) {
                    val (rStart, rEnd) = rangesMs[idx]
                    if (frameEnd > rStart && frameStart < rEnd) {
                        streams[idx].write(buffer, offset, header.frameSize)
                        durations[idx] += header.durationMs
                    }
                }

                currentMs = frameEnd
                currentMs < maxEndMs
            }
        } finally {
            streams.forEach { runCatching { it.close() } }
        }
        onProgress(1f)
        return durations.map { it.toLong() }
    }

    /**
     * Checks if all MP3 files share the same sampleRate and channelCount so they can be merged
     * losslessly frame-by-frame without re-encoding.
     */
    fun canMergeLosslessly(files: List<File>): Boolean {
        if (files.isEmpty()) return false
        var refRate = -1
        var refChannels = -1
        for (file in files) {
            val meta = inspectFirstFrame(file) ?: return false
            if (refRate == -1) {
                refRate = meta.sampleRate
                refChannels = meta.channelCount
            } else if (meta.sampleRate != refRate || meta.channelCount != refChannels) {
                return false
            }
        }
        return true
    }

    private fun inspectFirstFrame(file: File): Mp3FrameHeader? {
        var firstHeader: Mp3FrameHeader? = null
        streamMp3Frames(file) { _, _, header ->
            firstHeader = header
            false
        }
        return firstHeader
    }

    fun mergeMp3Lossless(
        inputFiles: List<File>,
        outputFile: File,
        onProgress: (Float) -> Unit
    ): Long {
        var totalDurationMs = 0.0
        val totalFiles = inputFiles.size.coerceAtLeast(1)
        BufferedOutputStream(FileOutputStream(outputFile), STREAM_BUFFER_SIZE).use { out ->
            inputFiles.forEachIndexed { index, file ->
                val baseFrac = index.toFloat() / totalFiles.toFloat()
                val spanFrac = 1f / totalFiles.toFloat()
                streamMp3Frames(
                    file,
                    onProgress = { fileFrac ->
                        onProgress((baseFrac + fileFrac * spanFrac).coerceIn(0f, 0.99f))
                    }
                ) { buffer, offset, header ->
                    out.write(buffer, offset, header.frameSize)
                    totalDurationMs += header.durationMs
                    true
                }
                onProgress(((index + 1).toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f))
            }
        }
        onProgress(1f)
        return totalDurationMs.toLong()
    }
}
