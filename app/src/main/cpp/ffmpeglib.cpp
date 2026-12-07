#include <jni.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <functional>
#include <string>
#include <vector>

#include <android/log.h>

#if defined(HAVE_FFMPEG) || __has_include(<libavformat/avformat.h>)
#define FFMPEG_CORE_ENABLED 1
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>
}
#else
#define FFMPEG_CORE_ENABLED 0
#endif

#define LOG_TAG "FFmpegCoreJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

thread_local std::string g_core_last_error;
thread_local int g_core_last_pct = -1;
thread_local std::string g_core_last_stage;
thread_local std::chrono::steady_clock::time_point g_core_last_progress_tp{};

void setCoreError(const std::string& msg) {
    g_core_last_error = msg;
    LOGE("%s", msg.c_str());
}

[[maybe_unused]] void resetCoreProgressThrottle() {
    g_core_last_pct = -1;
    g_core_last_stage.clear();
    g_core_last_progress_tp = std::chrono::steady_clock::time_point{};
}

[[maybe_unused]] void reportProgress(JNIEnv* env, jobject listener, float progress, const char* stage) {
    if (!listener) return;
    float clamped = std::max(0.0f, std::min(1.0f, progress));
    int pct = static_cast<int>(clamped * 100.0f + 0.5f);
    std::string stageStr = stage ? stage : "";
    auto now = std::chrono::steady_clock::now();
    bool boundary = (clamped <= 0.0f || clamped >= 1.0f);
    bool stageChanged = (stageStr != g_core_last_stage);
    auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - g_core_last_progress_tp).count();
    if (!boundary && !stageChanged && (pct == g_core_last_pct || elapsedMs < 150)) {
        return;
    }

    jclass cls = env->GetObjectClass(listener);
    if (!cls) return;
    jmethodID mid = env->GetMethodID(cls, "onProgress", "(FLjava/lang/String;)V");
    if (mid) {
        jstring jStage = env->NewStringUTF(stageStr.c_str());
        env->CallVoidMethod(listener, mid, clamped, jStage);
        if (jStage) env->DeleteLocalRef(jStage);
        g_core_last_pct = pct;
        g_core_last_stage = std::move(stageStr);
        g_core_last_progress_tp = now;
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

#if FFMPEG_CORE_ENABLED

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
    bool trailerWritten = false;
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

bool isMp3Stream(const AVStream* stream) {
    return stream && stream->codecpar && stream->codecpar->codec_id == AV_CODEC_ID_MP3;
}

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

int clampMp3BitrateForSampleRate(int kbps, int sampleRate) {
    if (sampleRate >= 32000) {
        return std::max(32, std::min(320, kbps));
    }
    return std::max(8, std::min(160, kbps));
}

int cutMp3StreamCopy(
    JNIEnv* env,
    const std::string& inputPath,
    const std::string& outputPath,
    int64_t startMs,
    int64_t endMs,
    jobject listener
) {
    FormatInputGuard inGuard;
    int ret = avformat_open_input(&inGuard.ctx, inputPath.c_str(), nullptr, nullptr);
    if (ret < 0) {
        setCoreError("Failed to open input MP3: " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avformat_find_stream_info(inGuard.ctx, nullptr);
    if (ret < 0) {
        setCoreError("Failed to inspect input MP3 streams: " + ffmpegErrStr(ret));
        return ret;
    }

    int audioIdx = av_find_best_stream(inGuard.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audioIdx < 0) {
        setCoreError("No audio stream found in input file.");
        return AVERROR_STREAM_NOT_FOUND;
    }

    AVStream* inStream = inGuard.ctx->streams[audioIdx];
    if (!isMp3Stream(inStream)) {
        return -1001; // Signal caller to use decode+re-encode path
    }

    FormatOutputGuard outGuard;
    ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "mp3", outputPath.c_str());
    if (ret < 0 || !outGuard.ctx) {
        setCoreError("Failed to create MP3 output context: " + ffmpegErrStr(ret));
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    AVStream* outStream = avformat_new_stream(outGuard.ctx, nullptr);
    if (!outStream) {
        setCoreError("Failed to allocate output MP3 stream.");
        return AVERROR(ENOMEM);
    }

    ret = avcodec_parameters_copy(outStream->codecpar, inStream->codecpar);
    if (ret < 0) {
        setCoreError("Failed to copy MP3 stream parameters: " + ffmpegErrStr(ret));
        return ret;
    }
    outStream->codecpar->codec_tag = 0;
    outStream->time_base = inStream->time_base;

    if (!(outGuard.ctx->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&outGuard.ctx->pb, outputPath.c_str(), AVIO_FLAG_WRITE);
        if (ret < 0) {
            setCoreError("Failed to open output MP3 file: " + ffmpegErrStr(ret));
            return ret;
        }
    }

    ret = avformat_write_header(outGuard.ctx, nullptr);
    if (ret < 0) {
        setCoreError("Failed to write MP3 header: " + ffmpegErrStr(ret));
        return ret;
    }

    const int64_t startUs = std::max<int64_t>(0, startMs) * 1000LL;
    const int64_t endUs = std::max<int64_t>(startUs + 1000LL, endMs * 1000LL);
    const AVRational usBase{1, AV_TIME_BASE};
    const int64_t startTs = av_rescale_q(startUs, usBase, inStream->time_base);
    const int64_t endTs = av_rescale_q(endUs, usBase, inStream->time_base);
    const int64_t spanTs = std::max<int64_t>(1, endTs - startTs);

    if (startUs > 0) {
        av_seek_frame(inGuard.ctx, audioIdx, startTs, AVSEEK_FLAG_BACKWARD);
    }

    PacketGuard pktGuard;
    bool hasFirstPts = false;
    int64_t firstPts = 0;
    int64_t lastDts = AV_NOPTS_VALUE;
    int pktCount = 0;

    while (av_read_frame(inGuard.ctx, pktGuard.pkt) >= 0) {
        AVPacket* pkt = pktGuard.pkt;
        if (pkt->stream_index != audioIdx) {
            av_packet_unref(pkt);
            continue;
        }

        int64_t pts = (pkt->pts != AV_NOPTS_VALUE) ? pkt->pts : pkt->dts;
        if (pts != AV_NOPTS_VALUE) {
            if (pts < startTs) {
                av_packet_unref(pkt);
                continue;
            }
            if (pts > endTs) {
                av_packet_unref(pkt);
                break;
            }
        }

        if (!hasFirstPts) {
            firstPts = (pts != AV_NOPTS_VALUE) ? pts : 0;
            hasFirstPts = true;
        }

        if (pkt->pts != AV_NOPTS_VALUE) pkt->pts = std::max<int64_t>(0, pkt->pts - firstPts);
        if (pkt->dts != AV_NOPTS_VALUE) pkt->dts = std::max<int64_t>(0, pkt->dts - firstPts);

        av_packet_rescale_ts(pkt, inStream->time_base, outStream->time_base);
        if (pkt->pts == AV_NOPTS_VALUE && pkt->dts != AV_NOPTS_VALUE) pkt->pts = pkt->dts;
        if (pkt->dts == AV_NOPTS_VALUE && pkt->pts != AV_NOPTS_VALUE) pkt->dts = pkt->pts;

        if (lastDts != AV_NOPTS_VALUE && pkt->dts != AV_NOPTS_VALUE && pkt->dts <= lastDts) {
            pkt->dts = lastDts + 1;
            if (pkt->pts < pkt->dts) pkt->pts = pkt->dts;
        }
        lastDts = pkt->dts;
        pkt->stream_index = 0;
        pkt->pos = -1;

        ret = av_interleaved_write_frame(outGuard.ctx, pkt);
        av_packet_unref(pkt);
        if (ret < 0) {
            setCoreError("Error writing cut MP3 frame: " + ffmpegErrStr(ret));
            return ret;
        }

        pktCount++;
        if (pktCount % 25 == 0 && pts != AV_NOPTS_VALUE) {
            float prog = static_cast<float>(pts - startTs) / static_cast<float>(spanTs);
            reportProgress(env, listener, prog * 0.95f, "Trimming MP3 frames (FFmpeg 6.1.2)...");
        }
    }

    ret = av_write_trailer(outGuard.ctx);
    if (ret < 0) {
        setCoreError("Failed to finalize MP3 trailer: " + ffmpegErrStr(ret));
        return ret;
    }
    reportProgress(env, listener, 1.0f, "MP3 cut complete.");
    return 0;
}

class StreamingMp3Encoder {
public:
    int open(const std::string& outputPath, int sampleRate, int channels, int bitrateKbps) {
        const AVCodec* encoder = avcodec_find_encoder_by_name("libmp3lame");
        if (!encoder) encoder = avcodec_find_encoder(AV_CODEC_ID_MP3);
        if (!encoder) {
            setCoreError("libmp3lame encoder is unavailable in libffmpeg.so.");
            return AVERROR_ENCODER_NOT_FOUND;
        }

        int ret = avformat_alloc_output_context2(&outGuard_.ctx, nullptr, "mp3", outputPath.c_str());
        if (ret < 0 || !outGuard_.ctx) {
            setCoreError("Failed to allocate MP3 output muxer: " + ffmpegErrStr(ret));
            return ret < 0 ? ret : AVERROR_UNKNOWN;
        }

        outStream_ = avformat_new_stream(outGuard_.ctx, nullptr);
        if (!outStream_) return AVERROR(ENOMEM);

        encGuard_.ctx = avcodec_alloc_context3(encoder);
        if (!encGuard_.ctx) return AVERROR(ENOMEM);

        inputSr_ = std::max(8000, sampleRate);
        channels_ = std::max(1, std::min(2, channels));
        safeSr_ = snapToMp3SampleRate(inputSr_);
        const int safeKbps = clampMp3BitrateForSampleRate(bitrateKbps > 0 ? bitrateKbps : 192, safeSr_);

        encGuard_.ctx->sample_rate = safeSr_;
        av_channel_layout_default(&encGuard_.ctx->ch_layout, channels_);
        encGuard_.ctx->sample_fmt = AV_SAMPLE_FMT_FLTP;
        if (encoder->sample_fmts) {
            bool supportsFltp = false;
            for (const enum AVSampleFormat* p = encoder->sample_fmts; *p != AV_SAMPLE_FMT_NONE; ++p) {
                if (*p == AV_SAMPLE_FMT_FLTP) {
                    supportsFltp = true;
                    break;
                }
            }
            if (!supportsFltp) encGuard_.ctx->sample_fmt = encoder->sample_fmts[0];
        }
        encGuard_.ctx->bit_rate = static_cast<int64_t>(safeKbps) * 1000LL;
        encGuard_.ctx->time_base = AVRational{1, safeSr_};
        av_opt_set_int(encGuard_.ctx->priv_data, "abr", 0, 0);

        if (outGuard_.ctx->oformat->flags & AVFMT_GLOBALHEADER) {
            encGuard_.ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
        }

        ret = avcodec_open2(encGuard_.ctx, encoder, nullptr);
        if (ret < 0) {
            setCoreError("Failed to open LAME MP3 encoder: " + ffmpegErrStr(ret));
            return ret;
        }

        ret = avcodec_parameters_from_context(outStream_->codecpar, encGuard_.ctx);
        if (ret < 0) return ret;
        outStream_->time_base = encGuard_.ctx->time_base;

        if (!(outGuard_.ctx->oformat->flags & AVFMT_NOFILE)) {
            ret = avio_open(&outGuard_.ctx->pb, outputPath.c_str(), AVIO_FLAG_WRITE);
            if (ret < 0) {
                setCoreError("Failed to open output MP3 file: " + ffmpegErrStr(ret));
                return ret;
            }
        }

        ret = avformat_write_header(outGuard_.ctx, nullptr);
        if (ret < 0) {
            setCoreError("Failed to write MP3 header: " + ffmpegErrStr(ret));
            return ret;
        }

        AVChannelLayout layout{};
        av_channel_layout_default(&layout, channels_);
        ret = swr_alloc_set_opts2(
            &swrGuard_.ctx,
            &layout,
            encGuard_.ctx->sample_fmt,
            safeSr_,
            &layout,
            AV_SAMPLE_FMT_FLT,
            inputSr_,
            0,
            nullptr
        );
        av_channel_layout_uninit(&layout);
        if (ret < 0 || !swrGuard_.ctx || swr_init(swrGuard_.ctx) < 0) {
            setCoreError("Failed to init encoder SwrContext.");
            return ret < 0 ? ret : AVERROR_UNKNOWN;
        }

        frameSize_ = (encGuard_.ctx->frame_size > 0) ? encGuard_.ctx->frame_size : 1152;
        fifoGuard_.fifo = av_audio_fifo_alloc(encGuard_.ctx->sample_fmt, channels_, frameSize_ * 8);
        if (!fifoGuard_.fifo) return AVERROR(ENOMEM);

        initialized_ = true;
        return 0;
    }

    bool isOpen() const { return initialized_; }

    int writeSamples(const float* interleavedSamples, size_t frameCount) {
        if (!initialized_ || frameCount == 0 || !interleavedSamples) return 0;

        constexpr size_t kChunkFrames = 4096;
        for (size_t offset = 0; offset < frameCount; offset += kChunkFrames) {
            size_t count = std::min(kChunkFrames, frameCount - offset);
            int dstNb = av_rescale_rnd(
                swr_get_delay(swrGuard_.ctx, inputSr_) + static_cast<int>(count),
                safeSr_,
                inputSr_,
                AV_ROUND_UP
            );
            if (dstNb <= 0) continue;

            av_frame_unref(tmpFrame_.frame);
            tmpFrame_.frame->nb_samples = dstNb;
            av_channel_layout_copy(&tmpFrame_.frame->ch_layout, &encGuard_.ctx->ch_layout);
            tmpFrame_.frame->format = encGuard_.ctx->sample_fmt;
            tmpFrame_.frame->sample_rate = safeSr_;
            int ret = av_frame_get_buffer(tmpFrame_.frame, 0);
            if (ret < 0) return ret;

            const uint8_t* inPtr[1] = {
                reinterpret_cast<const uint8_t*>(interleavedSamples + offset * static_cast<size_t>(channels_))
            };
            int conv = swr_convert(swrGuard_.ctx, tmpFrame_.frame->data, dstNb, inPtr, static_cast<int>(count));
            if (conv < 0) return conv;
            if (conv > 0) {
                if (av_audio_fifo_realloc(fifoGuard_.fifo, av_audio_fifo_size(fifoGuard_.fifo) + conv) < 0) {
                    return AVERROR(ENOMEM);
                }
                av_audio_fifo_write(fifoGuard_.fifo, reinterpret_cast<void**>(tmpFrame_.frame->data), conv);
                ret = encodeAvailable(false);
                if (ret < 0) return ret;
            }
        }
        return 0;
    }

    int finish() {
        if (!initialized_) return AVERROR(EINVAL);

        while (swr_get_delay(swrGuard_.ctx, inputSr_) > 0) {
            int delaySamples = static_cast<int>(swr_get_delay(swrGuard_.ctx, safeSr_)) + 64;
            av_frame_unref(tmpFrame_.frame);
            tmpFrame_.frame->nb_samples = delaySamples;
            av_channel_layout_copy(&tmpFrame_.frame->ch_layout, &encGuard_.ctx->ch_layout);
            tmpFrame_.frame->format = encGuard_.ctx->sample_fmt;
            tmpFrame_.frame->sample_rate = safeSr_;
            int ret = av_frame_get_buffer(tmpFrame_.frame, 0);
            if (ret < 0) return ret;

            int flushed = swr_convert(swrGuard_.ctx, tmpFrame_.frame->data, delaySamples, nullptr, 0);
            if (flushed <= 0) break;
            if (av_audio_fifo_realloc(fifoGuard_.fifo, av_audio_fifo_size(fifoGuard_.fifo) + flushed) < 0) {
                return AVERROR(ENOMEM);
            }
            av_audio_fifo_write(fifoGuard_.fifo, reinterpret_cast<void**>(tmpFrame_.frame->data), flushed);
        }

        int ret = encodeAvailable(true);
        if (ret < 0) return ret;

        avcodec_send_frame(encGuard_.ctx, nullptr);
        while (true) {
            int rRet = avcodec_receive_packet(encGuard_.ctx, pktGuard_.pkt);
            if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
            if (rRet < 0) return rRet;
            av_packet_rescale_ts(pktGuard_.pkt, encGuard_.ctx->time_base, outStream_->time_base);
            pktGuard_.pkt->stream_index = 0;
            int wRet = av_interleaved_write_frame(outGuard_.ctx, pktGuard_.pkt);
            av_packet_unref(pktGuard_.pkt);
            if (wRet < 0) return wRet;
        }

        ret = av_write_trailer(outGuard_.ctx);
        if (ret < 0) {
            setCoreError("Failed to write MP3 trailer: " + ffmpegErrStr(ret));
            return ret;
        }
        return 0;
    }

private:
    int encodeAvailable(bool flushAll) {
        while (av_audio_fifo_size(fifoGuard_.fifo) >= frameSize_ ||
               (flushAll && av_audio_fifo_size(fifoGuard_.fifo) > 0)) {
            int curFrames = std::min(frameSize_, av_audio_fifo_size(fifoGuard_.fifo));
            av_frame_unref(encFrame_.frame);
            encFrame_.frame->nb_samples = curFrames;
            av_channel_layout_copy(&encFrame_.frame->ch_layout, &encGuard_.ctx->ch_layout);
            encFrame_.frame->format = encGuard_.ctx->sample_fmt;
            encFrame_.frame->sample_rate = safeSr_;
            int gRet = av_frame_get_buffer(encFrame_.frame, 0);
            if (gRet < 0) return gRet;

            int read = av_audio_fifo_read(
                fifoGuard_.fifo,
                reinterpret_cast<void**>(encFrame_.frame->data),
                curFrames
            );
            if (read < curFrames) encFrame_.frame->nb_samples = read;
            encFrame_.frame->pts = nextPts_;
            nextPts_ += encFrame_.frame->nb_samples;

            int sRet = avcodec_send_frame(encGuard_.ctx, encFrame_.frame);
            if (sRet < 0) return sRet;

            while (true) {
                int rRet = avcodec_receive_packet(encGuard_.ctx, pktGuard_.pkt);
                if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                if (rRet < 0) return rRet;
                av_packet_rescale_ts(pktGuard_.pkt, encGuard_.ctx->time_base, outStream_->time_base);
                pktGuard_.pkt->stream_index = 0;
                int wRet = av_interleaved_write_frame(outGuard_.ctx, pktGuard_.pkt);
                av_packet_unref(pktGuard_.pkt);
                if (wRet < 0) return wRet;
            }
        }
        return 0;
    }

    FormatOutputGuard outGuard_;
    AVStream* outStream_ = nullptr;
    CodecContextGuard encGuard_;
    SwrGuard swrGuard_;
    FifoGuard fifoGuard_;
    FrameGuard tmpFrame_;
    FrameGuard encFrame_;
    PacketGuard pktGuard_;
    int inputSr_ = 44100;
    int safeSr_ = 44100;
    int channels_ = 2;
    int frameSize_ = 1152;
    int64_t nextPts_ = 0;
    bool initialized_ = false;
};

int streamDecodeAudioFile(
    const std::string& path,
    int64_t startMs,
    int64_t endMs,
    int targetSampleRate,
    int targetChannels,
    const std::function<int(int sr, int ch)>& onFormatReady,
    const std::function<int(const float* samples, size_t frameCount, float progressFraction)>& onSamples
) {
    FormatInputGuard inGuard;
    int ret = avformat_open_input(&inGuard.ctx, path.c_str(), nullptr, nullptr);
    if (ret < 0) {
        setCoreError("Failed to open audio file: " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avformat_find_stream_info(inGuard.ctx, nullptr);
    if (ret < 0) {
        setCoreError("Failed to inspect stream info: " + ffmpegErrStr(ret));
        return ret;
    }

    int audioIdx = av_find_best_stream(inGuard.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (audioIdx < 0) {
        setCoreError("No audio stream found.");
        return AVERROR_STREAM_NOT_FOUND;
    }

    AVStream* inStream = inGuard.ctx->streams[audioIdx];
    const AVCodec* decoder = avcodec_find_decoder(inStream->codecpar->codec_id);
    if (!decoder) {
        setCoreError("Unsupported input audio codec.");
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
        setCoreError("Failed to open decoder: " + ffmpegErrStr(ret));
        return ret;
    }

    int actualSr = (targetSampleRate > 0) ? targetSampleRate : snapToMp3SampleRate(decGuard.ctx->sample_rate);
    int actualCh = (targetChannels > 0)
        ? targetChannels
        : std::max(1, std::min(2, decGuard.ctx->ch_layout.nb_channels));

    if (onFormatReady) {
        ret = onFormatReady(actualSr, actualCh);
        if (ret < 0) return ret;
    }

    AVChannelLayout inLayout{};
    if (decGuard.ctx->ch_layout.nb_channels > 0) {
        av_channel_layout_copy(&inLayout, &decGuard.ctx->ch_layout);
    } else {
        av_channel_layout_default(&inLayout, actualCh);
    }

    AVChannelLayout outLayout{};
    av_channel_layout_default(&outLayout, actualCh);

    SwrGuard swrGuard;
    ret = swr_alloc_set_opts2(
        &swrGuard.ctx,
        &outLayout,
        AV_SAMPLE_FMT_FLT,
        actualSr,
        &inLayout,
        decGuard.ctx->sample_fmt,
        decGuard.ctx->sample_rate,
        0,
        nullptr
    );
    av_channel_layout_uninit(&inLayout);
    av_channel_layout_uninit(&outLayout);

    if (ret < 0 || !swrGuard.ctx || swr_init(swrGuard.ctx) < 0) {
        setCoreError("Failed to initialize SwrContext resampler.");
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    const int64_t startUs = std::max<int64_t>(0, startMs) * 1000LL;
    const int64_t endUs = (endMs < 0) ? INT64_MAX : (endMs * 1000LL);
    const AVRational usBase{1, AV_TIME_BASE};

    int64_t totalSpanUs = 0;
    if (endMs > startMs) {
        totalSpanUs = (endMs - std::max<int64_t>(0, startMs)) * 1000LL;
    } else if (inStream->duration != AV_NOPTS_VALUE && inStream->time_base.den > 0) {
        int64_t durUs = av_rescale_q(inStream->duration, inStream->time_base, usBase);
        totalSpanUs = std::max<int64_t>(1, durUs - startUs);
    } else if (inGuard.ctx->duration != AV_NOPTS_VALUE) {
        totalSpanUs = std::max<int64_t>(1, inGuard.ctx->duration - startUs);
    }

    if (startUs > 0) {
        int64_t seekTs = av_rescale_q(startUs, usBase, inStream->time_base);
        av_seek_frame(inGuard.ctx, audioIdx, seekTs, AVSEEK_FLAG_BACKWARD);
        avcodec_flush_buffers(decGuard.ctx);
    }

    PacketGuard pktGuard;
    FrameGuard frameGuard;
    std::vector<float> resampBuf;
    int64_t emittedFrames = 0;
    int64_t lastKnownPtsUs = startUs;

    auto emitProgressFraction = [&]() -> float {
        if (totalSpanUs <= 0) return 0.0f;
        int64_t elapsedUs = std::max<int64_t>(
            lastKnownPtsUs - startUs,
            (emittedFrames * AV_TIME_BASE) / std::max(1, actualSr)
        );
        return std::max(0.0f, std::min(1.0f, static_cast<float>(elapsedUs) / static_cast<float>(totalSpanUs)));
    };

    auto drainDecodedFrames = [&](bool& stopReading) -> int {
        while (true) {
            int fRet = avcodec_receive_frame(decGuard.ctx, frameGuard.frame);
            if (fRet == AVERROR(EAGAIN) || fRet == AVERROR_EOF) {
                return 0;
            }
            if (fRet < 0) return fRet;

            AVFrame* fr = frameGuard.frame;
            int64_t ptsUs = (fr->pts != AV_NOPTS_VALUE)
                ? av_rescale_q(fr->pts, inStream->time_base, usBase)
                : lastKnownPtsUs;
            lastKnownPtsUs = ptsUs;

            if (ptsUs < startUs - 50000LL) {
                av_frame_unref(fr);
                continue;
            }
            if (endUs != INT64_MAX && ptsUs > endUs) {
                av_frame_unref(fr);
                stopReading = true;
                return 0;
            }

            int dstNbSamples = av_rescale_rnd(
                swr_get_delay(swrGuard.ctx, decGuard.ctx->sample_rate) + fr->nb_samples,
                actualSr,
                decGuard.ctx->sample_rate,
                AV_ROUND_UP
            );
            resampBuf.resize(static_cast<size_t>(dstNbSamples) * static_cast<size_t>(actualCh));
            uint8_t* outPtr[1] = {reinterpret_cast<uint8_t*>(resampBuf.data())};

            int converted = swr_convert(
                swrGuard.ctx,
                outPtr,
                dstNbSamples,
                const_cast<const uint8_t**>(fr->extended_data),
                fr->nb_samples
            );
            av_frame_unref(fr);

            if (converted > 0) {
                emittedFrames += converted;
                int cbRet = onSamples(resampBuf.data(), static_cast<size_t>(converted), emitProgressFraction());
                if (cbRet < 0) return cbRet;
            }
        }
    };

    bool stopReading = false;
    while (!stopReading && av_read_frame(inGuard.ctx, pktGuard.pkt) >= 0) {
        if (pktGuard.pkt->stream_index == audioIdx) {
            if (avcodec_send_packet(decGuard.ctx, pktGuard.pkt) >= 0) {
                ret = drainDecodedFrames(stopReading);
                if (ret < 0) {
                    av_packet_unref(pktGuard.pkt);
                    return ret;
                }
            }
        }
        av_packet_unref(pktGuard.pkt);
    }

    if (!stopReading) {
        avcodec_send_packet(decGuard.ctx, nullptr);
        ret = drainDecodedFrames(stopReading);
        if (ret < 0) return ret;
    }

    int delaySamples = static_cast<int>(swr_get_delay(swrGuard.ctx, actualSr));
    if (delaySamples > 0) {
        resampBuf.resize(static_cast<size_t>(delaySamples + 64) * static_cast<size_t>(actualCh));
        uint8_t* outPtr[1] = {reinterpret_cast<uint8_t*>(resampBuf.data())};
        int flushed = swr_convert(swrGuard.ctx, outPtr, delaySamples + 64, nullptr, 0);
        if (flushed > 0) {
            emittedFrames += flushed;
            int cbRet = onSamples(resampBuf.data(), static_cast<size_t>(flushed), 1.0f);
            if (cbRet < 0) return cbRet;
        }
    }

    return 0;
}

int streamEncodeCutWithEffects(
    JNIEnv* env,
    const std::string& inputPath,
    const std::string& outputPath,
    int64_t startMs,
    int64_t endMs,
    int64_t fadeInMs,
    int64_t fadeOutMs,
    float volumeGain,
    int bitrateKbps,
    jobject listener
) {
    StreamingMp3Encoder encoder;
    int sr = 44100;
    int ch = 2;
    size_t fadeInFrames = 0;
    size_t fadeOutFrames = 0;
    size_t framesProcessed = 0;
    std::vector<float> tailBuf;
    std::vector<float> workChunk;

    int decRet = streamDecodeAudioFile(
        inputPath,
        startMs,
        endMs,
        0,
        0,
        [&](int actualSr, int actualCh) -> int {
            sr = actualSr;
            ch = actualCh;
            fadeInFrames = static_cast<size_t>((std::max<int64_t>(0, fadeInMs) * sr) / 1000LL);
            fadeOutFrames = static_cast<size_t>((std::max<int64_t>(0, fadeOutMs) * sr) / 1000LL);
            return encoder.open(outputPath, sr, ch, bitrateKbps > 0 ? bitrateKbps : 192);
        },
        [&](const float* samples, size_t frameCount, float progressFrac) -> int {
            if (frameCount == 0) return 0;
            const size_t totalScalars = frameCount * static_cast<size_t>(ch);
            workChunk.resize(totalScalars);

            for (size_t f = 0; f < frameCount; ++f) {
                size_t globalFrame = framesProcessed + f;
                float gain = volumeGain;
                if (fadeInFrames > 0 && globalFrame < fadeInFrames) {
                    gain *= static_cast<float>(globalFrame) / static_cast<float>(fadeInFrames);
                }
                for (int c = 0; c < ch; ++c) {
                    float s = samples[f * static_cast<size_t>(ch) + static_cast<size_t>(c)] * gain;
                    workChunk[f * static_cast<size_t>(ch) + static_cast<size_t>(c)] =
                        std::max(-1.0f, std::min(1.0f, s));
                }
            }
            framesProcessed += frameCount;

            int wRet = 0;
            if (fadeOutFrames == 0) {
                wRet = encoder.writeSamples(workChunk.data(), frameCount);
            } else {
                tailBuf.insert(tailBuf.end(), workChunk.begin(), workChunk.end());
                size_t tailFrames = tailBuf.size() / static_cast<size_t>(ch);
                if (tailFrames > fadeOutFrames) {
                    size_t flushFrames = tailFrames - fadeOutFrames;
                    wRet = encoder.writeSamples(tailBuf.data(), flushFrames);
                    if (wRet == 0) {
                        tailBuf.erase(
                            tailBuf.begin(),
                            tailBuf.begin() + static_cast<ptrdiff_t>(flushFrames * static_cast<size_t>(ch))
                        );
                    }
                }
            }

            if (wRet == 0 && listener) {
                reportProgress(
                    env,
                    listener,
                    0.06f + progressFrac * 0.89f,
                    "Mastering & encoding MP3 (FFmpeg 6.1.2)..."
                );
            }
            return wRet;
        }
    );

    if (decRet < 0) return decRet;
    if (framesProcessed == 0) {
        setCoreError("Decoded audio segment is empty.");
        return AVERROR_INVALIDDATA;
    }

    if (!tailBuf.empty()) {
        size_t remFrames = tailBuf.size() / static_cast<size_t>(ch);
        for (size_t f = 0; f < remFrames; ++f) {
            float fade = (fadeOutFrames > 0)
                ? (static_cast<float>(remFrames - f) / static_cast<float>(remFrames))
                : 1.0f;
            for (int c = 0; c < ch; ++c) {
                size_t idx = f * static_cast<size_t>(ch) + static_cast<size_t>(c);
                tailBuf[idx] = std::max(-1.0f, std::min(1.0f, tailBuf[idx] * fade));
            }
        }
        int wRet = encoder.writeSamples(tailBuf.data(), remFrames);
        if (wRet < 0) return wRet;
        tailBuf.clear();
    }

    int finRet = encoder.finish();
    if (finRet == 0 && listener) {
        reportProgress(env, listener, 1.0f, "Mastered MP3 export complete.");
    }
    return finRet;
}

#endif // FFMPEG_CORE_ENABLED

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeGetCoreEngineInfo(
    JNIEnv* env,
    jobject /* thiz */
) {
#if FFMPEG_CORE_ENABLED
    std::string info = std::string("FFmpeg ") + av_version_info() + " + LAME (libffmpeg.so)";
    return env->NewStringUTF(info.c_str());
#else
    return env->NewStringUTF("FFmpeg 6.1.2 Native Stub (awaiting NDK FFmpeg build)");
#endif
}

JNIEXPORT jstring JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeGetCoreLastError(
    JNIEnv* env,
    jobject /* thiz */
) {
    return env->NewStringUTF(g_core_last_error.c_str());
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeCutMp3(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jInputPath,
    jstring jOutputPath,
    jlong startMs,
    jlong endMs,
    jlong fadeInMs,
    jlong fadeOutMs,
    jfloat volumeGain,
    jint bitrateKbps,
    jobject listener
) {
#if FFMPEG_CORE_ENABLED
    g_core_last_error.clear();
    resetCoreProgressThrottle();
    const std::string inputPath = jstringToStdString(env, jInputPath);
    const std::string outputPath = jstringToStdString(env, jOutputPath);

    const bool hasEffects = (fadeInMs > 0 || fadeOutMs > 0 || std::fabs(volumeGain - 1.0f) >= 0.02f);
    if (!hasEffects) {
        int copyRet = cutMp3StreamCopy(env, inputPath, outputPath, startMs, endMs, listener);
        if (copyRet == 0) return 0;
        if (copyRet != -1001) return copyRet;
    }

    reportProgress(env, listener, 0.04f, "Streaming segment for fade & gain mastering...");
    return streamEncodeCutWithEffects(
        env,
        inputPath,
        outputPath,
        startMs,
        endMs,
        fadeInMs,
        fadeOutMs,
        volumeGain,
        bitrateKbps > 0 ? bitrateKbps : 192,
        listener
    );
#else
    (void)jInputPath;
    (void)jOutputPath;
    (void)startMs;
    (void)endMs;
    (void)fadeInMs;
    (void)fadeOutMs;
    (void)volumeGain;
    (void)bitrateKbps;
    (void)listener;
    setCoreError("FFmpeg 6.1.2 headers not linked in this build.");
    return -1;
#endif
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeMergeMp3(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray jInputPaths,
    jstring jOutputPath,
    jlong crossfadeMs,
    jint bitrateKbps,
    jobject listener
) {
#if FFMPEG_CORE_ENABLED
    g_core_last_error.clear();
    resetCoreProgressThrottle();
    const jsize count = env->GetArrayLength(jInputPaths);
    if (count < 2) {
        setCoreError("At least 2 input tracks are required to merge.");
        return AVERROR(EINVAL);
    }

    std::vector<std::string> inputPaths;
    inputPaths.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto jStr = static_cast<jstring>(env->GetObjectArrayElement(jInputPaths, i));
        inputPaths.push_back(jstringToStdString(env, jStr));
        if (jStr) env->DeleteLocalRef(jStr);
    }
    const std::string outputPath = jstringToStdString(env, jOutputPath);

    // Check if all tracks are MP3 with identical sampleRate & channels for lossless stream copy
    bool canLosslessCopy = (crossfadeMs <= 0);
    int refSr = 0;
    int refCh = 0;
    if (canLosslessCopy) {
        for (const auto& p : inputPaths) {
            FormatInputGuard probe;
            if (avformat_open_input(&probe.ctx, p.c_str(), nullptr, nullptr) < 0 ||
                avformat_find_stream_info(probe.ctx, nullptr) < 0) {
                canLosslessCopy = false;
                break;
            }
            int idx = av_find_best_stream(probe.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
            if (idx < 0 || !isMp3Stream(probe.ctx->streams[idx])) {
                canLosslessCopy = false;
                break;
            }
            auto* par = probe.ctx->streams[idx]->codecpar;
            if (refSr == 0) {
                refSr = par->sample_rate;
                refCh = par->ch_layout.nb_channels;
            } else if (par->sample_rate != refSr || par->ch_layout.nb_channels != refCh) {
                canLosslessCopy = false;
                break;
            }
        }
    }

    if (canLosslessCopy) {
        FormatOutputGuard outGuard;
        int ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "mp3", outputPath.c_str());
        if (ret < 0 || !outGuard.ctx) return ret < 0 ? ret : AVERROR_UNKNOWN;
        AVStream* outStream = avformat_new_stream(outGuard.ctx, nullptr);
        if (!outStream) return AVERROR(ENOMEM);

        bool headerWritten = false;
        int64_t ptsCursor = 0;
        PacketGuard pktGuard;

        for (size_t i = 0; i < inputPaths.size(); ++i) {
            FormatInputGuard inGuard;
            ret = avformat_open_input(&inGuard.ctx, inputPaths[i].c_str(), nullptr, nullptr);
            if (ret < 0) {
                setCoreError("Failed to open track for merge: " + ffmpegErrStr(ret));
                return ret;
            }
            ret = avformat_find_stream_info(inGuard.ctx, nullptr);
            if (ret < 0) return ret;

            int idx = av_find_best_stream(inGuard.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
            if (idx < 0) return AVERROR_STREAM_NOT_FOUND;
            AVStream* inStream = inGuard.ctx->streams[idx];

            if (!headerWritten) {
                avcodec_parameters_copy(outStream->codecpar, inStream->codecpar);
                outStream->codecpar->codec_tag = 0;
                outStream->time_base = inStream->time_base;
                if (!(outGuard.ctx->oformat->flags & AVFMT_NOFILE)) {
                    ret = avio_open(&outGuard.ctx->pb, outputPath.c_str(), AVIO_FLAG_WRITE);
                    if (ret < 0) return ret;
                }
                ret = avformat_write_header(outGuard.ctx, nullptr);
                if (ret < 0) return ret;
                headerWritten = true;
            }

            int64_t trackFirstPts = AV_NOPTS_VALUE;
            int64_t trackLastEnd = ptsCursor;
            while (av_read_frame(inGuard.ctx, pktGuard.pkt) >= 0) {
                AVPacket* pkt = pktGuard.pkt;
                if (pkt->stream_index != idx) {
                    av_packet_unref(pkt);
                    continue;
                }
                int64_t rawPts = (pkt->pts != AV_NOPTS_VALUE) ? pkt->pts : pkt->dts;
                if (rawPts == AV_NOPTS_VALUE) rawPts = 0;
                if (trackFirstPts == AV_NOPTS_VALUE) trackFirstPts = rawPts;

                int64_t relPts = std::max<int64_t>(0, rawPts - trackFirstPts);
                pkt->pts = relPts;
                pkt->dts = relPts;
                av_packet_rescale_ts(pkt, inStream->time_base, outStream->time_base);
                pkt->pts += ptsCursor;
                pkt->dts += ptsCursor;
                if (pkt->dts <= trackLastEnd && pkt->dts > 0 && trackLastEnd > ptsCursor) {
                    pkt->dts = trackLastEnd;
                    pkt->pts = trackLastEnd;
                }
                int64_t dur = std::max<int64_t>(1, pkt->duration);
                trackLastEnd = pkt->pts + dur;
                pkt->stream_index = 0;
                pkt->pos = -1;

                ret = av_interleaved_write_frame(outGuard.ctx, pkt);
                av_packet_unref(pkt);
                if (ret < 0) {
                    setCoreError("Failed writing merged MP3 packet: " + ffmpegErrStr(ret));
                    return ret;
                }
            }
            ptsCursor = trackLastEnd;
            float prog = static_cast<float>(i + 1) / static_cast<float>(inputPaths.size());
            reportProgress(env, listener, prog * 0.95f, "Merging MP3 streams losslessly...");
        }

        ret = av_write_trailer(outGuard.ctx);
        if (ret < 0) return ret;
        reportProgress(env, listener, 1.0f, "Lossless MP3 merge complete.");
        return 0;
    }

    // Streaming re-encoding merge with optional bounded crossfade & sample-rate normalization
    int targetSr = 44100;
    int targetCh = 2;
    {
        FormatInputGuard firstProbe;
        if (avformat_open_input(&firstProbe.ctx, inputPaths[0].c_str(), nullptr, nullptr) == 0 &&
            avformat_find_stream_info(firstProbe.ctx, nullptr) >= 0) {
            int idx = av_find_best_stream(firstProbe.ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
            if (idx >= 0) {
                auto* par = firstProbe.ctx->streams[idx]->codecpar;
                targetSr = snapToMp3SampleRate(par->sample_rate);
                targetCh = std::max(1, std::min(2, par->ch_layout.nb_channels));
            }
        }
    }

    StreamingMp3Encoder encoder;
    int encOpenRet = encoder.open(outputPath, targetSr, targetCh, bitrateKbps > 0 ? bitrateKbps : 192);
    if (encOpenRet < 0) return encOpenRet;

    const size_t desiredOverlapFrames = (crossfadeMs > 0)
        ? static_cast<size_t>((crossfadeMs * targetSr) / 1000LL)
        : 0;
    std::vector<float> pendingTail;
    std::vector<float> blendedChunk;
    const size_t totalTracks = inputPaths.size();

    for (size_t i = 0; i < totalTracks; ++i) {
        const bool hasNextTrack = (i + 1 < totalTracks);
        std::vector<float> prevTail = std::move(pendingTail);
        pendingTail.clear();
        const size_t overlapFrames = prevTail.size() / static_cast<size_t>(targetCh);
        size_t overlapCursor = 0;

        float trackBase = static_cast<float>(i) / static_cast<float>(totalTracks);
        float trackSpan = 0.92f / static_cast<float>(totalTracks);
        reportProgress(env, listener, 0.03f + trackBase * 0.92f, "Streaming & encoding merged tracks...");

        auto emitMixedFrames = [&](const float* data, size_t nFrames) -> int {
            if (nFrames == 0) return 0;
            if (!hasNextTrack || desiredOverlapFrames == 0) {
                return encoder.writeSamples(data, nFrames);
            }
            pendingTail.insert(pendingTail.end(), data, data + nFrames * static_cast<size_t>(targetCh));
            size_t tailFrames = pendingTail.size() / static_cast<size_t>(targetCh);
            if (tailFrames > desiredOverlapFrames) {
                size_t flushFrames = tailFrames - desiredOverlapFrames;
                int wRet = encoder.writeSamples(pendingTail.data(), flushFrames);
                if (wRet < 0) return wRet;
                pendingTail.erase(
                    pendingTail.begin(),
                    pendingTail.begin() + static_cast<ptrdiff_t>(flushFrames * static_cast<size_t>(targetCh))
                );
            }
            return 0;
        };

        int decRet = streamDecodeAudioFile(
            inputPaths[i],
            0,
            -1,
            targetSr,
            targetCh,
            nullptr,
            [&](const float* samples, size_t frameCount, float trackProgress) -> int {
                if (frameCount == 0) return 0;
                int ret = 0;
                if (overlapCursor < overlapFrames) {
                    blendedChunk.resize(frameCount * static_cast<size_t>(targetCh));
                    for (size_t f = 0; f < frameCount; ++f) {
                        if (overlapCursor < overlapFrames) {
                            float t = static_cast<float>(overlapCursor) / static_cast<float>(overlapFrames);
                            float wPrev = 1.0f - t;
                            float wNext = t;
                            for (int c = 0; c < targetCh; ++c) {
                                size_t pIdx = overlapCursor * static_cast<size_t>(targetCh) + static_cast<size_t>(c);
                                size_t nIdx = f * static_cast<size_t>(targetCh) + static_cast<size_t>(c);
                                float mixed = prevTail[pIdx] * wPrev + samples[nIdx] * wNext;
                                blendedChunk[nIdx] = std::max(-1.0f, std::min(1.0f, mixed));
                            }
                            overlapCursor++;
                        } else {
                            for (int c = 0; c < targetCh; ++c) {
                                size_t nIdx = f * static_cast<size_t>(targetCh) + static_cast<size_t>(c);
                                blendedChunk[nIdx] = samples[nIdx];
                            }
                        }
                    }
                    ret = emitMixedFrames(blendedChunk.data(), frameCount);
                } else {
                    ret = emitMixedFrames(samples, frameCount);
                }
                if (ret == 0) {
                    reportProgress(
                        env,
                        listener,
                        0.03f + trackBase * 0.92f + trackProgress * trackSpan,
                        "Merging & encoding MP3 (FFmpeg 6.1.2)..."
                    );
                }
                return ret;
            }
        );
        if (decRet < 0) return decRet;

        if (overlapCursor < overlapFrames) {
            size_t remFrames = overlapFrames - overlapCursor;
            int wRet = emitMixedFrames(
                prevTail.data() + overlapCursor * static_cast<size_t>(targetCh),
                remFrames
            );
            if (wRet < 0) return wRet;
        }
    }

    if (!pendingTail.empty()) {
        size_t remFrames = pendingTail.size() / static_cast<size_t>(targetCh);
        int wRet = encoder.writeSamples(pendingTail.data(), remFrames);
        if (wRet < 0) return wRet;
        pendingTail.clear();
    }

    int encRet = encoder.finish();
    if (encRet == 0) reportProgress(env, listener, 1.0f, "Merged MP3 export complete.");
    return encRet;
#else
    (void)jInputPaths;
    (void)jOutputPath;
    (void)crossfadeMs;
    (void)bitrateKbps;
    (void)listener;
    setCoreError("FFmpeg 6.1.2 headers not linked in this build.");
    return -1;
#endif
}

JNIEXPORT jint JNICALL
Java_com_abdullah_mp3_cutter_audio_NativeAudioBridge_nativeSplitMp3(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jInputPath,
    jlongArray jStartMsList,
    jlongArray jEndMsList,
    jobjectArray jOutputPaths,
    jobject listener
) {
#if FFMPEG_CORE_ENABLED
    g_core_last_error.clear();
    resetCoreProgressThrottle();
    const std::string inputPath = jstringToStdString(env, jInputPath);
    const jsize count = env->GetArrayLength(jOutputPaths);
    if (count <= 0 ||
        env->GetArrayLength(jStartMsList) != count ||
        env->GetArrayLength(jEndMsList) != count) {
        setCoreError("Invalid split range arrays.");
        return AVERROR(EINVAL);
    }

    jlong* starts = env->GetLongArrayElements(jStartMsList, nullptr);
    jlong* ends = env->GetLongArrayElements(jEndMsList, nullptr);
    std::vector<std::string> outPaths;
    outPaths.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto jStr = static_cast<jstring>(env->GetObjectArrayElement(jOutputPaths, i));
        outPaths.push_back(jstringToStdString(env, jStr));
        if (jStr) env->DeleteLocalRef(jStr);
    }

    int finalRet = 0;
    for (jsize i = 0; i < count; ++i) {
        float prog = static_cast<float>(i) / static_cast<float>(count);
        reportProgress(env, listener, prog, "Splitting MP3 clip...");
        int ret = cutMp3StreamCopy(env, inputPath, outPaths[i], starts[i], ends[i], nullptr);
        if (ret == -1001) {
            ret = streamEncodeCutWithEffects(
                env,
                inputPath,
                outPaths[i],
                starts[i],
                ends[i],
                0,
                0,
                1.0f,
                192,
                nullptr
            );
        }
        if (ret < 0) {
            finalRet = ret;
            break;
        }
    }

    env->ReleaseLongArrayElements(jStartMsList, starts, JNI_ABORT);
    env->ReleaseLongArrayElements(jEndMsList, ends, JNI_ABORT);
    if (finalRet == 0) reportProgress(env, listener, 1.0f, "All split MP3 clips exported.");
    return finalRet;
#else
    (void)jInputPath;
    (void)jStartMsList;
    (void)jEndMsList;
    (void)jOutputPaths;
    (void)listener;
    setCoreError("FFmpeg 6.1.2 headers not linked in this build.");
    return -1;
#endif
}

} // extern "C"

