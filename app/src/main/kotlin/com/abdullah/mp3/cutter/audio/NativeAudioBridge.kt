package com.abdullah.mp3.cutter.audio

fun interface NativeProgressListener {
    fun onProgress(progress: Float, stage: String)
}

object NativeAudioBridge {

    val isCoreLibLoaded: Boolean
    val isConverterLibLoaded: Boolean

    init {
        isCoreLibLoaded = try {
            System.loadLibrary("ffmpeg")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }

        isConverterLibLoaded = try {
            System.loadLibrary("abrconverter")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    val isCoreFfmpegReady: Boolean
        get() = isCoreLibLoaded && !runCatching { nativeGetCoreEngineInfo() }.getOrDefault("Stub")
            .contains("Stub", ignoreCase = true)

    val isConverterFfmpegReady: Boolean
        get() = isConverterLibLoaded && !runCatching { nativeGetConverterEngineInfo() }.getOrDefault("Stub")
            .contains("Stub", ignoreCase = true)

    fun coreEngineSummary(): String = if (isCoreLibLoaded) {
        runCatching { nativeGetCoreEngineInfo() }.getOrDefault("libffmpeg.so loaded")
    } else {
        "Kotlin Frame Engine (libffmpeg.so built in CI)"
    }

    fun converterEngineSummary(): String = if (isConverterLibLoaded) {
        runCatching { nativeGetConverterEngineInfo() }.getOrDefault("libabrconverter.so loaded")
    } else {
        "Device MediaCodec (libabrconverter.so built in CI)"
    }

    // --- libffmpeg.so (FFmpeg 6.1.2 + LAME) ---
    external fun nativeGetCoreEngineInfo(): String
    external fun nativeGetCoreLastError(): String
    external fun nativeCutMp3(
        inputPath: String,
        outputPath: String,
        startMs: Long,
        endMs: Long,
        fadeInMs: Long,
        fadeOutMs: Long,
        volumeGain: Float,
        bitrateKbps: Int,
        listener: NativeProgressListener?
    ): Int

    external fun nativeMergeMp3(
        inputPaths: Array<String>,
        outputPath: String,
        crossfadeMs: Long,
        bitrateKbps: Int,
        listener: NativeProgressListener?
    ): Int

    external fun nativeSplitMp3(
        inputPath: String,
        startMsList: LongArray,
        endMsList: LongArray,
        outputPaths: Array<String>,
        listener: NativeProgressListener?
    ): Int

    // --- libabrconverter.so (FFmpeg 6.1.0 + LAME) ---
    external fun nativeGetConverterEngineInfo(): String
    external fun nativeGetConverterLastError(): String
    external fun nativeGetSupportedFormats(): Array<String>
    external fun nativeProbeAudioInfo(inputPath: String): LongArray?
    external fun nativeDecodeToPcmFile(
        inputPath: String,
        outputPcmPath: String,
        targetSampleRateHz: Int,
        targetChannels: Int,
        listener: NativeProgressListener?
    ): Int

    external fun nativeConvertAudio(
        inputPath: String,
        outputPath: String,
        muxerName: String,
        codecName: String,
        bitrateMode: Int,
        bitrateKbps: Int,
        vbrQuality: Int,
        sampleRateHz: Int,
        channels: Int,
        listener: NativeProgressListener?
    ): Int

    external fun nativeConvertToMp3(
        inputPath: String,
        outputPath: String,
        bitrateMode: Int,
        bitrateKbps: Int,
        vbrQuality: Int,
        sampleRateHz: Int,
        channels: Int,
        listener: NativeProgressListener?
    ): Int

    external fun nativeMixAudio(
        voicePath: String,
        musicPath: String,
        outputPath: String,
        muxerName: String,
        codecName: String,
        bitrateKbps: Int,
        sampleRateHz: Int,
        voiceVolume: Float,
        musicVolume: Float,
        voiceDelayMs: Long,
        musicOffsetMs: Long,
        loopMusic: Boolean,
        matchVoiceDuration: Boolean,
        autoDuck: Boolean,
        musicFadeInMs: Long,
        musicFadeOutMs: Long,
        listener: NativeProgressListener?
    ): Int
}
