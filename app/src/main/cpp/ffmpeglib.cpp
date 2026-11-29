#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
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

void setCoreError(const std::string& msg) {
    g_core_last_error = msg;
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

int decodeToInterleavedFloatPcm(
    const std::string& path,
    int64_t startMs,
    int64_t endMs,
    int targetSampleRate,
    int targetChannels,
    std::vector<float>& outSamples,
    int& actualSampleRate,
    int& actualChannels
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

    actualSampleRate = (targetSampleRate > 0) ? targetSampleRate : snapToMp3SampleRate(decGuard.ctx->sample_rate);
    actualChannels = (targetChannels > 0)
        ? targetChannels
        : std::max(1, std::min(2, decGuard.ctx->ch_layout.nb_channels));

    AVChannelLayout inLayout{};
    if (decGuard.ctx->ch_layout.nb_channels > 0) {
        av_channel_layout_copy(&inLayout, &decGuard.ctx->ch_layout);
    } else {
        av_channel_layout_default(&inLayout, actualChannels);
    }

    AVChannelLayout outLayout{};
    av_channel_layout_default(&outLayout, actualChannels);

    SwrGuard swrGuard;
    ret = swr_alloc_set_opts2(
        &swrGuard.ctx,
        &outLayout,
        AV_SAMPLE_FMT_FLT,
        actualSampleRate,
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

    if (startUs > 0) {
        int64_t seekTs = av_rescale_q(startUs, usBase, inStream->time_base);
        av_seek_frame(inGuard.ctx, audioIdx, seekTs, AVSEEK_FLAG_BACKWARD);
        avcodec_flush_buffers(decGuard.ctx);
    }

    PacketGuard pktGuard;
    FrameGuard frameGuard;
    std::vector<float> resampBuf;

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
                : 0;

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
                actualSampleRate,
                decGuard.ctx->sample_rate,
                AV_ROUND_UP
            );
            resampBuf.resize(static_cast<size_t>(dstNbSamples) * actualChannels);
            uint8_t* outPtr[1] = {reinterpret_cast<uint8_t*>(resampBuf.data())};

            int converted = swr_convert(
                swrGuard.ctx,
                outPtr,
                dstNbSamples,
                const_cast<const uint8_t**>(fr->extended_data),
                fr->nb_samples
            );
            if (converted > 0) {
                outSamples.insert(
                    outSamples.end(),
                    resampBuf.begin(),
                    resampBuf.begin() + static_cast<size_t>(converted) * actualChannels
                );
            }
            av_frame_unref(fr);
        }
    };

    bool stopReading = false;
    while (!stopReading && av_read_frame(inGuard.ctx, pktGuard.pkt) >= 0) {
        if (pktGuard.pkt->stream_index == audioIdx) {
            if (avcodec_send_packet(decGuard.ctx, pktGuard.pkt) >= 0) {
                drainDecodedFrames(stopReading);
            }
        }
        av_packet_unref(pktGuard.pkt);
    }

    if (!stopReading) {
        avcodec_send_packet(decGuard.ctx, nullptr);
        drainDecodedFrames(stopReading);
    }

    // Flush resampler delay
    int delaySamples = swr_get_delay(swrGuard.ctx, actualSampleRate);
    if (delaySamples > 0) {
        resampBuf.resize(static_cast<size_t>(delaySamples + 64) * actualChannels);
        uint8_t* outPtr[1] = {reinterpret_cast<uint8_t*>(resampBuf.data())};
        int flushed = swr_convert(swrGuard.ctx, outPtr, delaySamples + 64, nullptr, 0);
        if (flushed > 0) {
            outSamples.insert(
                outSamples.end(),
                resampBuf.begin(),
                resampBuf.begin() + static_cast<size_t>(flushed) * actualChannels
            );
        }
    }

    return 0;
}

int encodeInterleavedFloatPcmToMp3(
    JNIEnv* env,
    const std::vector<float>& pcmSamples,
    int sampleRate,
    int channels,
    int bitrateKbps,
    const std::string& outputPath,
    jobject listener,
    float progressBase,
    float progressSpan,
    const char* stageLabel
) {
    const AVCodec* encoder = avcodec_find_encoder_by_name("libmp3lame");
    if (!encoder) encoder = avcodec_find_encoder(AV_CODEC_ID_MP3);
    if (!encoder) {
        setCoreError("libmp3lame encoder is unavailable in libffmpeg.so.");
        return AVERROR_ENCODER_NOT_FOUND;
    }

    FormatOutputGuard outGuard;
    int ret = avformat_alloc_output_context2(&outGuard.ctx, nullptr, "mp3", outputPath.c_str());
    if (ret < 0 || !outGuard.ctx) {
        setCoreError("Failed to allocate MP3 output muxer: " + ffmpegErrStr(ret));
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    AVStream* outStream = avformat_new_stream(outGuard.ctx, nullptr);
    if (!outStream) return AVERROR(ENOMEM);

    CodecContextGuard encGuard;
    encGuard.ctx = avcodec_alloc_context3(encoder);
    if (!encGuard.ctx) return AVERROR(ENOMEM);

    const int safeSr = snapToMp3SampleRate(sampleRate);
    const int safeKbps = clampMp3BitrateForSampleRate(bitrateKbps, safeSr);

    encGuard.ctx->sample_rate = safeSr;
    av_channel_layout_default(&encGuard.ctx->ch_layout, channels);
    encGuard.ctx->sample_fmt = AV_SAMPLE_FMT_FLTP;
    if (encoder->sample_fmts) {
        bool supportsFltp = false;
        for (const enum AVSampleFormat* p = encoder->sample_fmts; *p != AV_SAMPLE_FMT_NONE; ++p) {
            if (*p == AV_SAMPLE_FMT_FLTP) {
                supportsFltp = true;
                break;
            }
        }
        if (!supportsFltp) encGuard.ctx->sample_fmt = encoder->sample_fmts[0];
    }
    encGuard.ctx->bit_rate = static_cast<int64_t>(safeKbps) * 1000LL;
    encGuard.ctx->time_base = AVRational{1, safeSr};
    av_opt_set_int(encGuard.ctx->priv_data, "abr", 0, 0);

    if (outGuard.ctx->oformat->flags & AVFMT_GLOBALHEADER) {
        encGuard.ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    }

    ret = avcodec_open2(encGuard.ctx, encoder, nullptr);
    if (ret < 0) {
        setCoreError("Failed to open LAME MP3 encoder: " + ffmpegErrStr(ret));
        return ret;
    }

    ret = avcodec_parameters_from_context(outStream->codecpar, encGuard.ctx);
    if (ret < 0) return ret;
    outStream->time_base = encGuard.ctx->time_base;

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

    // Resample from interleaved FLT to encoder's planar sample format
    AVChannelLayout layout{};
    av_channel_layout_default(&layout, channels);
    SwrGuard swrGuard;
    ret = swr_alloc_set_opts2(
        &swrGuard.ctx,
        &layout,
        encGuard.ctx->sample_fmt,
        safeSr,
        &layout,
        AV_SAMPLE_FMT_FLT,
        sampleRate,
        0,
        nullptr
    );
    av_channel_layout_uninit(&layout);
    if (ret < 0 || !swrGuard.ctx || swr_init(swrGuard.ctx) < 0) {
        setCoreError("Failed to init encoder SwrContext.");
        return ret < 0 ? ret : AVERROR_UNKNOWN;
    }

    const int frameSize = (encGuard.ctx->frame_size > 0) ? encGuard.ctx->frame_size : 1152;
    FifoGuard fifoGuard;
    fifoGuard.fifo = av_audio_fifo_alloc(encGuard.ctx->sample_fmt, channels, frameSize * 4);
    if (!fifoGuard.fifo) return AVERROR(ENOMEM);

    const size_t totalFrames = pcmSamples.size() / static_cast<size_t>(channels);
    const size_t chunkFrames = 4096;
    FrameGuard tmpFrame;
    PacketGuard pktGuard;
    int64_t nextPts = 0;

    auto encodeAvailable = [&](bool flushAll) -> int {
        while (av_audio_fifo_size(fifoGuard.fifo) >= frameSize ||
               (flushAll && av_audio_fifo_size(fifoGuard.fifo) > 0)) {
            int curFrames = std::min(frameSize, av_audio_fifo_size(fifoGuard.fifo));
            FrameGuard encFrame;
            encFrame.frame->nb_samples = curFrames;
            av_channel_layout_copy(&encFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
            encFrame.frame->format = encGuard.ctx->sample_fmt;
            encFrame.frame->sample_rate = safeSr;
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
            if (sRet < 0) return sRet;

            while (true) {
                int rRet = avcodec_receive_packet(encGuard.ctx, pktGuard.pkt);
                if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
                if (rRet < 0) return rRet;
                av_packet_rescale_ts(pktGuard.pkt, encGuard.ctx->time_base, outStream->time_base);
                pktGuard.pkt->stream_index = 0;
                int wRet = av_interleaved_write_frame(outGuard.ctx, pktGuard.pkt);
                av_packet_unref(pktGuard.pkt);
                if (wRet < 0) return wRet;
            }
        }
        return 0;
    };

    for (size_t offset = 0; offset < totalFrames; offset += chunkFrames) {
        size_t count = std::min(chunkFrames, totalFrames - offset);
        int dstNb = av_rescale_rnd(
            swr_get_delay(swrGuard.ctx, sampleRate) + static_cast<int>(count),
            safeSr,
            sampleRate,
            AV_ROUND_UP
        );

        av_frame_unref(tmpFrame.frame);
        tmpFrame.frame->nb_samples = dstNb;
        av_channel_layout_copy(&tmpFrame.frame->ch_layout, &encGuard.ctx->ch_layout);
        tmpFrame.frame->format = encGuard.ctx->sample_fmt;
        tmpFrame.frame->sample_rate = safeSr;
        ret = av_frame_get_buffer(tmpFrame.frame, 0);
        if (ret < 0) return ret;

        const uint8_t* inPtr[1] = {
            reinterpret_cast<const uint8_t*>(pcmSamples.data() + offset * static_cast<size_t>(channels))
        };
        int conv = swr_convert(swrGuard.ctx, tmpFrame.frame->data, dstNb, inPtr, static_cast<int>(count));
        if (conv > 0) {
            av_audio_fifo_write(fifoGuard.fifo, reinterpret_cast<void**>(tmpFrame.frame->data), conv);
            ret = encodeAvailable(false);
            if (ret < 0) return ret;
        }

        if (totalFrames > 0) {
            float p = static_cast<float>(offset + count) / static_cast<float>(totalFrames);
            reportProgress(env, listener, progressBase + p * progressSpan, stageLabel);
        }
    }

    ret = encodeAvailable(true);
    if (ret < 0) return ret;

    avcodec_send_frame(encGuard.ctx, nullptr);
    while (true) {
        int rRet = avcodec_receive_packet(encGuard.ctx, pktGuard.pkt);
        if (rRet == AVERROR(EAGAIN) || rRet == AVERROR_EOF) break;
        if (rRet < 0) return rRet;
        av_packet_rescale_ts(pktGuard.pkt, encGuard.ctx->time_base, outStream->time_base);
        pktGuard.pkt->stream_index = 0;
        av_interleaved_write_frame(outGuard.ctx, pktGuard.pkt);
        av_packet_unref(pktGuard.pkt);
    }

    ret = av_write_trailer(outGuard.ctx);
    if (ret < 0) {
        setCoreError("Failed to write MP3 trailer: " + ffmpegErrStr(ret));
        return ret;
    }

    return 0;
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
    const std::string inputPath = jstringToStdString(env, jInputPath);
    const std::string outputPath = jstringToStdString(env, jOutputPath);

    const bool hasEffects = (fadeInMs > 0 || fadeOutMs > 0 || std::fabs(volumeGain - 1.0f) >= 0.02f);
    if (!hasEffects) {
        int copyRet = cutMp3StreamCopy(env, inputPath, outputPath, startMs, endMs, listener);
        if (copyRet == 0) return 0;
        if (copyRet != -1001) return copyRet;
    }

    reportProgress(env, listener, 0.08f, "Decoding segment for fade & gain mastering...");
    std::vector<float> pcm;
    int sr = 44100;
    int ch = 2;
    int decRet = decodeToInterleavedFloatPcm(inputPath, startMs, endMs, 0, 0, pcm, sr, ch);
    if (decRet < 0) return decRet;
    if (pcm.empty()) {
        setCoreError("Decoded audio segment is empty.");
        return AVERROR_INVALIDDATA;
    }

    const size_t totalFrames = pcm.size() / static_cast<size_t>(ch);
    const size_t fadeInFrames = static_cast<size_t>((std::max<int64_t>(0, fadeInMs) * sr) / 1000LL);
    const size_t fadeOutFrames = static_cast<size_t>((std::max<int64_t>(0, fadeOutMs) * sr) / 1000LL);

    reportProgress(env, listener, 0.50f, "Applying mastering fade & volume curve...");
    for (size_t f = 0; f < totalFrames; ++f) {
        float envGain = volumeGain;
        if (fadeInFrames > 0 && f < fadeInFrames) {
            envGain *= static_cast<float>(f) / static_cast<float>(fadeInFrames);
        }
        if (fadeOutFrames > 0 && f >= totalFrames - fadeOutFrames) {
            size_t rem = totalFrames - f;
            envGain *= static_cast<float>(rem) / static_cast<float>(fadeOutFrames);
        }
        for (int c = 0; c < ch; ++c) {
            float sample = pcm[f * static_cast<size_t>(ch) + c] * envGain;
            pcm[f * static_cast<size_t>(ch) + c] = std::max(-1.0f, std::min(1.0f, sample));
        }
    }

    int encRet = encodeInterleavedFloatPcmToMp3(
        env,
        pcm,
        sr,
        ch,
        bitrateKbps > 0 ? bitrateKbps : 192,
        outputPath,
        listener,
        0.55f,
        0.45f,
        "Encoding mastered MP3 (FFmpeg 6.1.2 + LAME)..."
    );
    if (encRet == 0) reportProgress(env, listener, 1.0f, "Mastered MP3 export complete.");
    return encRet;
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

    // Re-encoding merge with optional crossfade & sample-rate normalization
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

    std::vector<float> mergedPcm;
    const size_t desiredOverlapFrames = (crossfadeMs > 0)
        ? static_cast<size_t>((crossfadeMs * targetSr) / 1000LL)
        : 0;

    for (size_t i = 0; i < inputPaths.size(); ++i) {
        std::vector<float> trackPcm;
        int dummySr = targetSr;
        int dummyCh = targetCh;
        float p = (static_cast<float>(i) / static_cast<float>(inputPaths.size())) * 0.55f;
        reportProgress(env, listener, p, "Decoding track for merge...");
        int ret = decodeToInterleavedFloatPcm(inputPaths[i], 0, -1, targetSr, targetCh, trackPcm, dummySr, dummyCh);
        if (ret < 0) return ret;

        if (mergedPcm.empty() || desiredOverlapFrames == 0) {
            mergedPcm.insert(mergedPcm.end(), trackPcm.begin(), trackPcm.end());
        } else {
            size_t prevFrames = mergedPcm.size() / static_cast<size_t>(targetCh);
            size_t nextFrames = trackPcm.size() / static_cast<size_t>(targetCh);
            size_t overlap = std::min({desiredOverlapFrames, prevFrames / 2, nextFrames / 2});
            if (overlap == 0) {
                mergedPcm.insert(mergedPcm.end(), trackPcm.begin(), trackPcm.end());
            } else {
                size_t tailStart = (prevFrames - overlap) * static_cast<size_t>(targetCh);
                for (size_t f = 0; f < overlap; ++f) {
                    float t = static_cast<float>(f) / static_cast<float>(overlap);
                    float wPrev = 1.0f - t;
                    float wNext = t;
                    for (int c = 0; c < targetCh; ++c) {
                        size_t prevIdx = tailStart + f * static_cast<size_t>(targetCh) + c;
                        size_t nextIdx = f * static_cast<size_t>(targetCh) + c;
                        float mixed = mergedPcm[prevIdx] * wPrev + trackPcm[nextIdx] * wNext;
                        mergedPcm[prevIdx] = std::max(-1.0f, std::min(1.0f, mixed));
                    }
                }
                mergedPcm.insert(
                    mergedPcm.end(),
                    trackPcm.begin() + overlap * static_cast<size_t>(targetCh),
                    trackPcm.end()
                );
            }
        }
    }

    int encRet = encodeInterleavedFloatPcmToMp3(
        env,
        mergedPcm,
        targetSr,
        targetCh,
        bitrateKbps > 0 ? bitrateKbps : 192,
        outputPath,
        listener,
        0.55f,
        0.45f,
        "Encoding merged MP3 (FFmpeg 6.1.2 + LAME)..."
    );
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
            std::vector<float> pcm;
            int sr = 44100;
            int ch = 2;
            ret = decodeToInterleavedFloatPcm(inputPath, starts[i], ends[i], 0, 0, pcm, sr, ch);
            if (ret == 0) {
                ret = encodeInterleavedFloatPcmToMp3(env, pcm, sr, ch, 192, outPaths[i], nullptr, 0.0f, 0.0f, "");
            }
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
