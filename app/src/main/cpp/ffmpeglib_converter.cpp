#include <jni.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include <android/log.h>

#if defined(HAVE_FFMPEG) || __has_include(<libavformat/avformat.h>)
#define FFMPEG_CONVERTER_ENABLED 1
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/dict.h>
#include <libavutil/opt.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>
}
#else
#define FFMPEG_CONVERTER_ENABLED 0
#endif

#define LOG_TAG "AbrConverterJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

[[maybe_unused]] constexpr int BITRATE_MODE_ABR = 0;
[[maybe_unused]] constexpr int BITRATE_MODE_VBR = 1;
[[maybe_unused]] constexpr int BITRATE_MODE_CBR = 2;

thread_local std::string g_conv_last_error;
thread_local int g_conv_last_pct = -1;
thread_local std::string g_conv_last_stage;
thread_local std::chrono::steady_clock::time_point g_conv_last_progress_tp{};

void setConvError(const std::string& msg) {
    g_conv_last_error = msg;
    LOGE("%s", msg.c_str());
}

[[maybe_unused]] void resetConvProgressThrottle() {
    g_conv_last_pct = -1;
    g_conv_last_stage.clear();
    g_conv_last_progress_tp = std::chrono::steady_clock::time_point{};
}

[[maybe_unused]] void reportProgress(JNIEnv* env, jobject listener, float progress, const char* stage) {
    if (!listener) return;
    float clamped = std::max(0.0f, std::min(1.0f, progress));
    int pct = static_cast<int>(clamped * 100.0f + 0.5f);
    std::string stageStr = stage ? stage : "";
    auto now = std::chrono::steady_clock::now();
    bool boundary = (clamped <= 0.0f || clamped >= 1.0f);
    bool stageChanged = (stageStr != g_conv_last_stage);
    auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - g_conv_last_progress_tp).count();
    if (!boundary && !stageChanged && (pct == g_conv_last_pct || elapsedMs < 150)) {
        return;
    }

    jclass cls = env->GetObjectClass(listener);
    if (!cls) return;
    jmethodID mid = env->GetMethodID(cls, "onProgress", "(FLjava/lang/String;)V");
    if (mid) {
        jstring jStage = env->NewStringUTF(stageStr.c_str());
        env->CallVoidMethod(listener, mid, clamped, jStage);
        if (jStage) env->DeleteLocalRef(jStage);
        g_conv_last_pct = pct;
        g_conv_last_stage = std::move(stageStr);
        g_conv_last_progress_tp = now;
    }
    env->DeleteLocalRef(cls);
}

[[maybe_unused]] std::string jstringToStdString(JNIEnv* env, jstring str) {
    if (!str) return "";
    const char* chars = env->GetStringUTFChars(str, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(str, chars);
    return result;
}

#if FFMPEG_CONVERTER_ENABLED

std::string ffmpegErrStr(int errnum) {
    char buf[AV_ERROR_MAX_STRING_SIZE] = {0};
    av_strerror(errnum, buf, sizeof(buf));
    return std::string(buf);
}

struct FormatInputGuard {
    AVFormatContext* ctx = nullptr;
    ~FormatInputGuard() {
        if (ctx) avformat_close_input(&ctx);
    }
};

struct FormatOutputGuard {
    AVFormatContext* ctx = nullptr;
    ~FormatOutputGuard() {
        if (ctx) {
            if (ctx->pb) avio_closep(&ctx->pb);
            avformat_free_context(ctx);
        }
    }
};

struct CodecContextGuard {
    AVCodecContext* ctx = nullptr;
    ~CodecContextGuard() {
        if (ctx) avcodec_free_context(&ctx);
    }
};

struct SwrGuard {
    SwrContext* ctx = nullptr;
    ~SwrGuard() {
        if (ctx) swr_free(&ctx);
    }
};

struct FifoGuard {
    AVAudioFifo* fifo = nullptr;
    ~FifoGuard() {
        if (fifo) av_audio_fifo_free(fifo);
    }
};

struct PacketGuard {
    AVPacket* pkt = nullptr;
    PacketGuard() : pkt(av_packet_alloc()) {}
    ~PacketGuard() {
        if (pkt) av_packet_free(&pkt);
    }
};

struct FrameGuard {
    AVFrame* frame = nullptr;
    FrameGuard() : frame(av_frame_alloc()) {}
    ~FrameGuard() {
        if (frame) av_frame_free(&frame);
    }
};

int snapToList(int value, const int* list, size_t count) {
    if (count == 0) return value;
    int best = list[0];
    int bestDiff = std::abs(value - best);
    for (size_t i = 1; i < count; ++i) {
        int d = std::abs(value - list[i]);
        if (d < bestDiff) {
            bestDiff = d;
            best = list[i];
        }
    }
    return best;
}

int snapToMp3SampleRate(int sr) {
    static const int kRates[] = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};
    return snapToList(sr, kRates, sizeof(kRates) / sizeof(int));
}

int snapCbrBitrateForSampleRate(int kbps, int sampleRate) {
    static const int kMpeg1Rates[] = {32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    static const int kMpeg2Rates[] = {8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    const int* table = (sampleRate >= 32000) ? kMpeg1Rates : kMpeg2Rates;
    const size_t count = (sampleRate >= 32000)
        ? (sizeof(kMpeg1Rates) / sizeof(int))
        : (sizeof(kMpeg2Rates) / sizeof(int));
    return snapToList(kbps, table, count);
}

int clampAbrBitrateForSampleRate(int kbps, int sampleRate) {
    if (sampleRate >= 32000) {
        return std::max(32, std::min(320, kbps));
    }
    return std::max(8, std::min(160, kbps));
}

int snapSampleRateForCodec(const std::string& codecName, const AVCodec* encoder, int desiredSr, int bitrateKbps) {
    if (codecName == "opus") {
        return 48000;
    }
    if (codecName == "vorbis") {
        static const int kVorbisRates[] = {44100, 48000};
        return snapToList(desiredSr, kVorbisRates, 2);
    }
    if (codecName == "wmav2" || codecName == "wmav1") {
        static const int kWmaRates[] = {8000, 11025, 16000, 22050, 32000, 44100, 48000};
        return snapToList(desiredSr, kWmaRates, sizeof(kWmaRates) / sizeof(int));
    }
    if (codecName == "ac3" || codecName == "ac3_fixed" || codecName == "eac3") {
        static const int kAc3Rates[] = {32000, 44100, 48000};
        return snapToList(desiredSr, kAc3Rates, 3);
    }
    if (codecName == "mp2" || codecName == "mp2fixed") {
        if (bitrateKbps > 160) {
            static const int kMp2HighRates[] = {32000, 44100, 48000};
            return snapToList(desiredSr, kMp2HighRates, 3);
        }
        static const int kMp2Rates[] = {16000, 22050, 24000, 32000, 44100, 48000};
        return snapToList(desiredSr, kMp2Rates, sizeof(kMp2Rates) / sizeof(int));
    }
    if (codecName == "aac") {
        static const int kAacRates[] = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};
        return snapToList(desiredSr, kAacRates, sizeof(kAacRates) / sizeof(int));
    }
    if (encoder && encoder->supported_samplerates) {
        int best = encoder->supported_samplerates[0];
        if (best > 0) {
            int bestDiff = std::abs(desiredSr - best);
            for (const int* p = encoder->supported_samplerates; *p > 0; ++p) {
                int d = std::abs(desiredSr - *p);
                if (d < bestDiff) {
                    bestDiff = d;
                    best = *p;
                }
            }
            return best;
        }
    }
    return std::max(8000, std::min(192000, desiredSr));
}

enum AVSampleFormat pickEncoderSampleFormat(const AVCodec* encoder) {
    if (!encoder || !encoder->sample_fmts) return AV_SAMPLE_FMT_FLTP;
    static const enum AVSampleFormat kPreferred[] = {
        AV_SAMPLE_FMT_FLTP,
        AV_SAMPLE_FMT_S16P,
        AV_SAMPLE_FMT_S16,
        AV_SAMPLE_FMT_FLT,
        AV_SAMPLE_FMT_S32P,
        AV_SAMPLE_FMT_S32
    };
    for (enum AVSampleFormat pref : kPreferred) {
        for (const enum AVSampleFormat* p = encoder->sample_fmts; *p != AV_SAMPLE_FMT_NONE; ++p) {
            if (*p == pref) return pref;
        }
    }
    return encoder->sample_fmts[0];
}

bool isLosslessOrPcmCodec(const std::string& codecName) {
    return codecName == "flac" ||
           codecName == "alac" ||
           codecName == "wavpack" ||
           codecName == "tta" ||
           codecName.rfind("pcm_", 0) == 0;
}

int convertAudioInternal(
    JNIEnv* env,
    const std::string& inputPath,
    const std::string& outputPath,
    const std::string& muxerNameReq,
    const std::string& codecNameReq,
    int bitrateMode,
    int bitrateKbps,
    int vbrQuality,
    int sampleRateHz,
    int channels,
    jobject listener
) {
    g_conv_last_error.clear();
    resetConvProgressThrottle();
    reportProgress(env, listener, 0.03f, "Opening audio source (FFmpeg 6.1.0)...");

    FormatInputGuard inGuard;
    int ret = avformat_open_input(&inGuard.ctx, inputPath.c_str(), nullptr, nullptr);
    if (ret < 0) {
        setConvError("Failed to open input audio: " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avformat_find_stream_info(inGuard.ctx, nullptr);
    if (ret < 0) {
        setConvError("Failed to read stream metadata: " + ffmpegErrStr(ret));
        return ret;
    }

    int audioIdx = av_find_best_stream(inGuard.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audioIdx < 0) {
        setConvError("No audio stream found in source file.");
        return AVERROR_STREAM_NOT_FOUND;
    }

    AVStream* inStream = inGuard.ctx->streams[audioIdx];
    const AVCodec* decoder = avcodec_find_decoder(inStream->codecpar->codec_id);
    if (!decoder) {
        setConvError("No decoder available for input codec.");
        return AVERROR_DECODER_NOT_FOUND;
    }

    CodecContextGuard decGuard;
    decGuard.ctx = avcodec_alloc_context3(decoder);
    if (!decGuard.ctx) return AVERROR(ENOMEM);

    ret = avcodec_parameters_to_context(decGuard.ctx, inStream->codecpar);
    if (ret < 0) {
        setConvError("Failed to copy decoder parameters: " + ffmpegErrStr(ret));
        return ret;
    }
    decGuard.ctx->pkt_timebase = inStream->time_base;

    ret = avcodec_open2(decGuard.ctx, decoder, nullptr);
    if (ret < 0) {
        setConvError("Failed to open source decoder: " + ffmpegErrStr(ret));
        return ret;
    }

    std::string activeCodec = codecNameReq.empty() ? "libmp3lame" : codecNameReq;
    std::string activeMuxer = muxerNameReq.empty() ? "mp3" : muxerNameReq;
    const bool isMp3Target = (activeCodec == "libmp3lame" || activeMuxer == "mp3");

    const AVCodec* encoder = avcodec_find_encoder_by_name(activeCodec.c_str());
    if (!encoder && isMp3Target) {
        encoder = avcodec_find_encoder(AV_CODEC_ID_MP3);
    } else if (!encoder && activeCodec == "mp2") {
        encoder = avcodec_find_encoder_by_name("mp2fixed");
        if (encoder) activeCodec = "mp2fixed";
    } else if (!encoder && activeCodec == "ac3") {
        encoder = avcodec_find_encoder_by_name("ac3_fixed");
        if (encoder) activeCodec = "ac3_fixed";
    } else if (!encoder && activeCodec == "vorbis" && activeMuxer == "ogg") {
        encoder = avcodec_find_encoder_by_name("opus");
        if (encoder) activeCodec = "opus";
    }

    if (!encoder) {
        setConvError("Encoder '" + activeCodec + "' not found in FFmpeg 6.1.0 build.");
        return AVERROR_ENCODER_NOT_FOUND;
    }

    int srcSr = decGuard.ctx->sample_rate > 0 ? decGuard.ctx->sample_rate : 44100;
    int desiredSr = (sampleRateHz > 0) ? sampleRateHz : srcSr;
    int targetSr = isMp3Target
        ? snapToMp3SampleRate(desiredSr)
        : snapSampleRateForCodec(activeCodec, encoder, desiredSr, bitrateKbps);

    if (isMp3Target && sampleRateHz == 0 && bitrateMode != BITRATE_MODE_VBR) {
        if (bitrateKbps > 0 && bitrateKbps < 32 && targetSr >= 32000) {
            targetSr = 24000;
        } else if (bitrateKbps > 160 && targetSr < 32000) {
            targetSr = 44100;
        }
    }

    int srcCh = decGuard.ctx->ch_layout.nb_channels > 0 ? decGuard.ctx->ch_layout.nb_channels : 2;
    int targetCh = (channels == 1 || channels == 2) ? channels : std::max(1, std::min(2, srcCh));

    FormatOutputGuard outGuard;
    ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, activeMuxer.c_str(), outputPath.c_str());
    if ((ret < 0 || !outGuard.ctx) && activeMuxer == "ipod") {
        ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "mp4", outputPath.c_str());
    } else if ((ret < 0 || !outGuard.ctx) && activeMuxer == "opus") {
        ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "ogg", outputPath.c_str());
    } else if ((ret < 0 || !outGuard.ctx) && activeMuxer == "3gp") {
        ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, nullptr, outputPath.c_str());
    }
    if (ret < 0 || !outGuard.ctx) {
        setConvError("Failed to create output container (" + activeMuxer + "): " + ffmpegErrStr(ret));
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    av_dict_copy(&outGuard.ctx->metadata, inGuard.ctx->metadata, 0);

    AVStream* outStream = avformat_new_stream(outGuard.ctx, nullptr);
    if (!outStream) return AVERROR(ENOMEM);

    CodecContextGuard encGuard;
    auto configureEncoder = [&](const AVCodec* targetEnc, const std::string& encName, int sr) -> int {
        if (encGuard.ctx) avcodec_free_context(&encGuard.ctx);
        encGuard.ctx = avcodec_alloc_context3(targetEnc);
        if (!encGuard.ctx) return AVERROR(ENOMEM);

        encGuard.ctx->strict_std_compliance = FF_COMPLIANCE_EXPERIMENTAL;
        encGuard.ctx->sample_rate = sr;
        av_channel_layout_default(&encGuard.ctx->ch_layout, targetCh);
        encGuard.ctx->time_base = AVRational{1, sr};
        encGuard.ctx->sample_fmt = pickEncoderSampleFormat(targetEnc);

        if (encName == "libmp3lame" || targetEnc->id == AV_CODEC_ID_MP3) {
            if (bitrateMode == BITRATE_MODE_VBR) {
                int clampedQ = std::max(0, std::min(9, vbrQuality));
                encGuard.ctx->flags |= AV_CODEC_FLAG_QSCALE;
                encGuard.ctx->global_quality = FF_QP2LAMBDA * clampedQ;
                av_opt_set_int(encGuard.ctx->priv_data, "abr", 0, 0);
            } else if (bitrateMode == BITRATE_MODE_ABR) {
                int clampedAbr = clampAbrBitrateForSampleRate(bitrateKbps > 0 ? bitrateKbps : 192, sr);
                encGuard.ctx->bit_rate = static_cast<int64_t>(clampedAbr) * 1000LL;
                av_opt_set_int(encGuard.ctx->priv_data, "abr", 1, 0);
            } else {
                int snappedCbr = snapCbrBitrateForSampleRate(bitrateKbps > 0 ? bitrateKbps : 192, sr);
                encGuard.ctx->bit_rate = static_cast<int64_t>(snappedCbr) * 1000LL;
                av_opt_set_int(encGuard.ctx->priv_data, "abr", 0, 0);
            }
        } else if (!isLosslessOrPcmCodec(encName)) {
            int effKbps = bitrateKbps > 0 ? bitrateKbps : 192;
            if (encName == "aac") {
                effKbps = (activeMuxer == "3gp")
                    ? std::max(16, std::min(320, effKbps))
                    : std::max(32, std::min(512, effKbps));
            } else if (encName == "opus") {
                int maxOpus = (targetCh == 1) ? 256 : 510;
                effKbps = std::max(16, std::min(maxOpus, effKbps));
            } else if (encName == "vorbis") {
                effKbps = std::max(48, std::min(320, effKbps));
            } else if (encName == "wmav2" || encName == "wmav1") {
                int maxWma = (sr <= 22050) ? 192 : 320;
                effKbps = std::max(32, std::min(maxWma, effKbps));
            } else if (encName == "mp2" || encName == "mp2fixed") {
                if (sr >= 32000) {
                    static const int kMp2Mpeg1[] = {32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384};
                    effKbps = snapToList(effKbps, kMp2Mpeg1, sizeof(kMp2Mpeg1) / sizeof(int));
                } else {
                    static const int kMp2Mpeg2[] = {8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
                    effKbps = snapToList(effKbps, kMp2Mpeg2, sizeof(kMp2Mpeg2) / sizeof(int));
                }
            } else if (encName == "ac3" || encName == "ac3_fixed") {
                static const int kAc3Rates[] = {96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640};
                effKbps = snapToList(effKbps, kAc3Rates, sizeof(kAc3Rates) / sizeof(int));
            } else if (encName == "eac3") {
                effKbps = std::max(96, std::min(640, effKbps));
            }
            encGuard.ctx->bit_rate = static_cast<int64_t>(effKbps) * 1000LL;
        }

        if (outGuard.ctx->oformat->flags & AVFMT_GLOBALHEADER) {
            encGuard.ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
        }
        return avcodec_open2(encGuard.ctx, targetEnc, nullptr);
    };

    ret = configureEncoder(encoder, activeCodec, targetSr);
    if (ret < 0 && activeCodec == "vorbis" && activeMuxer == "ogg") {
        const AVCodec* opusEnc = avcodec_find_encoder_by_name("opus");
        if (opusEnc) {
            LOGI("Native vorbis open failed (%s); falling back to opus in ogg", ffmpegErrStr(ret).c_str());
            activeCodec = "opus";
            encoder = opusEnc;
            targetSr = 48000;
            ret = configureEncoder(encoder, activeCodec, targetSr);
        }
    }
    if (ret < 0) {
        setConvError("Failed to open " + activeCodec + " encoder: " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avcodec_parameters_from_context(outStream->codecpar, encGuard.ctx);
    if (ret < 0) {
        setConvError("Failed to copy encoder parameters: " + ffmpegErrStr(ret));
        return ret;
    }
    outStream->time_base = encGuard.ctx->time_base;

    if (!(outGuard.ctx->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&outGuard.ctx->pb, outputPath.c_str(), AVIO_FLAG_WRITE);
        if (ret < 0) {
            setConvError("Failed to open output file path: " + ffmpegErrStr(ret));
            return ret;
        }
    }

    ret = avformat_write_header(outGuard.ctx, nullptr);
    if (ret < 0) {
        setConvError("Failed to write container header (" + activeMuxer + "): " + ffmpegErrStr(ret));
        return ret;
    }

    AVChannelLayout inLayout{};
    if (decGuard.ctx->ch_layout.nb_channels > 0) {
        av_channel_layout_copy(&inLayout, &decGuard.ctx->ch_layout);
    } else {
        av_channel_layout_default(&inLayout, srcCh);
    }

    SwrGuard swrGuard;
    ret = swr_alloc_set_opts2(
        &swrGuard.ctx,
        &encGuard.ctx->ch_layout,
        encGuard.ctx->sample_fmt,
        targetSr,
        &inLayout,
        decGuard.ctx->sample_fmt,
        srcSr,
        0,
        nullptr
    );
    av_channel_layout_uninit(&inLayout);
    if (ret < 0 || !swrGuard.ctx || swr_init(swrGuard.ctx) < 0) {
        setConvError("Failed to initialize audio resampler.");
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    const int codecFrameSize = encGuard.ctx->frame_size;
    const int frameSize = (codecFrameSize > 0) ? codecFrameSize : 1024;
    const bool supportsSmallLastFrame = (codecFrameSize <= 0) ||
        ((encoder->capabilities & AV_CODEC_CAP_SMALL_LAST_FRAME) != 0);

    FifoGuard fifoGuard;
    fifoGuard.fifo = av_audio_fifo_alloc(encGuard.ctx->sample_fmt, targetCh, frameSize * 8);
    if (!fifoGuard.fifo) return AVERROR(ENOMEM);

    int64_t totalDurationUs = 0;
    if (inStream->duration != AV_NOPTS_VALUE && inStream->time_base.den > 0) {
        totalDurationUs = av_rescale_q(inStream->duration, inStream->time_base, AVRational{1, AV_TIME_BASE});
    } else if (inGuard.ctx->duration != AV_NOPTS_VALUE) {
        totalDurationUs = inGuard.ctx->duration;
    }

    PacketGuard inPkt;
    PacketGuard outPkt;
    FrameGuard decFrame;
    FrameGuard resampFrame;
    int64_t nextPts = 0;
    int progressCounter = 0;

    auto drainFifoAndEncode = [&](bool flushAll) -> int {
        while (av_audio_fifo_size(fifoGuard.fifo) >= frameSize ||
               (flushAll && av_audio_fifo_size(fifoGuard.fifo) > 0)) {
            int avail = av_audio_fifo_size(fifoGuard.fifo);
            int curFrames = std::min(frameSize, avail);
            int allocFrames = (!supportsSmallLastFrame && curFrames < frameSize) ? frameSize : curFrames;

            FrameGuard encFrame;
            encFrame.frame->nb_samples = allocFrames;
            av_channel_layout_copy(&encFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
            encFrame.frame->format = encGuard.ctx->sample_fmt;
            encFrame.frame->sample_rate = targetSr;
            int gRet = av_frame_get_buffer(encFrame.frame, 0);
            if (gRet < 0) return gRet;

            if (allocFrames > curFrames) {
                av_samples_set_silence(
                    encFrame.frame->data,
                    0,
                    allocFrames,
                    targetCh,
                    encGuard.ctx->sample_fmt
                );
            }

            int read = av_audio_fifo_read(
                fifoGuard.fifo,
                reinterpret_cast<void**>(encFrame.frame->data),
                curFrames
            );
            if (read < curFrames && allocFrames == curFrames) {
                encFrame.frame->nb_samples = read;
            }
            encFrame.frame->pts = nextPts;
            nextPts += encFrame.frame->nb_samples;

            int sRet = avcodec_send_frame(encGuard.ctx, encFrame.frame);
            if (sRet < 0) {
                setConvError("Encoder error (" + activeCodec + "): " + ffmpegErrStr(sRet));
                return sRet;
            }

            while (true) {
                int rRet = avcodec_receive_packet(encGuard.ctx, outPkt.pkt);
                if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                if (rRet < 0) return rRet;
                av_packet_rescale_ts(outPkt.pkt, encGuard.ctx->time_base, outStream->time_base);
                outPkt.pkt->stream_index = 0;
                int wRet = av_interleaved_write_frame(outGuard.ctx, outPkt.pkt);
                av_packet_unref(outPkt.pkt);
                if (wRet < 0) return wRet;
            }
        }
        return 0;
    };

    auto pushResampledFrame = [&](const uint8_t** inData, int inSamples) -> int {
        int dstNb = av_rescale_rnd(
            swr_get_delay(swrGuard.ctx, srcSr) + inSamples,
            targetSr,
            srcSr,
            AV_ROUND_UP
        );
        if (dstNb <= 0) return 0;

        av_frame_unref(resampFrame.frame);
        resampFrame.frame->nb_samples = dstNb;
        av_channel_layout_copy(&resampFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
        resampFrame.frame->format = encGuard.ctx->sample_fmt;
        resampFrame.frame->sample_rate = targetSr;
        int gRet = av_frame_get_buffer(resampFrame.frame, 0);
        if (gRet < 0) return gRet;

        int conv = swr_convert(swrGuard.ctx, resampFrame.frame->data, dstNb, inData, inSamples);
        if (conv < 0) return conv;
        if (conv > 0) {
            if (av_audio_fifo_realloc(fifoGuard.fifo, av_audio_fifo_size(fifoGuard.fifo) + conv) < 0) {
                return AVERROR(ENOMEM);
            }
            av_audio_fifo_write(fifoGuard.fifo, reinterpret_cast<void**>(resampFrame.frame->data), conv);
            return drainFifoAndEncode(false);
        }
        return 0;
    };

    std::string transcodeMsg = "Transcoding (" + activeCodec + " / FFmpeg 6.1.0)...";
    reportProgress(env, listener, 0.08f, transcodeMsg.c_str());

    while (av_read_frame(inGuard.ctx, inPkt.pkt) >= 0) {
        if (inPkt.pkt->stream_index == audioIdx) {
            int sRet = avcodec_send_packet(decGuard.ctx, inPkt.pkt);
            if (sRet >= 0) {
                while (true) {
                    int rRet = avcodec_receive_frame(decGuard.ctx, decFrame.frame);
                    if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                    if (rRet < 0) {
                        av_packet_unref(inPkt.pkt);
                        setConvError("Decoder error: " + ffmpegErrStr(rRet));
                        return rRet;
                    }

                    ret = pushResampledFrame(
                        const_cast<const uint8_t**>(decFrame.frame->extended_data),
                        decFrame.frame->nb_samples
                    );
                    if (ret < 0) {
                        av_frame_unref(decFrame.frame);
                        av_packet_unref(inPkt.pkt);
                        return ret;
                    }

                    progressCounter++;
                    if (progressCounter % 20 == 0 && totalDurationUs > 0) {
                        int64_t curUs = av_rescale_q(nextPts, encGuard.ctx->time_base, AVRational{1, AV_TIME_BASE});
                        float p = static_cast<float>(curUs) / static_cast<float>(totalDurationUs);
                        reportProgress(env, listener, 0.08f + std::min(0.88f, p * 0.88f), "Encoding audio stream...");
                    }
                    av_frame_unref(decFrame.frame);
                }
            }
        }
        av_packet_unref(inPkt.pkt);
    }

    avcodec_send_packet(decGuard.ctx, nullptr);
    while (true) {
        int rRet = avcodec_receive_frame(decGuard.ctx, decFrame.frame);
        if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
        if (rRet < 0) break;
        ret = pushResampledFrame(
            const_cast<const uint8_t**>(decFrame.frame->extended_data),
            decFrame.frame->nb_samples
        );
        av_frame_unref(decFrame.frame);
        if (ret < 0) return ret;
    }

    while (swr_get_delay(swrGuard.ctx, srcSr) > 0) {
        int prevSize = av_audio_fifo_size(fifoGuard.fifo);
        ret = pushResampledFrame(nullptr, 0);
        if (ret < 0 || av_audio_fifo_size(fifoGuard.fifo) == prevSize) break;
    }

    ret = drainFifoAndEncode(true);
    if (ret < 0) return ret;

    avcodec_send_frame(encGuard.ctx, nullptr);
    while (true) {
        int rRet = avcodec_receive_packet(encGuard.ctx, outPkt.pkt);
        if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
        if (rRet < 0) return rRet;
        av_packet_rescale_ts(outPkt.pkt, encGuard.ctx->time_base, outStream->time_base);
        outPkt.pkt->stream_index = 0;
        av_interleaved_write_frame(outGuard.ctx, outPkt.pkt);
        av_packet_unref(outPkt.pkt);
    }

    ret = av_write_trailer(outGuard.ctx);
    if (ret < 0) {
        setConvError("Failed to finalize output file: " + ffmpegErrStr(ret));
        return ret;
    }

    reportProgress(env, listener, 1.0f, "Conversion complete.");
    return 0;
}

class AudioStreamFloatReader {
public:
    int open(const std::string& path, int targetSr, int targetCh, int64_t startOffsetMs) {
        int ret = avformat_open_input(&inGuard_.ctx, path.c_str(), nullptr, nullptr);
        if (ret < 0) {
            setConvError("Failed to open mixer input: " + ffmpegErrStr(ret));
            return ret;
        }
        ret = avformat_find_stream_info(inGuard_.ctx, nullptr);
        if (ret < 0) {
            setConvError("Failed to inspect mixer stream: " + ffmpegErrStr(ret));
            return ret;
        }
        audioIdx_ = av_find_best_stream(inGuard_.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
        if (audioIdx_ < 0) {
            setConvError("No audio stream found in selected file.");
            return AVERROR_STREAM_NOT_FOUND;
        }

        inStream_ = inGuard_.ctx->streams[audioIdx_];
        const AVCodec* decoder = avcodec_find_decoder(inStream_->codecpar->codec_id);
        if (!decoder) {
            setConvError("Unsupported audio codec in mixer input.");
            return AVERROR_DECODER_NOT_FOUND;
        }

        decGuard_.ctx = avcodec_alloc_context3(decoder);
        if (!decGuard_.ctx) return AVERROR(ENOMEM);
        ret = avcodec_parameters_to_context(decGuard_.ctx, inStream_->codecpar);
        if (ret < 0) return ret;
        decGuard_.ctx->pkt_timebase = inStream_->time_base;
        ret = avcodec_open2(decGuard_.ctx, decoder, nullptr);
        if (ret < 0) {
            setConvError("Failed to open mixer decoder: " + ffmpegErrStr(ret));
            return ret;
        }

        srcSr_ = decGuard_.ctx->sample_rate > 0 ? decGuard_.ctx->sample_rate : 44100;
        srcCh_ = decGuard_.ctx->ch_layout.nb_channels > 0 ? decGuard_.ctx->ch_layout.nb_channels : 2;
        targetSr_ = targetSr;
        targetCh_ = targetCh;

        if (inStream_->duration != AV_NOPTS_VALUE && inStream_->time_base.den > 0) {
            durationMs_ = av_rescale_q(inStream_->duration, inStream_->time_base, AVRational{1, 1000});
        } else if (inGuard_.ctx->duration != AV_NOPTS_VALUE) {
            durationMs_ = inGuard_.ctx->duration / 1000LL;
        }

        ret = initResampler();
        if (ret < 0) return ret;

        fifoGuard_.fifo = av_audio_fifo_alloc(AV_SAMPLE_FMT_FLT, targetCh_, 16384);
        if (!fifoGuard_.fifo) return AVERROR(ENOMEM);

        if (startOffsetMs > 0) {
            int64_t seekUs = startOffsetMs * 1000LL;
            if (durationMs_ > 0 && seekUs >= durationMs_ * 1000LL) {
                seekUs = 0;
            }
            if (seekUs > 0) {
                startTrimUs_ = seekUs;
                int64_t seekTs = av_rescale_q(seekUs, AVRational{1, AV_TIME_BASE}, inStream_->time_base);
                av_seek_frame(inGuard_.ctx, audioIdx_, seekTs, AVSEEK_FLAG_BACKWARD);
                avcodec_flush_buffers(decGuard_.ctx);
            }
        }
        return 0;
    }

    int srcSampleRate() const { return srcSr_; }
    int srcChannels() const { return srcCh_; }
    int64_t durationMs() const { return durationMs_; }
    bool isEofReached() const { return eof_ && av_audio_fifo_size(fifoGuard_.fifo) == 0; }

    int readFrames(float* outInterleaved, int requestedFrames, bool loopOnEof) {
        if (requestedFrames <= 0 || !outInterleaved) return 0;
        int loopAttempts = 0;

        while (av_audio_fifo_size(fifoGuard_.fifo) < requestedFrames) {
            if (!eof_) {
                int stepRet = decodeMoreIntoFifo();
                if (stepRet < 0) return stepRet;
                continue;
            }
            if (loopOnEof && totalDecodedFrames_ > 0 && loopAttempts < 2) {
                loopAttempts++;
                int rRet = rewindToStart();
                if (rRet < 0) return rRet;
                continue;
            }
            break;
        }

        int avail = av_audio_fifo_size(fifoGuard_.fifo);
        int toRead = std::min(requestedFrames, avail);
        if (toRead > 0) {
            void* outPtrs[1] = { outInterleaved };
            int actuallyRead = av_audio_fifo_read(fifoGuard_.fifo, outPtrs, toRead);
            if (actuallyRead < 0) return actuallyRead;
            return actuallyRead;
        }
        return 0;
    }

private:
    int initResampler() {
        AVChannelLayout inLayout{};
        if (decGuard_.ctx->ch_layout.nb_channels > 0) {
            av_channel_layout_copy(&inLayout, &decGuard_.ctx->ch_layout);
        } else {
            av_channel_layout_default(&inLayout, srcCh_);
        }
        AVChannelLayout outLayout{};
        av_channel_layout_default(&outLayout, targetCh_);

        int ret = swr_alloc_set_opts2(
            &swrGuard_.ctx,
            &outLayout,
            AV_SAMPLE_FMT_FLT,
            targetSr_,
            &inLayout,
            decGuard_.ctx->sample_fmt,
            srcSr_,
            0,
            nullptr
        );
        av_channel_layout_uninit(&inLayout);
        av_channel_layout_uninit(&outLayout);
        if (ret < 0 || !swrGuard_.ctx || swr_init(swrGuard_.ctx) < 0) {
            setConvError("Failed to initialize mixer SwrContext.");
            return ret < 0 ? ret : AVERROR_UNKNOWN;
        }
        return 0;
    }

    int pushFrameToFifo(const uint8_t** inData, int inSamples) {
        int dstNb = av_rescale_rnd(
            swr_get_delay(swrGuard_.ctx, srcSr_) + inSamples,
            targetSr_,
            srcSr_,
            AV_ROUND_UP
        );
        if (dstNb <= 0) return 0;

        resampBuf_.resize(static_cast<size_t>(dstNb) * static_cast<size_t>(targetCh_));
        uint8_t* outPtrs[1] = { reinterpret_cast<uint8_t*>(resampBuf_.data()) };
        int conv = swr_convert(swrGuard_.ctx, outPtrs, dstNb, inData, inSamples);
        if (conv < 0) return conv;
        if (conv > 0) {
            if (av_audio_fifo_realloc(fifoGuard_.fifo, av_audio_fifo_size(fifoGuard_.fifo) + conv) < 0) {
                return AVERROR(ENOMEM);
            }
            void* writePtrs[1] = { resampBuf_.data() };
            av_audio_fifo_write(fifoGuard_.fifo, writePtrs, conv);
            totalDecodedFrames_ += conv;
        }
        return 0;
    }

    int decodeMoreIntoFifo() {
        while (av_read_frame(inGuard_.ctx, pktGuard_.pkt) >= 0) {
            if (pktGuard_.pkt->stream_index != audioIdx_) {
                av_packet_unref(pktGuard_.pkt);
                continue;
            }
            int sRet = avcodec_send_packet(decGuard_.ctx, pktGuard_.pkt);
            av_packet_unref(pktGuard_.pkt);
            if (sRet < 0) continue;

            while (true) {
                int rRet = avcodec_receive_frame(decGuard_.ctx, decFrame_.frame);
                if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                if (rRet < 0) return rRet;

                if (startTrimUs_ > 0 && decFrame_.frame->pts != AV_NOPTS_VALUE) {
                    int64_t ptsUs = av_rescale_q(
                        decFrame_.frame->pts,
                        inStream_->time_base,
                        AVRational{1, AV_TIME_BASE}
                    );
                    if (ptsUs < startTrimUs_ - 40000LL) {
                        av_frame_unref(decFrame_.frame);
                        continue;
                    }
                    startTrimUs_ = 0;
                }

                int pRet = pushFrameToFifo(
                    const_cast<const uint8_t**>(decFrame_.frame->extended_data),
                    decFrame_.frame->nb_samples
                );
                av_frame_unref(decFrame_.frame);
                if (pRet < 0) return pRet;
                return 0;
            }
        }

        // Reached EOF: flush decoder and resampler
        avcodec_send_packet(decGuard_.ctx, nullptr);
        while (true) {
            int rRet = avcodec_receive_frame(decGuard_.ctx, decFrame_.frame);
            if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
            if (rRet < 0) break;
            int pRet = pushFrameToFifo(
                const_cast<const uint8_t**>(decFrame_.frame->extended_data),
                decFrame_.frame->nb_samples
            );
            av_frame_unref(decFrame_.frame);
            if (pRet < 0) return pRet;
        }
        while (swr_get_delay(swrGuard_.ctx, srcSr_) > 0) {
            int before = av_audio_fifo_size(fifoGuard_.fifo);
            if (pushFrameToFifo(nullptr, 0) < 0 || av_audio_fifo_size(fifoGuard_.fifo) == before) break;
        }
        eof_ = true;
        return 0;
    }

    int rewindToStart() {
        int seekRet = av_seek_frame(inGuard_.ctx, audioIdx_, 0, AVSEEK_FLAG_BACKWARD);
        if (seekRet < 0) {
            return seekRet;
        }
        avcodec_flush_buffers(decGuard_.ctx);
        swr_close(swrGuard_.ctx);
        int initRet = swr_init(swrGuard_.ctx);
        if (initRet < 0) return initRet;
        startTrimUs_ = 0;
        eof_ = false;
        return 0;
    }

    FormatInputGuard inGuard_;
    AVStream* inStream_ = nullptr;
    CodecContextGuard decGuard_;
    SwrGuard swrGuard_;
    FifoGuard fifoGuard_;
    PacketGuard pktGuard_;
    FrameGuard decFrame_;
    std::vector<float> resampBuf_;
    int audioIdx_ = -1;
    int srcSr_ = 44100;
    int srcCh_ = 2;
    int targetSr_ = 44100;
    int targetCh_ = 2;
    int64_t durationMs_ = 0;
    int64_t startTrimUs_ = 0;
    int64_t totalDecodedFrames_ = 0;
    bool eof_ = false;
};

inline float softLimitSample(float x) {
    float ax = std::fabs(x);
    if (ax <= 0.85f) return x;
    float excess = ax - 0.85f;
    float limited = 0.85f + 0.15f * std::tanh(excess / 0.15f);
    return (x >= 0.0f) ? limited : -limited;
}

int mixAudioInternal(
    JNIEnv* env,
    const std::string& voicePath,
    const std::string& musicPath,
    const std::string& outputPath,
    const std::string& muxerNameReq,
    const std::string& codecNameReq,
    int bitrateKbps,
    int sampleRateHz,
    float voiceVolume,
    float musicVolume,
    int64_t voiceDelayMs,
    int64_t musicOffsetMs,
    bool loopMusic,
    bool matchVoiceDuration,
    bool autoDuck,
    int64_t musicFadeInMs,
    int64_t musicFadeOutMs,
    jobject listener
) {
    g_conv_last_error.clear();
    resetConvProgressThrottle();
    reportProgress(env, listener, 0.02f, "Opening tracks in FFmpeg 6.1.0 mixer...");

    // Probe sample rate & channel count from both inputs first
    int probeVoiceSr = 44100, probeVoiceCh = 2;
    int probeMusicSr = 44100, probeMusicCh = 2;
    int64_t probeVoiceDurMs = 0, probeMusicDurMs = 0;
    auto probeStream = [](const std::string& path, int& outSr, int& outCh, int64_t& outDurMs) -> int {
        FormatInputGuard g;
        int r = avformat_open_input(&g.ctx, path.c_str(), nullptr, nullptr);
        if (r < 0) return r;
        r = avformat_find_stream_info(g.ctx, nullptr);
        if (r < 0) return r;
        int idx = av_find_best_stream(g.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
        if (idx < 0) return AVERROR_STREAM_NOT_FOUND;
        AVStream* st = g.ctx->streams[idx];
        if (st->codecpar->sample_rate > 0) outSr = st->codecpar->sample_rate;
        if (st->codecpar->ch_layout.nb_channels > 0) outCh = st->codecpar->ch_layout.nb_channels;
        if (st->duration != AV_NOPTS_VALUE && st->time_base.den > 0) {
            outDurMs = av_rescale_q(st->duration, st->time_base, AVRational{1, 1000});
        } else if (g.ctx->duration != AV_NOPTS_VALUE) {
            outDurMs = g.ctx->duration / 1000LL;
        }
        return 0;
    };

    int ret = probeStream(voicePath, probeVoiceSr, probeVoiceCh, probeVoiceDurMs);
    if (ret < 0) {
        setConvError("Failed to open primary audio track: " + ffmpegErrStr(ret));
        return ret;
    }
    ret = probeStream(musicPath, probeMusicSr, probeMusicCh, probeMusicDurMs);
    if (ret < 0) {
        setConvError("Failed to open background music track: " + ffmpegErrStr(ret));
        return ret;
    }

    std::string activeCodec = codecNameReq.empty() ? "libmp3lame" : codecNameReq;
    std::string activeMuxer = muxerNameReq.empty() ? "mp3" : muxerNameReq;
    const bool isMp3Target = (activeCodec == "libmp3lame" || activeMuxer == "mp3");

    const AVCodec* encoder = avcodec_find_encoder_by_name(activeCodec.c_str());
    if (!encoder && isMp3Target) {
        encoder = avcodec_find_encoder(AV_CODEC_ID_MP3);
    } else if (!encoder && activeCodec == "vorbis" && activeMuxer == "ogg") {
        encoder = avcodec_find_encoder_by_name("opus");
        if (encoder) activeCodec = "opus";
    }
    if (!encoder) {
        setConvError("Encoder '" + activeCodec + "' not found in FFmpeg 6.1.0 build.");
        return AVERROR_ENCODER_NOT_FOUND;
    }

    int desiredSr = (sampleRateHz > 0) ? sampleRateHz : std::max(probeVoiceSr, probeMusicSr);
    int targetSr = isMp3Target
        ? snapToMp3SampleRate(desiredSr)
        : snapSampleRateForCodec(activeCodec, encoder, desiredSr, bitrateKbps);
    int targetCh = std::max(1, std::min(2, std::max(probeVoiceCh, probeMusicCh)));

    AudioStreamFloatReader voiceReader;
    ret = voiceReader.open(voicePath, targetSr, targetCh, 0);
    if (ret < 0) return ret;

    AudioStreamFloatReader musicReader;
    ret = musicReader.open(musicPath, targetSr, targetCh, std::max<int64_t>(0, musicOffsetMs));
    if (ret < 0) return ret;

    FormatOutputGuard outGuard;
    ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, activeMuxer.c_str(), outputPath.c_str());
    if ((ret < 0 || !outGuard.ctx) && activeMuxer == "ipod") {
        ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "mp4", outputPath.c_str());
    } else if ((ret < 0 || !outGuard.ctx) && activeMuxer == "opus") {
        ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "ogg", outputPath.c_str());
    }
    if (ret < 0 || !outGuard.ctx) {
        setConvError("Failed to create mixed output container (" + activeMuxer + "): " + ffmpegErrStr(ret));
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    AVStream* outStream = avformat_new_stream(outGuard.ctx, nullptr);
    if (!outStream) return AVERROR(ENOMEM);

    CodecContextGuard encGuard;
    encGuard.ctx = avcodec_alloc_context3(encoder);
    if (!encGuard.ctx) return AVERROR(ENOMEM);
    encGuard.ctx->strict_std_compliance = FF_COMPLIANCE_EXPERIMENTAL;
    encGuard.ctx->sample_rate = targetSr;
    av_channel_layout_default(&encGuard.ctx->ch_layout, targetCh);
    encGuard.ctx->time_base = AVRational{1, targetSr};
    encGuard.ctx->sample_fmt = pickEncoderSampleFormat(encoder);

    if (activeCodec == "libmp3lame" || encoder->id == AV_CODEC_ID_MP3) {
        int snapped = snapCbrBitrateForSampleRate(bitrateKbps > 0 ? bitrateKbps : 192, targetSr);
        encGuard.ctx->bit_rate = static_cast<int64_t>(snapped) * 1000LL;
        av_opt_set_int(encGuard.ctx->priv_data, "abr", 0, 0);
    } else if (!isLosslessOrPcmCodec(activeCodec)) {
        int effKbps = std::max(32, std::min(510, bitrateKbps > 0 ? bitrateKbps : 192));
        encGuard.ctx->bit_rate = static_cast<int64_t>(effKbps) * 1000LL;
    }
    if (outGuard.ctx->oformat->flags & AVFMT_GLOBALHEADER) {
        encGuard.ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    }

    ret = avcodec_open2(encGuard.ctx, encoder, nullptr);
    if (ret < 0) {
        setConvError("Failed to open mixer encoder (" + activeCodec + "): " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avcodec_parameters_from_context(outStream->codecpar, encGuard.ctx);
    if (ret < 0) return ret;
    outStream->time_base = encGuard.ctx->time_base;

    if (!(outGuard.ctx->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&outGuard.ctx->pb, outputPath.c_str(), AVIO_FLAG_WRITE);
        if (ret < 0) {
            setConvError("Failed to open mixed output file: " + ffmpegErrStr(ret));
            return ret;
        }
    }
    ret = avformat_write_header(outGuard.ctx, nullptr);
    if (ret < 0) {
        setConvError("Failed to write mixed output header: " + ffmpegErrStr(ret));
        return ret;
    }

    AVChannelLayout fltLayout{};
    av_channel_layout_default(&fltLayout, targetCh);
    SwrGuard encSwr;
    ret = swr_alloc_set_opts2(
        &encSwr.ctx,
        &encGuard.ctx->ch_layout,
        encGuard.ctx->sample_fmt,
        targetSr,
        &fltLayout,
        AV_SAMPLE_FMT_FLT,
        targetSr,
        0,
        nullptr
    );
    av_channel_layout_uninit(&fltLayout);
    if (ret < 0 || !encSwr.ctx || swr_init(encSwr.ctx) < 0) {
        setConvError("Failed to initialize mixer output resampler.");
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    const int codecFrameSize = encGuard.ctx->frame_size;
    const int frameSize = (codecFrameSize > 0) ? codecFrameSize : 1024;
    const bool supportsSmallLastFrame = (codecFrameSize <= 0) ||
        ((encoder->capabilities & AV_CODEC_CAP_SMALL_LAST_FRAME) != 0);

    FifoGuard encFifo;
    encFifo.fifo = av_audio_fifo_alloc(encGuard.ctx->sample_fmt, targetCh, frameSize * 8);
    if (!encFifo.fifo) return AVERROR(ENOMEM);

    PacketGuard outPkt;
    FrameGuard resampFrame;
    int64_t nextPts = 0;

    auto drainMixFifo = [&](bool flushAll) -> int {
        while (av_audio_fifo_size(encFifo.fifo) >= frameSize ||
               (flushAll && av_audio_fifo_size(encFifo.fifo) > 0)) {
            int avail = av_audio_fifo_size(encFifo.fifo);
            int curFrames = std::min(frameSize, avail);
            int allocFrames = (!supportsSmallLastFrame && curFrames < frameSize) ? frameSize : curFrames;

            FrameGuard encFrame;
            encFrame.frame->nb_samples = allocFrames;
            av_channel_layout_copy(&encFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
            encFrame.frame->format = encGuard.ctx->sample_fmt;
            encFrame.frame->sample_rate = targetSr;
            int gRet = av_frame_get_buffer(encFrame.frame, 0);
            if (gRet < 0) return gRet;

            if (allocFrames > curFrames) {
                av_samples_set_silence(
                    encFrame.frame->data,
                    0,
                    allocFrames,
                    targetCh,
                    encGuard.ctx->sample_fmt
                );
            }
            int read = av_audio_fifo_read(
                encFifo.fifo,
                reinterpret_cast<void**>(encFrame.frame->data),
                curFrames
            );
            if (read < curFrames && allocFrames == curFrames) {
                encFrame.frame->nb_samples = read;
            }
            encFrame.frame->pts = nextPts;
            nextPts += encFrame.frame->nb_samples;

            int sRet = avcodec_send_frame(encGuard.ctx, encFrame.frame);
            if (sRet < 0) return sRet;
            while (true) {
                int rRet = avcodec_receive_packet(encGuard.ctx, outPkt.pkt);
                if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                if (rRet < 0) return rRet;
                av_packet_rescale_ts(outPkt.pkt, encGuard.ctx->time_base, outStream->time_base);
                outPkt.pkt->stream_index = 0;
                int wRet = av_interleaved_write_frame(outGuard.ctx, outPkt.pkt);
                av_packet_unref(outPkt.pkt);
                if (wRet < 0) return wRet;
            }
        }
        return 0;
    };

    auto encodeMixedChunk = [&](const float* interleaved, int nFrames) -> int {
        if (nFrames <= 0) return 0;
        int dstNb = av_rescale_rnd(
            swr_get_delay(encSwr.ctx, targetSr) + nFrames,
            targetSr,
            targetSr,
            AV_ROUND_UP
        );
        av_frame_unref(resampFrame.frame);
        resampFrame.frame->nb_samples = dstNb;
        av_channel_layout_copy(&resampFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
        resampFrame.frame->format = encGuard.ctx->sample_fmt;
        resampFrame.frame->sample_rate = targetSr;
        int gRet = av_frame_get_buffer(resampFrame.frame, 0);
        if (gRet < 0) return gRet;

        const uint8_t* inPtrs[1] = { reinterpret_cast<const uint8_t*>(interleaved) };
        int conv = swr_convert(encSwr.ctx, resampFrame.frame->data, dstNb, inPtrs, nFrames);
        if (conv < 0) return conv;
        if (conv > 0) {
            if (av_audio_fifo_realloc(encFifo.fifo, av_audio_fifo_size(encFifo.fifo) + conv) < 0) {
                return AVERROR(ENOMEM);
            }
            av_audio_fifo_write(encFifo.fifo, reinterpret_cast<void**>(resampFrame.frame->data), conv);
            return drainMixFifo(false);
        }
        return 0;
    };

    const int64_t voiceDelayFrames = (std::max<int64_t>(0, voiceDelayMs) * targetSr) / 1000LL;
    const int64_t voiceEstFrames = voiceDelayFrames + (std::max<int64_t>(0, probeVoiceDurMs) * targetSr) / 1000LL;
    const int64_t musicRemMs = std::max<int64_t>(0, probeMusicDurMs - std::max<int64_t>(0, musicOffsetMs));
    const int64_t musicEstFrames = (musicRemMs * targetSr) / 1000LL;
    const int64_t estTotalFrames = matchVoiceDuration
        ? voiceEstFrames
        : std::max(voiceEstFrames, musicEstFrames);

    const int64_t fadeInFrames = (std::max<int64_t>(0, musicFadeInMs) * targetSr) / 1000LL;
    const int64_t fadeOutFrames = (std::max<int64_t>(0, musicFadeOutMs) * targetSr) / 1000LL;
    const float safeVoiceVol = std::max(0.0f, std::min(3.0f, voiceVolume));
    const float safeMusicVol = std::max(0.0f, std::min(3.0f, musicVolume));

    // Smooth voice activity envelope follower for auto-ducking
    const float envAttack = 1.0f - std::exp(-1.0f / (0.012f * static_cast<float>(targetSr)));
    const float envRelease = 1.0f - std::exp(-1.0f / (0.280f * static_cast<float>(targetSr)));
    const float duckAttack = 1.0f - std::exp(-1.0f / (0.030f * static_cast<float>(targetSr)));
    const float duckRelease = 1.0f - std::exp(-1.0f / (0.350f * static_cast<float>(targetSr)));
    float voiceEnv = 0.0f;
    float currentDuckGain = 1.0f;

    constexpr int kChunkFrames = 4096;
    std::vector<float> voiceBuf(static_cast<size_t>(kChunkFrames) * static_cast<size_t>(targetCh));
    std::vector<float> musicBuf(static_cast<size_t>(kChunkFrames) * static_cast<size_t>(targetCh));
    std::vector<float> mixBuf(static_cast<size_t>(kChunkFrames) * static_cast<size_t>(targetCh));

    int64_t globalFrame = 0;
    bool voiceFinished = false;
    bool musicFinished = false;

    reportProgress(env, listener, 0.06f, "Mixing voice & background music (FFmpeg 6.1.0)...");

    while (true) {
        int voiceRead = 0;
        std::fill(voiceBuf.begin(), voiceBuf.end(), 0.0f);

        if (!voiceFinished) {
            if (globalFrame + kChunkFrames <= voiceDelayFrames) {
                voiceRead = kChunkFrames; // Pure delay silence before voice starts
            } else if (globalFrame < voiceDelayFrames) {
                int silenceLead = static_cast<int>(voiceDelayFrames - globalFrame);
                int needVoice = kChunkFrames - silenceLead;
                int actual = voiceReader.readFrames(
                    voiceBuf.data() + static_cast<size_t>(silenceLead) * static_cast<size_t>(targetCh),
                    needVoice,
                    false
                );
                if (actual < 0) return actual;
                voiceRead = silenceLead + actual;
                if (actual < needVoice || voiceReader.isEofReached()) {
                    voiceFinished = true;
                }
            } else {
                int actual = voiceReader.readFrames(voiceBuf.data(), kChunkFrames, false);
                if (actual < 0) return actual;
                voiceRead = actual;
                if (actual < kChunkFrames || voiceReader.isEofReached()) {
                    voiceFinished = true;
                }
            }
        }

        int musicRead = 0;
        std::fill(musicBuf.begin(), musicBuf.end(), 0.0f);
        const bool canLoopMusicNow = loopMusic && !voiceFinished;
        if (!musicFinished) {
            int actual = musicReader.readFrames(musicBuf.data(), kChunkFrames, canLoopMusicNow);
            if (actual < 0) return actual;
            musicRead = actual;
            if (!canLoopMusicNow && (actual < kChunkFrames || musicReader.isEofReached())) {
                musicFinished = true;
            }
        }

        int outFrames = 0;
        if (matchVoiceDuration) {
            outFrames = voiceRead;
        } else {
            outFrames = std::max(voiceRead, musicRead);
        }

        if (outFrames <= 0) break;

        for (int f = 0; f < outFrames; ++f) {
            int64_t gf = globalFrame + f;

            float musicFade = 1.0f;
            if (fadeInFrames > 0 && gf < fadeInFrames) {
                musicFade *= static_cast<float>(gf) / static_cast<float>(fadeInFrames);
            }
            if (fadeOutFrames > 0 && estTotalFrames > fadeOutFrames && gf >= (estTotalFrames - fadeOutFrames)) {
                int64_t rem = std::max<int64_t>(0, estTotalFrames - gf);
                musicFade *= static_cast<float>(rem) / static_cast<float>(fadeOutFrames);
            }

            float duckFactor = 1.0f;
            if (autoDuck) {
                float framePeak = 0.0f;
                for (int c = 0; c < targetCh; ++c) {
                    float vs = std::fabs(voiceBuf[static_cast<size_t>(f) * static_cast<size_t>(targetCh) + static_cast<size_t>(c)]);
                    if (vs > framePeak) framePeak = vs;
                }
                float coeff = (framePeak > voiceEnv) ? envAttack : envRelease;
                voiceEnv += coeff * (framePeak - voiceEnv);
                float targetDuck = (voiceEnv > 0.018f) ? 0.30f : 1.0f;
                float dCoeff = (targetDuck < currentDuckGain) ? duckAttack : duckRelease;
                currentDuckGain += dCoeff * (targetDuck - currentDuckGain);
                duckFactor = currentDuckGain;
            }

            float effMusicGain = safeMusicVol * musicFade * duckFactor;
            for (int c = 0; c < targetCh; ++c) {
                size_t idx = static_cast<size_t>(f) * static_cast<size_t>(targetCh) + static_cast<size_t>(c);
                float mixed = voiceBuf[idx] * safeVoiceVol + musicBuf[idx] * effMusicGain;
                mixBuf[idx] = softLimitSample(mixed);
            }
        }

        ret = encodeMixedChunk(mixBuf.data(), outFrames);
        if (ret < 0) return ret;
        globalFrame += outFrames;

        if (estTotalFrames > 0) {
            float prog = std::min(0.92f, static_cast<float>(globalFrame) / static_cast<float>(estTotalFrames) * 0.92f);
            std::string mixMsg = "Mixing & encoding (" + activeCodec + ")...";
            reportProgress(env, listener, 0.06f + prog, mixMsg.c_str());
        }

        if (matchVoiceDuration && voiceFinished) break;
        if (!matchVoiceDuration && voiceFinished && musicFinished) break;
    }

    if (globalFrame == 0) {
        setConvError("Mixed audio output is empty.");
        return AVERROR_INVALIDDATA;
    }

    while (swr_get_delay(encSwr.ctx, targetSr) > 0) {
        int prevSize = av_audio_fifo_size(encFifo.fifo);
        int dstNb = static_cast<int>(swr_get_delay(encSwr.ctx, targetSr)) + 64;
        av_frame_unref(resampFrame.frame);
        resampFrame.frame->nb_samples = dstNb;
        av_channel_layout_copy(&resampFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
        resampFrame.frame->format = encGuard.ctx->sample_fmt;
        resampFrame.frame->sample_rate = targetSr;
        if (av_frame_get_buffer(resampFrame.frame, 0) < 0) break;
        int conv = swr_convert(encSwr.ctx, resampFrame.frame->data, dstNb, nullptr, 0);
        if (conv <= 0) break;
        if (av_audio_fifo_realloc(encFifo.fifo, av_audio_fifo_size(encFifo.fifo) + conv) < 0) break;
        av_audio_fifo_write(encFifo.fifo, reinterpret_cast<void**>(resampFrame.frame->data), conv);
        if (av_audio_fifo_size(encFifo.fifo) == prevSize) break;
    }

    ret = drainMixFifo(true);
    if (ret < 0) return ret;

    avcodec_send_frame(encGuard.ctx, nullptr);
    while (true) {
        int rRet = avcodec_receive_packet(encGuard.ctx, outPkt.pkt);
        if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
        if (rRet < 0) return rRet;
        av_packet_rescale_ts(outPkt.pkt, encGuard.ctx->time_base, outStream->time_base);
        outPkt.pkt->stream_index = 0;
        av_interleaved_write_frame(outGuard.ctx, outPkt.pkt);
        av_packet_unref(outPkt.pkt);
    }

    ret = av_write_trailer(outGuard.ctx);
    if (ret < 0) {
        setConvError("Failed to finalize mixed audio file: " + ffmpegErrStr(ret));
        return ret;
    }

    reportProgress(env, listener, 1.0f, "Audio mix complete.");
    return 0;
}

#endif // FFMPEG_CONVERTER_ENABLED

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeGetConverterEngineInfo(
    JNIEnv* env,
    jobject /* thiz */
) {
#if FFMPEG_CONVERTER_ENABLED
    std::string info = std::string("FFmpeg ") + av_version_info() + " + LAME (libabrconverter.so)";
    return env->NewStringUTF(info.c_str());
#else
    return env->NewStringUTF("FFmpeg 6.1.0 ABR/VBR/CBR Native Stub (awaiting NDK FFmpeg build)");
#endif
}

JNIEXPORT jstring JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeGetConverterLastError(
    JNIEnv* env,
    jobject /* thiz */
) {
    return env->NewStringUTF(g_conv_last_error.c_str());
}

JNIEXPORT jobjectArray JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeGetSupportedFormats(
    JNIEnv* env,
    jobject /* thiz */
) {
    static const char* kFormats[] = {
        "mp3", "m4a", "m4b", "m4c", "m4d", "aac", "mp4", "3gp", "3g2", "3ga",
        "alac", "flac", "ogg", "oga", "opus", "wma", "asf", "wav", "amr",
        "amrnb", "amrwb", "awb", "wv", "mp2", "mp1", "ac3", "eac3",
        "aiff", "aif", "aifc", "au", "snd", "caf", "w64", "ape", "tta",
        "tak", "mpc", "shn", "dts", "mlp", "truehd", "dsf", "dff",
        "mka", "webm", "spx", "gsm", "sbc", "ra", "rm", "oma", "voc",
        "m4r", "m4p", "mov"
    };
    const jsize len = static_cast<jsize>(sizeof(kFormats) / sizeof(kFormats[0]));
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(len, strCls, nullptr);
    for (jsize i = 0; i < len; ++i) {
        jstring s = env->NewStringUTF(kFormats[i]);
        env->SetObjectArrayElement(arr, i, s);
        env->DeleteLocalRef(s);
    }
    env->DeleteLocalRef(strCls);
    return arr;
}

JNIEXPORT jlongArray JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeProbeAudioInfo(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jInputPath
) {
#if FFMPEG_CONVERTER_ENABLED
    const std::string inputPath = jstringToStdString(env, jInputPath);
    FormatInputGuard inGuard;
    if (avformat_open_input(&inGuard.ctx, inputPath.c_str(), nullptr, nullptr) < 0) {
        return nullptr;
    }
    if (avformat_find_stream_info(inGuard.ctx, nullptr) < 0) {
        return nullptr;
    }
    int audioIdx = av_find_best_stream(inGuard.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audioIdx < 0) return nullptr;

    AVStream* st = inGuard.ctx->streams[audioIdx];
    int64_t durationMs = 0;
    if (st->duration != AV_NOPTS_VALUE && st->time_base.den > 0) {
        durationMs = av_rescale_q(st->duration, st->time_base, AVRational{1, 1000});
    } else if (inGuard.ctx->duration != AV_NOPTS_VALUE) {
        durationMs = inGuard.ctx->duration / 1000LL;
    }

    int64_t sampleRate = st->codecpar->sample_rate > 0 ? st->codecpar->sample_rate : 44100;
    int64_t channels = st->codecpar->ch_layout.nb_channels > 0 ? st->codecpar->ch_layout.nb_channels : 2;
    int64_t bitrateBps = st->codecpar->bit_rate > 0 ? st->codecpar->bit_rate : inGuard.ctx->bit_rate;
    if (bitrateBps <= 0) bitrateBps = 192000;

    jlong values[4] = {durationMs, sampleRate, channels, bitrateBps};
    jlongArray out = env->NewLongArray(4);
    env->SetLongArrayRegion(out, 0, 4, values);
    return out;
#else
    (void)jInputPath;
    return nullptr;
#endif
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeDecodeToPcmFile(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jInputPath,
    jstring jOutputPcmPath,
    jint targetSampleRateHz,
    jint targetChannels,
    jobject listener
) {
#if FFMPEG_CONVERTER_ENABLED
    g_conv_last_error.clear();
    resetConvProgressThrottle();
    const std::string inputPath = jstringToStdString(env, jInputPath);
    const std::string outputPcmPath = jstringToStdString(env, jOutputPcmPath);

    reportProgress(env, listener, 0.05f, "Decoding source via FFmpeg 6.1.0...");

    FormatInputGuard inGuard;
    int ret = avformat_open_input(&inGuard.ctx, inputPath.c_str(), nullptr, nullptr);
    if (ret < 0) {
        setConvError("Failed to open input audio: " + ffmpegErrStr(ret));
        return ret;
    }
    ret = avformat_find_stream_info(inGuard.ctx, nullptr);
    if (ret < 0) {
        setConvError("Failed to read stream metadata: " + ffmpegErrStr(ret));
        return ret;
    }
    int audioIdx = av_find_best_stream(inGuard.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audioIdx < 0) {
        setConvError("No audio stream found.");
        return AVERROR_STREAM_NOT_FOUND;
    }

    AVStream* inStream = inGuard.ctx->streams[audioIdx];
    const AVCodec* decoder = avcodec_find_decoder(inStream->codecpar->codec_id);
    if (!decoder) {
        setConvError("No decoder available for input codec.");
        return AVERROR_DECODER_NOT_FOUND;
    }

    CodecContextGuard decGuard;
    decGuard.ctx = avcodec_alloc_context3(decoder);
    if (!decGuard.ctx) return AVERROR(ENOMEM);
    ret = avcodec_parameters_to_context(decGuard.ctx, inStream->codecpar);
    if (ret < 0) return ret;
    decGuard.ctx->pkt_timebase = inStream->time_base;
    ret = avcodec_open2(decGuard.ctx, decoder, nullptr);
    if (ret < 0) {
        setConvError("Failed to open decoder: " + ffmpegErrStr(ret));
        return ret;
    }

    int srcSr = decGuard.ctx->sample_rate > 0 ? decGuard.ctx->sample_rate : 44100;
    int srcCh = decGuard.ctx->ch_layout.nb_channels > 0 ? decGuard.ctx->ch_layout.nb_channels : 2;
    int dstSr = targetSampleRateHz > 0 ? targetSampleRateHz : srcSr;
    int dstCh = (targetChannels == 1 || targetChannels == 2) ? targetChannels : std::max(1, std::min(2, srcCh));

    AVChannelLayout inLayout{};
    if (decGuard.ctx->ch_layout.nb_channels > 0) {
        av_channel_layout_copy(&inLayout, &decGuard.ctx->ch_layout);
    } else {
        av_channel_layout_default(&inLayout, srcCh);
    }
    AVChannelLayout outLayout{};
    av_channel_layout_default(&outLayout, dstCh);

    SwrGuard swrGuard;
    ret = swr_alloc_set_opts2(
        &swrGuard.ctx,
        &outLayout,
        AV_SAMPLE_FMT_S16,
        dstSr,
        &inLayout,
        decGuard.ctx->sample_fmt,
        srcSr,
        0,
        nullptr
    );
    av_channel_layout_uninit(&inLayout);
    av_channel_layout_uninit(&outLayout);
    if (ret < 0 || !swrGuard.ctx || swr_init(swrGuard.ctx) < 0) {
        setConvError("Failed to initialize PCM resampler.");
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    FILE* fp = std::fopen(outputPcmPath.c_str(), "wb");
    if (!fp) {
        setConvError("Failed to open temporary PCM file for writing.");
        return AVERROR(EIO);
    }

    int64_t totalDurationUs = 0;
    if (inStream->duration != AV_NOPTS_VALUE && inStream->time_base.den > 0) {
        totalDurationUs = av_rescale_q(inStream->duration, inStream->time_base, AVRational{1, AV_TIME_BASE});
    } else if (inGuard.ctx->duration != AV_NOPTS_VALUE) {
        totalDurationUs = inGuard.ctx->duration;
    }

    PacketGuard inPkt;
    FrameGuard decFrame;
    std::vector<int16_t> outBuf;
    int64_t writtenSamples = 0;

    auto convertAndWrite = [&](const uint8_t** inData, int inSamples) -> int {
        int dstNb = av_rescale_rnd(
            swr_get_delay(swrGuard.ctx, srcSr) + inSamples,
            dstSr,
            srcSr,
            AV_ROUND_UP
        );
        if (dstNb <= 0) return 0;
        outBuf.resize(static_cast<size_t>(dstNb) * static_cast<size_t>(dstCh));
        uint8_t* outPtrs[1] = {reinterpret_cast<uint8_t*>(outBuf.data())};
        int conv = swr_convert(swrGuard.ctx, outPtrs, dstNb, inData, inSamples);
        if (conv < 0) return conv;
        if (conv > 0) {
            std::fwrite(outBuf.data(), sizeof(int16_t), static_cast<size_t>(conv) * static_cast<size_t>(dstCh), fp);
            writtenSamples += conv;
        }
        return 0;
    };

    int pktCount = 0;
    while (av_read_frame(inGuard.ctx, inPkt.pkt) >= 0) {
        if (inPkt.pkt->stream_index == audioIdx) {
            if (avcodec_send_packet(decGuard.ctx, inPkt.pkt) >= 0) {
                while (true) {
                    int rRet = avcodec_receive_frame(decGuard.ctx, decFrame.frame);
                    if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                    if (rRet < 0) {
                        std::fclose(fp);
                        av_packet_unref(inPkt.pkt);
                        return rRet;
                    }
                    ret = convertAndWrite(
                        const_cast<const uint8_t**>(decFrame.frame->extended_data),
                        decFrame.frame->nb_samples
                    );
                    av_frame_unref(decFrame.frame);
                    if (ret < 0) {
                        std::fclose(fp);
                        av_packet_unref(inPkt.pkt);
                        return ret;
                    }
                    pktCount++;
                    if (pktCount % 25 == 0 && totalDurationUs > 0) {
                        int64_t curUs = (writtenSamples * AV_TIME_BASE) / dstSr;
                        float p = static_cast<float>(curUs) / static_cast<float>(totalDurationUs);
                        reportProgress(env, listener, 0.05f + std::min(0.45f, p * 0.45f), "Decoding source audio...");
                    }
                }
            }
        }
        av_packet_unref(inPkt.pkt);
    }

    avcodec_send_packet(decGuard.ctx, nullptr);
    while (true) {
        int rRet = avcodec_receive_frame(decGuard.ctx, decFrame.frame);
        if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
        if (rRet < 0) break;
        convertAndWrite(
            const_cast<const uint8_t**>(decFrame.frame->extended_data),
            decFrame.frame->nb_samples
        );
        av_frame_unref(decFrame.frame);
    }

    while (swr_get_delay(swrGuard.ctx, srcSr) > 0) {
        int64_t before = writtenSamples;
        if (convertAndWrite(nullptr, 0) < 0 || writtenSamples == before) break;
    }

    std::fclose(fp);
    return 0;
#else
    (void)jInputPath;
    (void)jOutputPcmPath;
    (void)targetSampleRateHz;
    (void)targetChannels;
    (void)listener;
    setConvError("FFmpeg 6.1.0 headers not linked in this build.");
    return -1;
#endif
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeConvertAudio(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jInputPath,
    jstring jOutputPath,
    jstring jMuxerName,
    jstring jCodecName,
    jint bitrateMode,
    jint bitrateKbps,
    jint vbrQuality,
    jint sampleRateHz,
    jint channels,
    jobject listener
) {
#if FFMPEG_CONVERTER_ENABLED
    const std::string inputPath = jstringToStdString(env, jInputPath);
    const std::string outputPath = jstringToStdString(env, jOutputPath);
    const std::string muxerName = jstringToStdString(env, jMuxerName);
    const std::string codecName = jstringToStdString(env, jCodecName);
    return convertAudioInternal(
        env,
        inputPath,
        outputPath,
        muxerName,
        codecName,
        bitrateMode,
        bitrateKbps,
        vbrQuality,
        sampleRateHz,
        channels,
        listener
    );
#else
    (void)jInputPath;
    (void)jOutputPath;
    (void)jMuxerName;
    (void)jCodecName;
    (void)bitrateMode;
    (void)bitrateKbps;
    (void)vbrQuality;
    (void)sampleRateHz;
    (void)channels;
    (void)listener;
    setConvError("FFmpeg 6.1.0 headers not linked in this build.");
    return -1;
#endif
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeConvertToMp3(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jInputPath,
    jstring jOutputPath,
    jint bitrateMode,
    jint bitrateKbps,
    jint vbrQuality,
    jint sampleRateHz,
    jint channels,
    jobject listener
) {
#if FFMPEG_CONVERTER_ENABLED
    return convertAudioInternal(
        env,
        jstringToStdString(env, jInputPath),
        jstringToStdString(env, jOutputPath),
        "mp3",
        "libmp3lame",
        bitrateMode,
        bitrateKbps,
        vbrQuality,
        sampleRateHz,
        channels,
        listener
    );
#else
    (void)jInputPath;
    (void)jOutputPath;
    (void)bitrateMode;
    (void)bitrateKbps;
    (void)vbrQuality;
    (void)sampleRateHz;
    (void)channels;
    (void)listener;
    setConvError("FFmpeg 6.1.0 headers not linked in this build.");
    return -1;
#endif
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeMixAudio(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jVoicePath,
    jstring jMusicPath,
    jstring jOutputPath,
    jstring jMuxerName,
    jstring jCodecName,
    jint bitrateKbps,
    jint sampleRateHz,
    jfloat voiceVolume,
    jfloat musicVolume,
    jlong voiceDelayMs,
    jlong musicOffsetMs,
    jboolean loopMusic,
    jboolean matchVoiceDuration,
    jboolean autoDuck,
    jlong musicFadeInMs,
    jlong musicFadeOutMs,
    jobject listener
) {
#if FFMPEG_CONVERTER_ENABLED
    return mixAudioInternal(
        env,
        jstringToStdString(env, jVoicePath),
        jstringToStdString(env, jMusicPath),
        jstringToStdString(env, jOutputPath),
        jstringToStdString(env, jMuxerName),
        jstringToStdString(env, jCodecName),
        bitrateKbps,
        sampleRateHz,
        voiceVolume,
        musicVolume,
        voiceDelayMs,
        musicOffsetMs,
        loopMusic == JNI_TRUE,
        matchVoiceDuration == JNI_TRUE,
        autoDuck == JNI_TRUE,
        musicFadeInMs,
        musicFadeOutMs,
        listener
    );
#else
    (void)jVoicePath;
    (void)jMusicPath;
    (void)jOutputPath;
    (void)jMuxerName;
    (void)jCodecName;
    (void)bitrateKbps;
    (void)sampleRateHz;
    (void)voiceVolume;
    (void)musicVolume;
    (void)voiceDelayMs;
    (void)musicOffsetMs;
    (void)loopMusic;
    (void)matchVoiceDuration;
    (void)autoDuck;
    (void)musicFadeInMs;
    (void)musicFadeOutMs;
    (void)listener;
    setConvError("FFmpeg 6.1.0 headers not linked in this build.");
    return -1;
#endif
}

} // extern "C"
