#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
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

void setConvError(const std::string& msg) {
    g_conv_last_error = msg;
    LOGE("%s", msg.c_str());
}

[[maybe_unused]] void reportProgress(JNIEnv* env, jobject listener, float progress, const char* stage) {
    if (!listener) return;
    jclass cls = env->GetObjectClass(listener);
    if (!cls) return;
    jmethodID mid = env->GetMethodID(cls, "onProgress", "(FLjava/lang/String;)V");
    if (mid) {
        jstring jStage = env->NewStringUTF(stage ? stage : "");
        float clamped = std::max(0.0f, std::min(1.0f, progress));
        env->CallVoidMethod(listener, mid, clamped, jStage);
        if (jStage) env->DeleteLocalRef(jStage);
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

int snapToMp3SampleRate(int sr) {
    static const int kRates[] = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};
    int best = 44100;
    int bestDiff = std::abs(sr - best);
    for (int r : kRates) {
        int d = std::abs(sr - r);
        if (d < bestDiff) {
            bestDiff = d;
            best = r;
        }
    }
    return best;
}

int snapCbrBitrateForSampleRate(int kbps, int sampleRate) {
    static const int kMpeg1Rates[] = {32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    static const int kMpeg2Rates[] = {8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    const int* table = (sampleRate >= 32000) ? kMpeg1Rates : kMpeg2Rates;
    const size_t count = (sampleRate >= 32000)
        ? (sizeof(kMpeg1Rates) / sizeof(int))
        : (sizeof(kMpeg2Rates) / sizeof(int));

    int best = table[0];
    int bestDiff = std::abs(kbps - best);
    for (size_t i = 1; i < count; ++i) {
        int d = std::abs(kbps - table[i]);
        if (d < bestDiff) {
            bestDiff = d;
            best = table[i];
        }
    }
    return best;
}

int clampAbrBitrateForSampleRate(int kbps, int sampleRate) {
    if (sampleRate >= 32000) {
        return std::max(32, std::min(320, kbps));
    }
    return std::max(8, std::min(160, kbps));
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
        "ogg", "opus", "m4a", "aac", "flac", "wma", "wav", "amr", "wv",
        "mp3", "mp2", "ac3", "eac3", "alac", "aiff", "ape", "tta", "caf",
        "3gp", "webm", "mka", "m4b", "mp4"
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
    g_conv_last_error.clear();
    const std::string inputPath = jstringToStdString(env, jInputPath);
    const std::string outputPath = jstringToStdString(env, jOutputPath);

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

    const AVCodec* encoder = avcodec_find_encoder_by_name("libmp3lame");
    if (!encoder) encoder = avcodec_find_encoder(AV_CODEC_ID_MP3);
    if (!encoder) {
        setConvError("libmp3lame encoder not found in libabrconverter.so.");
        return AVERROR_ENCODER_NOT_FOUND;
    }

    // Determine target sample rate (supports 8k, 11.025k, 12k, 16k, 22.05k, 24k, 32k, 44.1k, 48k)
    int srcSr = decGuard.ctx->sample_rate > 0 ? decGuard.ctx->sample_rate : 44100;
    int targetSr = (sampleRateHz > 0) ? snapToMp3SampleRate(sampleRateHz) : snapToMp3SampleRate(srcSr);
    if (sampleRateHz == 0 && bitrateMode != BITRATE_MODE_VBR) {
        if (bitrateKbps > 0 && bitrateKbps < 32 && targetSr >= 32000) {
            targetSr = 24000;
        } else if (bitrateKbps > 160 && targetSr < 32000) {
            targetSr = 44100;
        }
    }

    int srcCh = decGuard.ctx->ch_layout.nb_channels > 0 ? decGuard.ctx->ch_layout.nb_channels : 2;
    int targetCh = (channels == 1 || channels == 2) ? channels : std::max(1, std::min(2, srcCh));

    FormatOutputGuard outGuard;
    ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "mp3", outputPath.c_str());
    if (ret < 0 || !outGuard.ctx) {
        setConvError("Failed to create MP3 output container: " + ffmpegErrStr(ret));
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    // Preserve source metadata tags (title, artist, album, etc.)
    av_dict_copy(&outGuard.ctx->metadata, inGuard.ctx->metadata, 0);

    AVStream* outStream = avformat_new_stream(outGuard.ctx, nullptr);
    if (!outStream) return AVERROR(ENOMEM);

    CodecContextGuard encGuard;
    encGuard.ctx = avcodec_alloc_context3(encoder);
    if (!encGuard.ctx) return AVERROR(ENOMEM);

    encGuard.ctx->sample_rate = targetSr;
    av_channel_layout_default(&encGuard.ctx->ch_layout, targetCh);
    encGuard.ctx->time_base = AVRational{1, targetSr};

    encGuard.ctx->sample_fmt = AV_SAMPLE_FMT_FLTP;
    if (encoder->sample_fmts) {
        bool hasFltp = false;
        for (const enum AVSampleFormat* p = encoder->sample_fmts; *p != AV_SAMPLE_FMT_NONE; ++p) {
            if (*p == AV_SAMPLE_FMT_FLTP) {
                hasFltp = true;
                break;
            }
        }
        if (!hasFltp) encGuard.ctx->sample_fmt = encoder->sample_fmts[0];
    }

    if (bitrateMode == BITRATE_MODE_VBR) {
        int clampedQ = std::max(0, std::min(9, vbrQuality));
        encGuard.ctx->flags |= AV_CODEC_FLAG_QSCALE;
        encGuard.ctx->global_quality = FF_QP2LAMBDA * clampedQ;
        av_opt_set_int(encGuard.ctx->priv_data, "abr", 0, 0);
        LOGI("Configuring LAME VBR: q=%d, sr=%d Hz, ch=%d", clampedQ, targetSr, targetCh);
    } else if (bitrateMode == BITRATE_MODE_ABR) {
        int clampedAbr = clampAbrBitrateForSampleRate(bitrateKbps > 0 ? bitrateKbps : 192, targetSr);
        encGuard.ctx->bit_rate = static_cast<int64_t>(clampedAbr) * 1000LL;
        av_opt_set_int(encGuard.ctx->priv_data, "abr", 1, 0);
        LOGI("Configuring LAME ABR: %d kbps, sr=%d Hz, ch=%d", clampedAbr, targetSr, targetCh);
    } else {
        int snappedCbr = snapCbrBitrateForSampleRate(bitrateKbps > 0 ? bitrateKbps : 192, targetSr);
        encGuard.ctx->bit_rate = static_cast<int64_t>(snappedCbr) * 1000LL;
        av_opt_set_int(encGuard.ctx->priv_data, "abr", 0, 0);
        LOGI("Configuring LAME CBR: %d kbps, sr=%d Hz, ch=%d", snappedCbr, targetSr, targetCh);
    }

    if (outGuard.ctx->oformat->flags & AVFMT_GLOBALHEADER) {
        encGuard.ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    }

    ret = avcodec_open2(encGuard.ctx, encoder, nullptr);
    if (ret < 0) {
        setConvError("Failed to open LAME MP3 encoder: " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avcodec_parameters_from_context(outStream->codecpar, encGuard.ctx);
    if (ret < 0) return ret;
    outStream->time_base = encGuard.ctx->time_base;

    if (!(outGuard.ctx->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&outGuard.ctx->pb, outputPath.c_str(), AVIO_FLAG_WRITE);
        if (ret < 0) {
            setConvError("Failed to open output MP3 path: " + ffmpegErrStr(ret));
            return ret;
        }
    }

    ret = avformat_write_header(outGuard.ctx, nullptr);
    if (ret < 0) {
        setConvError("Failed to write MP3 header: " + ffmpegErrStr(ret));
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

    const int frameSize = (encGuard.ctx->frame_size > 0) ? encGuard.ctx->frame_size : 1152;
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
            int curFrames = std::min(frameSize, av_audio_fifo_size(fifoGuard.fifo));
            FrameGuard encFrame;
            encFrame.frame->nb_samples = curFrames;
            av_channel_layout_copy(&encFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
            encFrame.frame->format = encGuard.ctx->sample_fmt;
            encFrame.frame->sample_rate = targetSr;
            int gRet = av_frame_get_buffer(encFrame.frame, 0);
            if (gRet < 0) return gRet;

            int read = av_audio_fifo_read(
                fifoGuard.fifo,
                reinterpret_cast<void**>(encFrame.frame->data),
                curFrames
            );
            if (read < curFrames) encFrame.frame->nb_samples = read;
            encFrame.frame->pts = nextPts;
            nextPts += encFrame.frame->nb_samples;

            int sRet = avcodec_send_frame(encGuard.ctx, encFrame.frame);
            if (sRet < 0) {
                setConvError("MP3 encoder error: " + ffmpegErrStr(sRet));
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

    reportProgress(env, listener, 0.08f, "Transcoding to MP3 (FFmpeg 6.1.0 + LAME)...");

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
                        reportProgress(env, listener, 0.08f + std::min(0.88f, p * 0.88f), "Encoding MP3 stream...");
                    }
                    av_frame_unref(decFrame.frame);
                }
            }
        }
        av_packet_unref(inPkt.pkt);
    }

    // Flush decoder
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

    // Flush resampler delay
    while (swr_get_delay(swrGuard.ctx, srcSr) > 0) {
        int prevSize = av_audio_fifo_size(fifoGuard.fifo);
        ret = pushResampledFrame(nullptr, 0);
        if (ret < 0 || av_audio_fifo_size(fifoGuard.fifo) == prevSize) break;
    }

    ret = drainFifoAndEncode(true);
    if (ret < 0) return ret;

    // Flush encoder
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
        setConvError("Failed to finalize MP3 file: " + ffmpegErrStr(ret));
        return ret;
    }

    reportProgress(env, listener, 1.0f, "MP3 conversion complete.");
    return 0;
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

} // extern "C"
