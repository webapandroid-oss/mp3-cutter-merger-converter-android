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
    val minApiLevel: Int = 21,
    val defaultBitrateKbps: Int = 192,
    val bitrateRangeKbps: IntRange = 32..320,
    val presetBitratesKbps: List<Int> = listOf(64, 96, 128, 192, 256, 320),
    val ffmpegMuxerName: String = extension,
    val ffmpegCodecName: String = ""
) {
    MP3(
        displayName = "MP3",
        extension = "mp3",
        mimeType = "audio/mpeg",
        codecMime = "audio/mpeg",
        badge = "ABR / VBR / CBR",
        description = "Native FFmpeg + LAME MP3 encoding (ABR, VBR, CBR) and lossless cut/split/merge",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 8..320,
        presetBitratesKbps = listOf(32, 64, 96, 128, 192, 256, 320),
        ffmpegMuxerName = "mp3",
        ffmpegCodecName = "libmp3lame"
    ),
    M4A_AAC(
        displayName = "M4A (AAC)",
        extension = "m4a",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        badge = "UNIVERSAL",
        description = "High-efficiency AAC audio in M4A container",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(64, 96, 128, 192, 256, 320),
        ffmpegMuxerName = "ipod",
        ffmpegCodecName = "aac"
    ),
    M4B_AAC(
        displayName = "M4B (Audiobook)",
        extension = "m4b",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        badge = "AUDIOBOOK",
        description = "MPEG-4 audiobook AAC audio container (.m4b)",
        supportsBitrate = true,
        defaultBitrateKbps = 128,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(48, 64, 96, 128, 192, 256),
        ffmpegMuxerName = "ipod",
        ffmpegCodecName = "aac"
    ),
    M4C_AAC(
        displayName = "M4C (MPEG-4)",
        extension = "m4c",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        badge = "MPEG-4",
        description = "MPEG-4 AAC audio container (.m4c)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(64, 96, 128, 192, 256, 320),
        ffmpegMuxerName = "ipod",
        ffmpegCodecName = "aac"
    ),
    M4D_AAC(
        displayName = "M4D (MPEG-4)",
        extension = "m4d",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        badge = "MPEG-4",
        description = "MPEG-4 AAC audio container (.m4d)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(64, 96, 128, 192, 256, 320),
        ffmpegMuxerName = "ipod",
        ffmpegCodecName = "aac"
    ),
    AAC_ADTS(
        displayName = "AAC (ADTS)",
        extension = "aac",
        mimeType = "audio/aac",
        codecMime = "audio/mp4a-latm",
        badge = "RAW AAC",
        description = "Raw ADTS Advanced Audio Coding stream (.aac)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(64, 96, 128, 192, 256, 320),
        ffmpegMuxerName = "adts",
        ffmpegCodecName = "aac"
    ),
    MP4_AAC(
        displayName = "MP4 (Audio)",
        extension = "mp4",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        badge = "MP4",
        description = "Standard MPEG-4 audio container (.mp4)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(64, 96, 128, 192, 256, 320),
        ffmpegMuxerName = "mp4",
        ffmpegCodecName = "aac"
    ),
    THREE_GP(
        displayName = "3GP (AAC)",
        extension = "3gp",
        mimeType = "audio/3gpp",
        codecMime = "audio/mp4a-latm",
        badge = "MOBILE",
        description = "Compact 3GPP mobile audio container (.3gp)",
        supportsBitrate = true,
        defaultBitrateKbps = 96,
        bitrateRangeKbps = 16..320,
        presetBitratesKbps = listOf(32, 64, 96, 128, 192),
        ffmpegMuxerName = "3gp",
        ffmpegCodecName = "aac"
    ),
    ALAC(
        displayName = "ALAC (Lossless)",
        extension = "m4a",
        mimeType = "audio/mp4",
        codecMime = "audio/alac",
        badge = "APPLE LOSSLESS",
        description = "Apple Lossless Audio Codec in M4A container",
        supportsBitrate = false,
        ffmpegMuxerName = "ipod",
        ffmpegCodecName = "alac"
    ),
    FLAC(
        displayName = "FLAC",
        extension = "flac",
        mimeType = "audio/flac",
        codecMime = "audio/flac",
        badge = "LOSSLESS",
        description = "Free Lossless Audio Codec (.flac) via FFmpeg 6.1.0",
        supportsBitrate = false,
        ffmpegMuxerName = "flac",
        ffmpegCodecName = "flac"
    ),
    OGG_VORBIS(
        displayName = "OGG (Vorbis)",
        extension = "ogg",
        mimeType = "audio/ogg",
        codecMime = "audio/vorbis",
        badge = "OGG",
        description = "Open OGG container audio (.ogg) via FFmpeg 6.1.0",
        supportsBitrate = true,
        defaultBitrateKbps = 160,
        bitrateRangeKbps = 48..320,
        presetBitratesKbps = listOf(64, 96, 128, 160, 192, 256, 320),
        ffmpegMuxerName = "ogg",
        ffmpegCodecName = "vorbis"
    ),
    OGG_OPUS(
        displayName = "OGG (Opus)",
        extension = "ogg",
        mimeType = "audio/ogg",
        codecMime = "audio/opus",
        badge = "MODERN",
        description = "Compact high-clarity Opus stream in OGG container",
        supportsBitrate = true,
        minApiLevel = 21,
        defaultBitrateKbps = 128,
        bitrateRangeKbps = 16..510,
        presetBitratesKbps = listOf(32, 64, 96, 128, 192, 256),
        ffmpegMuxerName = "ogg",
        ffmpegCodecName = "opus"
    ),
    OPUS(
        displayName = "OPUS",
        extension = "opus",
        mimeType = "audio/opus",
        codecMime = "audio/opus",
        badge = "ULTRA CLEAR",
        description = "High-efficiency Opus audio file (.opus) at 48 kHz",
        supportsBitrate = true,
        defaultBitrateKbps = 128,
        bitrateRangeKbps = 16..510,
        presetBitratesKbps = listOf(24, 48, 64, 96, 128, 192, 256),
        ffmpegMuxerName = "opus",
        ffmpegCodecName = "opus"
    ),
    WMA(
        displayName = "WMA (v2)",
        extension = "wma",
        mimeType = "audio/x-ms-wma",
        codecMime = "audio/x-ms-wma",
        badge = "WINDOWS",
        description = "Windows Media Audio v2 in ASF container (.wma)",
        supportsBitrate = true,
        defaultBitrateKbps = 128,
        bitrateRangeKbps = 32..320,
        presetBitratesKbps = listOf(64, 96, 128, 160, 192, 256, 320),
        ffmpegMuxerName = "asf",
        ffmpegCodecName = "wmav2"
    ),
    AMRNB(
        displayName = "AMR-NB",
        extension = "amr",
        mimeType = "audio/amr",
        codecMime = "audio/3gpp",
        badge = "8kHz VOICE",
        description = "Adaptive Multi-Rate Narrowband voice audio (.amr)",
        supportsBitrate = true,
        defaultBitrateKbps = 12,
        bitrateRangeKbps = 5..12,
        presetBitratesKbps = listOf(5, 6, 7, 8, 10, 12),
        ffmpegMuxerName = "amr",
        ffmpegCodecName = "amrnb"
    ),
    AMRWB(
        displayName = "AMR-WB",
        extension = "awb",
        mimeType = "audio/amr-wb",
        codecMime = "audio/amr-wb",
        badge = "16kHz HD VOICE",
        description = "Adaptive Multi-Rate Wideband HD voice (.awb / amrwb)",
        supportsBitrate = true,
        defaultBitrateKbps = 24,
        bitrateRangeKbps = 7..24,
        presetBitratesKbps = listOf(7, 9, 13, 16, 20, 24),
        ffmpegMuxerName = "amr",
        ffmpegCodecName = "amrwb"
    ),
    WAV_PCM(
        displayName = "WAV (PCM)",
        extension = "wav",
        mimeType = "audio/wav",
        codecMime = "audio/raw",
        badge = "LOSSLESS",
        description = "Uncompressed 16-bit studio PCM waveform (.wav)",
        supportsBitrate = false,
        ffmpegMuxerName = "wav",
        ffmpegCodecName = "pcm_s16le"
    ),
    AIFF(
        displayName = "AIFF (PCM)",
        extension = "aiff",
        mimeType = "audio/aiff",
        codecMime = "audio/raw",
        badge = "APPLE PCM",
        description = "Audio Interchange File Format uncompressed PCM (.aiff)",
        supportsBitrate = false,
        ffmpegMuxerName = "aiff",
        ffmpegCodecName = "pcm_s16be"
    ),
    AU(
        displayName = "AU (Sun)",
        extension = "au",
        mimeType = "audio/basic",
        codecMime = "audio/raw",
        badge = "LOSSLESS",
        description = "Classic Sun/NeXT uncompressed PCM audio (.au)",
        supportsBitrate = false,
        ffmpegMuxerName = "au",
        ffmpegCodecName = "pcm_s16be"
    ),
    CAF(
        displayName = "CAF (Core Audio)",
        extension = "caf",
        mimeType = "audio/x-caf",
        codecMime = "audio/raw",
        badge = "CORE AUDIO",
        description = "Apple Core Audio Format 16-bit PCM (.caf)",
        supportsBitrate = false,
        ffmpegMuxerName = "caf",
        ffmpegCodecName = "pcm_s16le"
    ),
    W64(
        displayName = "W64 (Wave64)",
        extension = "w64",
        mimeType = "audio/x-w64",
        codecMime = "audio/raw",
        badge = "64-BIT WAV",
        description = "Sony Wave64 uncompressed lossless audio (.w64)",
        supportsBitrate = false,
        ffmpegMuxerName = "w64",
        ffmpegCodecName = "pcm_s16le"
    ),
    MP2(
        displayName = "MP2",
        extension = "mp2",
        mimeType = "audio/mpeg",
        codecMime = "audio/mpeg-L2",
        badge = "BROADCAST",
        description = "MPEG-1/2 Audio Layer II broadcast audio (.mp2)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..384,
        presetBitratesKbps = listOf(64, 96, 128, 192, 256, 320, 384),
        ffmpegMuxerName = "mp2",
        ffmpegCodecName = "mp2"
    ),
    AC3(
        displayName = "AC3 (Dolby)",
        extension = "ac3",
        mimeType = "audio/ac3",
        codecMime = "audio/ac3",
        badge = "DOLBY",
        description = "Dolby Digital AC-3 audio stream (.ac3)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 96..640,
        presetBitratesKbps = listOf(128, 192, 256, 320, 448, 640),
        ffmpegMuxerName = "ac3",
        ffmpegCodecName = "ac3"
    ),
    EAC3(
        displayName = "E-AC3 (Dolby+)",
        extension = "eac3",
        mimeType = "audio/eac3",
        codecMime = "audio/eac3",
        badge = "DOLBY+",
        description = "Dolby Digital Plus Enhanced AC-3 (.eac3)",
        supportsBitrate = true,
        defaultBitrateKbps = 256,
        bitrateRangeKbps = 96..640,
        presetBitratesKbps = listOf(128, 192, 256, 384, 448, 640),
        ffmpegMuxerName = "eac3",
        ffmpegCodecName = "eac3"
    ),
    WAVPACK(
        displayName = "WavPack",
        extension = "wv",
        mimeType = "audio/x-wavpack",
        codecMime = "audio/x-wavpack",
        badge = "LOSSLESS",
        description = "WavPack lossless compressed audio (.wv)",
        supportsBitrate = false,
        ffmpegMuxerName = "wv",
        ffmpegCodecName = "wavpack"
    ),
    TTA(
        displayName = "TTA (True Audio)",
        extension = "tta",
        mimeType = "audio/x-tta",
        codecMime = "audio/x-tta",
        badge = "LOSSLESS",
        description = "True Audio lossless codec (.tta)",
        supportsBitrate = false,
        ffmpegMuxerName = "tta",
        ffmpegCodecName = "tta"
    ),
    MKA(
        displayName = "MKA (Matroska)",
        extension = "mka",
        mimeType = "audio/x-matroska",
        codecMime = "audio/mp4a-latm",
        badge = "MATROSKA",
        description = "Matroska audio container with AAC stream (.mka)",
        supportsBitrate = true,
        defaultBitrateKbps = 192,
        bitrateRangeKbps = 32..512,
        presetBitratesKbps = listOf(96, 128, 192, 256, 320),
        ffmpegMuxerName = "matroska",
        ffmpegCodecName = "aac"
    ),
    WEBM(
        displayName = "WEBM (Opus)",
        extension = "webm",
        mimeType = "audio/webm",
        codecMime = "audio/opus",
        badge = "WEB",
        description = "WebM audio container with Opus stream (.webm)",
        supportsBitrate = true,
        defaultBitrateKbps = 128,
        bitrateRangeKbps = 16..510,
        presetBitratesKbps = listOf(48, 64, 96, 128, 192, 256),
        ffmpegMuxerName = "webm",
        ffmpegCodecName = "opus"
    );

    companion object {
        fun converterTargets(): List<OutputFormat> = listOf(
            MP3,
            M4A_AAC,
            M4B_AAC,
            M4C_AAC,
            M4D_AAC,
            FLAC,
            OGG_VORBIS,
            OGG_OPUS,
            OPUS,
            WMA,
            AMRNB,
            AMRWB,
            WAV_PCM,
            AAC_ADTS,
            ALAC,
            MP4_AAC,
            THREE_GP,
            MP2,
            AC3,
            EAC3,
            AIFF,
            WAVPACK,
            TTA,
            CAF,
            W64,
            AU,
            MKA,
            WEBM
        )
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
        "MP3", "M4A", "M4B", "M4C", "M4D", "AAC", "FLAC", "OGG", "OPUS", "WMA",
        "AMRNB", "AMRWB", "AMR", "AWB", "WAV", "ALAC", "AC3", "EAC3", "MP2", "MP1",
        "AIFF", "WV", "TTA", "CAF", "W64", "AU", "APE", "TAK", "MPC", "SHN",
        "DTS", "MLP", "TRUEHD", "DSF", "3GP", "3G2", "WEBM", "MKA", "MP4", "SPX", "GSM", "SBC"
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
    CONVERT("Converted"),
    MIX("Mixed")
}

enum class MixerDurationMode(val label: String, val matchVoice: Boolean) {
    MATCH_VOICE("Match Voice", true),
    FULL_LONGEST("Longest Track", false)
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

