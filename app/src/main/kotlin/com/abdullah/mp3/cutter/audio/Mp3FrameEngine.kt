package com.abdullah.mp3.cutter.audio

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.min

/**
 * Pure-Kotlin MPEG-1 / MPEG-2 / MPEG-2.5 Audio frame parser for lossless MP3 cutting,
 * splitting, and merging without re-encoding.
 */
object Mp3FrameEngine {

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

    fun parseFrameHeader(bytes: ByteArray, offset: Int): Mp3FrameHeader? {
        if (offset + 4 > bytes.size) return null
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

    private fun computeAudioBounds(data: ByteArray): Pair<Int, Int> {
        var start = 0
        if (data.size >= 10 && data[0] == 'I'.code.toByte() && data[1] == 'D'.code.toByte() && data[2] == '3'.code.toByte()) {
            val flags = data[5].toInt() and 0xFF
            val size = ((data[6].toInt() and 0x7F) shl 21) or
                ((data[7].toInt() and 0x7F) shl 14) or
                ((data[8].toInt() and 0x7F) shl 7) or
                (data[9].toInt() and 0x7F)
            val footerSize = if ((flags and 0x10) != 0) 10 else 0
            start = min(data.size, 10 + size + footerSize)
        }
        var end = data.size
        if (end >= 128 &&
            data[end - 128] == 'T'.code.toByte() &&
            data[end - 127] == 'A'.code.toByte() &&
            data[end - 126] == 'G'.code.toByte()
        ) {
            end -= 128
        }
        return start to end
    }

    private fun isXingOrInfoFrame(data: ByteArray, offset: Int, frameSize: Int): Boolean {
        val searchEnd = min(data.size, offset + min(frameSize, 64))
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

    fun inspectMp3(file: File): Mp3Metadata? {
        val data = FileInputStream(file).use { it.readBytes() }
        val (start, end) = computeAudioBounds(data)
        var pos = start
        var totalMs = 0.0
        var firstHeader: Mp3FrameHeader? = null
        var totalBitrate = 0L
        var frames = 0

        while (pos + 4 <= end) {
            val header = parseFrameHeader(data, pos)
            if (header != null && pos + header.frameSize <= end) {
                val nextPos = pos + header.frameSize
                val validChain = nextPos + 4 > end || parseFrameHeader(data, nextPos) != null
                if (validChain) {
                    if (frames == 0 && isXingOrInfoFrame(data, pos, header.frameSize)) {
                        pos = nextPos
                        continue
                    }
                    if (firstHeader == null) firstHeader = header
                    totalMs += header.durationMs
                    totalBitrate += header.bitrateBps
                    frames++
                    pos = nextPos
                    continue
                }
            }
            pos++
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
        val data = FileInputStream(inputFile).use { it.readBytes() }
        val (boundStart, boundEnd) = computeAudioBounds(data)
        var pos = boundStart
        var currentMs = 0.0
        var exportedMs = 0.0
        var firstAudioFrame = true

        FileOutputStream(outputFile).use { out ->
            while (pos + 4 <= boundEnd) {
                val header = parseFrameHeader(data, pos)
                if (header != null && pos + header.frameSize <= boundEnd) {
                    val nextPos = pos + header.frameSize
                    val validChain = nextPos + 4 > boundEnd || parseFrameHeader(data, nextPos) != null
                    if (validChain) {
                        if (firstAudioFrame && isXingOrInfoFrame(data, pos, header.frameSize)) {
                            firstAudioFrame = false
                            pos = nextPos
                            continue
                        }
                        firstAudioFrame = false
                        val frameStartMs = currentMs
                        val frameEndMs = currentMs + header.durationMs
                        if (frameEndMs > startMs && frameStartMs < endMs) {
                            out.write(data, pos, header.frameSize)
                            exportedMs += header.durationMs
                        }
                        currentMs = frameEndMs
                        pos = nextPos
                        if (currentMs >= endMs) {
                            onProgress(1f)
                            break
                        }
                        onProgress(((pos - boundStart).toFloat() / (boundEnd - boundStart).coerceAtLeast(1)).coerceIn(0f, 0.99f))
                        continue
                    }
                }
                pos++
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
        val data = FileInputStream(inputFile).use { it.readBytes() }
        val (boundStart, boundEnd) = computeAudioBounds(data)
        var pos = boundStart
        var currentMs = 0.0
        var exportedMs = 0.0
        var firstAudioFrame = true

        FileOutputStream(outputFile).use { out ->
            while (pos + 4 <= boundEnd) {
                val header = parseFrameHeader(data, pos)
                if (header != null && pos + header.frameSize <= boundEnd) {
                    val nextPos = pos + header.frameSize
                    val validChain = nextPos + 4 > boundEnd || parseFrameHeader(data, nextPos) != null
                    if (validChain) {
                        if (firstAudioFrame && isXingOrInfoFrame(data, pos, header.frameSize)) {
                            firstAudioFrame = false
                            pos = nextPos
                            continue
                        }
                        firstAudioFrame = false
                        val frameStartMs = currentMs
                        val frameEndMs = currentMs + header.durationMs
                        val shouldKeep = sortedRanges.any { (kStart, kEnd) ->
                            frameEndMs > kStart && frameStartMs < kEnd
                        }
                        if (shouldKeep) {
                            out.write(data, pos, header.frameSize)
                            exportedMs += header.durationMs
                        }
                        currentMs = frameEndMs
                        pos = nextPos
                        if (currentMs >= maxEndMs) {
                            onProgress(1f)
                            break
                        }
                        onProgress(((pos - boundStart).toFloat() / (boundEnd - boundStart).coerceAtLeast(1)).coerceIn(0f, 0.99f))
                        continue
                    }
                }
                pos++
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
        val data = FileInputStream(inputFile).use { it.readBytes() }
        val (boundStart, boundEnd) = computeAudioBounds(data)
        val streams: List<OutputStream> = outputFiles.map { FileOutputStream(it) }
        val durations = DoubleArray(rangesMs.size)

        try {
            var pos = boundStart
            var currentMs = 0.0
            var firstAudioFrame = true

            while (pos + 4 <= boundEnd) {
                val header = parseFrameHeader(data, pos)
                if (header != null && pos + header.frameSize <= boundEnd) {
                    val nextPos = pos + header.frameSize
                    val validChain = nextPos + 4 > boundEnd || parseFrameHeader(data, nextPos) != null
                    if (validChain) {
                        if (firstAudioFrame && isXingOrInfoFrame(data, pos, header.frameSize)) {
                            firstAudioFrame = false
                            pos = nextPos
                            continue
                        }
                        firstAudioFrame = false
                        val frameStart = currentMs
                        val frameEnd = currentMs + header.durationMs

                        for (idx in rangesMs.indices) {
                            val (rStart, rEnd) = rangesMs[idx]
                            if (frameEnd > rStart && frameStart < rEnd) {
                                streams[idx].write(data, pos, header.frameSize)
                                durations[idx] += header.durationMs
                            }
                        }

                        currentMs = frameEnd
                        pos = nextPos
                        onProgress(((pos - boundStart).toFloat() / (boundEnd - boundStart).coerceAtLeast(1)).coerceIn(0f, 0.99f))
                        continue
                    }
                }
                pos++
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
            val meta = inspectMp3(file) ?: return false
            if (refRate == -1) {
                refRate = meta.sampleRate
                refChannels = meta.channelCount
            } else if (meta.sampleRate != refRate || meta.channelCount != refChannels) {
                return false
            }
        }
        return true
    }

    fun mergeMp3Lossless(
        inputFiles: List<File>,
        outputFile: File,
        onProgress: (Float) -> Unit
    ): Long {
        var totalDurationMs = 0.0
        FileOutputStream(outputFile).use { out ->
            inputFiles.forEachIndexed { index, file ->
                val data = FileInputStream(file).use { it.readBytes() }
                val (boundStart, boundEnd) = computeAudioBounds(data)
                var pos = boundStart
                var firstAudioFrame = true

                while (pos + 4 <= boundEnd) {
                    val header = parseFrameHeader(data, pos)
                    if (header != null && pos + header.frameSize <= boundEnd) {
                        val nextPos = pos + header.frameSize
                        val validChain = nextPos + 4 > boundEnd || parseFrameHeader(data, nextPos) != null
                        if (validChain) {
                            if (firstAudioFrame && isXingOrInfoFrame(data, pos, header.frameSize)) {
                                firstAudioFrame = false
                                pos = nextPos
                                continue
                            }
                            firstAudioFrame = false
                            out.write(data, pos, header.frameSize)
                            totalDurationMs += header.durationMs
                            pos = nextPos
                            continue
                        }
                    }
                    pos++
                }
                onProgress((index + 1).toFloat() / inputFiles.size.toFloat())
            }
        }
        return totalDurationMs.toLong()
    }
}
