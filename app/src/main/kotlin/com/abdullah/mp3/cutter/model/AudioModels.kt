package com.abdullah.mp3.cutter.model

import android.net.Uri
import android.os.Build

enum class OutputFormat(
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val codecMime: String,
    val badge: String,
    val description: String,
    val supportsBitrate: Boolean,
    val minApiLevel: Int = 21
) {
    MP3(
        displayName = "MP3",
        extension = "mp3",
        mimeType = "audio/mpeg",
        codecMime = "audio/mpeg",
        badge = "ABR / VBR / CBR",
        description = "Native FFmpeg + LAME MP3 encoding (ABR, VBR, CBR) and lossless cut/split/merge",
        supportsBitrate = true
    ),
    M4A_AAC(
        displayName = "M4A (AAC)",
        extension = "m4a",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        badge = "UNIVERSAL",
        description = "High-efficiency AAC audio in MP4 container",
        supportsBitrate = true
    ),
    WAV_PCM(
        displayName = "WAV (PCM)",
        extension = "wav",
        mimeType = "audio/wav",
        codecMime = "audio/raw",
        badge = "LOSSLESS",
        description = "Uncompressed 16-bit studio PCM waveform",
        supportsBitrate = false
    ),
    OGG_OPUS(
        displayName = "OGG (Opus)",
        extension = "ogg",
        mimeType = "audio/ogg",
        codecMime = "audio/opus",
        badge = "MODERN",
        description = "Compact high-clarity Opus stream in OGG container",
        supportsBitrate = true,
        minApiLevel = Build.VERSION_CODES.Q
    );

    companion object {
        fun converterTargets(): List<OutputFormat> = listOf(MP3, M4A_AAC, WAV_PCM, OGG_OPUS)
    }
}

enum class Mp3BitrateMode(val nativeCode: Int, val label: String, val description: String) {
    ABR(0, "ABR", "Average Bitrate (16–320 kbps)"),
    VBR(1, "VBR", "Variable Bitrate (V0–V9, ~16–320 kbps)"),
    CBR(2, "CBR", "Constant Bitrate (8–320 kbps)")
}

enum class VbrQualityOption(val level: Int, val label: String, val rangeNote: String) {
    V0(0, "V0 (~245k)", "220–260 kbps (peak 320)"),
    V1(1, "V1 (~225k)", "190–250 kbps"),
    V2(2, "V2 (~190k)", "170–210 kbps (Recommended)"),
    V3(3, "V3 (~175k)", "150–195 kbps"),
    V4(4, "V4 (~165k)", "140–185 kbps"),
    V5(5, "V5 (~130k)", "120–150 kbps"),
    V6(6, "V6 (~115k)", "100–130 kbps"),
    V7(7, "V7 (~100k)", "80–120 kbps"),
    V8(8, "V8 (~85k)", "70–105 kbps"),
    V9(9, "V9 (~16–65k)", "Ultra-compact / Speech")
}

object Mp3EncodingSpecs {
    val abrPresetsKbps = listOf(16, 24, 32, 48, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    val cbrMpeg1Kbps = listOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    val cbrMpeg2Kbps = listOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
    val cbrAllKbps = listOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 192, 224, 256, 320)

    val supportedInputExtensions = listOf(
        "OGG", "OPUS", "M4A", "AAC", "FLAC", "WMA", "WAV", "AMR", "WV",
        "MP3", "MP2", "AC3", "ALAC", "AIFF", "APE", "TTA", "3GP", "WEBM"
    )

    fun validCbrBitratesForSampleRate(sampleRateHz: Int): List<Int> = when {
        sampleRateHz <= 0 -> cbrAllKbps
        sampleRateHz >= 32_000 -> cbrMpeg1Kbps
        else -> cbrMpeg2Kbps
    }

    fun validAbrRangeForSampleRate(sampleRateHz: Int): IntRange = when {
        sampleRateHz <= 0 -> 16..320
        sampleRateHz >= 32_000 -> 32..320
        else -> 16..160
    }
}

enum class BitrateOption(val bps: Int, val label: String) {
    KBPS_128(128_000, "128 kbps"),
    KBPS_192(192_000, "192 kbps"),
    KBPS_256(256_000, "256 kbps"),
    KBPS_320(320_000, "320 kbps")
}

enum class SampleRateOption(val hz: Int, val label: String, val standard: String = "MPEG-1") {
    AUTO(0, "Auto", "Source"),
    HZ_8000(8_000, "8 kHz", "MPEG-2.5"),
    HZ_11025(11_025, "11.025 kHz", "MPEG-2.5"),
    HZ_12000(12_000, "12 kHz", "MPEG-2.5"),
    HZ_16000(16_000, "16 kHz", "MPEG-2"),
    HZ_22050(22_050, "22.05 kHz", "MPEG-2"),
    HZ_24000(24_000, "24 kHz", "MPEG-2"),
    HZ_32000(32_000, "32 kHz", "MPEG-1"),
    HZ_44100(44_100, "44.1 kHz", "MPEG-1"),
    HZ_48000(48_000, "48 kHz", "MPEG-1")
}

enum class OperationType(val label: String) {
    CUT("Cut"),
    MERGE("Merged"),
    SPLIT("Split"),
    CONVERT("Converted")
}

enum class SplitMode {
    EQUAL_PARTS,
    FIXED_INTERVAL,
    CUSTOM_MARKERS
}

data class AudioTrackInfo(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val sampleRate: Int,
    val channelCount: Int,
    val bitrateBps: Int,
    val waveform: List<Float> = emptyList()
) {
    val isMp3: Boolean
        get() = extension.equals("mp3", ignoreCase = true) ||
            mimeType.equals("audio/mpeg", ignoreCase = true)
}

data class ExportedAudio(
    val id: String,
    val fileName: String,
    val internalFilePath: String,
    val mediaStoreUri: String?,
    val formatLabel: String,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAtMs: Long,
    val operationType: OperationType
)

sealed interface ProcessingState {
    data object Idle : ProcessingState
    data class Running(val progress: Float, val stage: String) : ProcessingState
    data class Success(val outputs: List<ExportedAudio>, val summary: String) : ProcessingState
    data class Error(val message: String) : ProcessingState
}

data class RecordedSplitSegment(
    val startMs: Long,
    val endMs: Long
)

fun formatDuration(ms: Long, includeMillis: Boolean = false): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    val millis = (safeMs % 1000L) / 10L
    return when {
        hours > 0 && includeMillis -> "%d:%02d:%02d.%02d".format(hours, minutes, seconds, millis)
        hours > 0 -> "%d:%02d:%02d".format(hours, minutes, seconds)
        includeMillis -> "%02d:%02d.%02d".format(minutes, seconds, millis)
        else -> "%02d:%02d".format(minutes, seconds)
    }
}

fun formatMinSecWords(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) + 500L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0 -> "${hours} hr ${minutes} min ${seconds} sec"
        else -> "${minutes} min ${seconds} sec"
    }
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> "%.2f MB".format(mb)
        kb >= 1.0 -> "%.1f KB".format(kb)
        else -> "$bytes B"
    }
}

fun computeSplitRanges(
    durationMs: Long,
    mode: SplitMode,
    equalParts: Int,
    fixedIntervalSec: Int,
    customMarkersMs: List<Long>
): List<Pair<Long, Long>> {
    if (durationMs <= 0L) return emptyList()
    return when (mode) {
        SplitMode.EQUAL_PARTS -> {
            val n = equalParts.coerceIn(2, 20)
            val step = durationMs / n
            (0 until n).map { idx ->
                val s = idx * step
                val e = if (idx == n - 1) durationMs else (idx + 1) * step
                s to e
            }
        }
        SplitMode.FIXED_INTERVAL -> {
            val intervalMs = (fixedIntervalSec.coerceIn(5, 600)) * 1000L
            val list = mutableListOf<Pair<Long, Long>>()
            var cur = 0L
            while (cur < durationMs) {
                val next = minOf(durationMs, cur + intervalMs)
                if (next - cur >= 500L || list.isEmpty()) {
                    list += cur to next
                }
                cur = next
            }
            list
        }
        SplitMode.CUSTOM_MARKERS -> {
            val sorted = customMarkersMs.filter { it in 500L until (durationMs - 500L) }.distinct().sorted()
            val points = listOf(0L) + sorted + listOf(durationMs)
            points.zipWithNext()
        }
    }
}

fun mergeCutSegments(
    segments: List<RecordedSplitSegment>,
    durationMs: Long
): List<RecordedSplitSegment> {
    if (durationMs <= 0L || segments.isEmpty()) return emptyList()
    val normalized = segments
        .mapNotNull { seg ->
            val s = minOf(seg.startMs, seg.endMs).coerceIn(0L, durationMs)
            val e = maxOf(seg.startMs, seg.endMs).coerceIn(0L, durationMs)
            if (e - s >= 200L) RecordedSplitSegment(s, e) else null
        }
        .sortedBy { it.startMs }

    if (normalized.isEmpty()) return emptyList()
    val merged = mutableListOf<RecordedSplitSegment>()
    for (seg in normalized) {
        val last = merged.lastOrNull()
        if (last != null && seg.startMs <= last.endMs + 200L) {
            merged[merged.lastIndex] = RecordedSplitSegment(
                startMs = last.startMs,
                endMs = maxOf(last.endMs, seg.endMs)
            )
        } else {
            merged += seg
        }
    }
    return merged
}

fun computeKeptRangesAfterCuts(
    durationMs: Long,
    cutOutSegments: List<RecordedSplitSegment>
): List<Pair<Long, Long>> {
    if (durationMs <= 0L) return emptyList()
    val mergedCuts = mergeCutSegments(cutOutSegments, durationMs)
    if (mergedCuts.isEmpty()) return listOf(0L to durationMs)

    val kept = mutableListOf<Pair<Long, Long>>()
    var cursor = 0L
    for (cut in mergedCuts) {
        if (cut.startMs - cursor >= 200L) {
            kept += cursor to cut.startMs
        }
        cursor = maxOf(cursor, cut.endMs)
    }
    if (durationMs - cursor >= 200L) {
        kept += cursor to durationMs
    }
    return kept
}

