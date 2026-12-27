#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <exception>
#include <stdexcept>
#include <vector>

#include "signalsmith-stretch.h"

namespace {
// Match the full pitch ratio so vocal formants stay at their original
// frequencies while the fundamental pitch moves.
constexpr float kFormantCompensation = 1.0f;
constexpr long kRandomSeed = 0x5EED1234L;
constexpr jint kEncodingPcm16Bit = 2;
constexpr jint kEncodingPcmFloat = 4;

void ThrowIllegalState(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) env->ThrowNew(cls, message);
}
void ThrowIllegalArgument(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/IllegalArgumentException");
    if (cls != nullptr) env->ThrowNew(cls, message);
}

struct PitchProcessor {
    PitchProcessor(int sr, int channels, float semitones)
        : sampleRate(sr), channelCount(channels), stretcher(kRandomSeed + sr + channels) {
        if (sr <= 0 || channels <= 0 || channels > 8) {
            throw std::invalid_argument("Invalid sample rate or channel count.");
        }
        stretcher.presetDefault(channels, static_cast<float>(sr), true);
        stretcher.setTransposeSemitones(semitones);
        const float formantFactor = std::pow(2.0f, semitones * kFormantCompensation / 12.0f);
        stretcher.setFormantFactor(formantFactor, true);
        stretcher.setFormantBase(0.0f);
        inputLatency = stretcher.inputLatency();
        outputLatency = stretcher.outputLatency();
        preRollFrames = inputLatency + outputLatency;
        if (preRollFrames <= 0) throw std::invalid_argument("Invalid Signalsmith pre-roll.");

        initialChannels.resize(channels);
        inputChannels.resize(channels);
        outputChannels.resize(channels);
        inputPointers.resize(channels);
        outputPointers.resize(channels);
        for (auto& channel : initialChannels) channel.resize(preRollFrames, 0.0f);
        const size_t reserveFrames = static_cast<size_t>(std::max(sr / 4, 16384));
        for (int c = 0; c < channels; ++c) {
            inputChannels[c].reserve(reserveFrames);
            outputChannels[c].reserve(reserveFrames);
        }
    }

    void reset() {
        stretcher.reset();
        pendingInitialFrames = 0;
        totalInputFrames = 0;
        totalOutputFrames = 0;
        primed = false;
        for (auto& channel : initialChannels) std::fill(channel.begin(), channel.end(), 0.0f);
    }

    void prime() {
        for (int c = 0; c < channelCount; ++c) inputPointers[c] = initialChannels[c].data();
        stretcher.outputSeek(inputPointers, preRollFrames);
        primed = true;
    }

    int sampleRate;
    int channelCount;
    int inputLatency = 0;
    int outputLatency = 0;
    int preRollFrames = 0;
    signalsmith::stretch::SignalsmithStretch<float> stretcher;
    std::vector<std::vector<float>> initialChannels;
    std::vector<std::vector<float>> inputChannels;
    std::vector<std::vector<float>> outputChannels;
    std::vector<float*> inputPointers;
    std::vector<float*> outputPointers;
    int pendingInitialFrames = 0;
    int64_t totalInputFrames = 0;
    int64_t totalOutputFrames = 0;
    bool primed = false;
};

PitchProcessor* FromHandle(jlong h) {
    return reinterpret_cast<PitchProcessor*>(static_cast<intptr_t>(h));
}
int BytesPerSample(jint e) {
    if (e == kEncodingPcm16Bit) return 2;
    if (e == kEncodingPcmFloat) return 4;
    return 0;
}
float ReadSample(const uint8_t* data, size_t i, jint e) {
    if (e == kEncodingPcm16Bit) {
        return static_cast<float>(reinterpret_cast<const int16_t*>(data)[i]) / 32768.0f;
    }
    const float v = reinterpret_cast<const float*>(data)[i];
    return std::isfinite(v) ? v : 0.0f;
}
void WriteSample(uint8_t* data, size_t i, jint e, float sample) {
    const float v = std::clamp(std::isfinite(sample) ? sample : 0.0f, -1.0f, 1.0f);
    if (e == kEncodingPcm16Bit) {
        const int32_t q = std::clamp(static_cast<int32_t>(std::lrint(v * 32768.0f)), -32768, 32767);
        reinterpret_cast<int16_t*>(data)[i] = static_cast<int16_t>(q);
    } else {
        reinterpret_cast<float*>(data)[i] = v;
    }
}
void LoadInput(PitchProcessor* p, const uint8_t* src, int offset, int frames, jint e) {
    for (int c = 0; c < p->channelCount; ++c) {
        auto& dst = p->inputChannels[c];
        dst.resize(static_cast<size_t>(frames));
        p->inputPointers[c] = dst.data();
        for (int f = 0; f < frames; ++f) {
            const size_t i = static_cast<size_t>(offset + f) * p->channelCount + c;
            dst[f] = ReadSample(src, i, e);
        }
    }
}
void StoreOutput(PitchProcessor* p, uint8_t* dst, int frames, jint e) {
    for (int c = 0; c < p->channelCount; ++c) {
        const auto& src = p->outputChannels[c];
        for (int f = 0; f < frames; ++f) {
            WriteSample(dst, static_cast<size_t>(f) * p->channelCount + c, e, src[f]);
        }
    }
}
void ThrowNativeException(JNIEnv* env, const std::exception& e) {
    ThrowIllegalState(env, e.what());
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_freetushkan_revocal_audio_SignalsmithPitchNative_nativeCreate(
    JNIEnv* env, jobject, jint sampleRate, jint channelCount, jfloat pitchSemitones) {
    try {
        auto* p = new PitchProcessor(sampleRate, channelCount, pitchSemitones);
        return static_cast<jlong>(reinterpret_cast<intptr_t>(p));
    } catch (const std::exception& e) {
        ThrowNativeException(env, e);
    } catch (...) {
        ThrowIllegalState(env, "Unknown error while initializing the vocal pitch processor.");
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_freetushkan_revocal_audio_SignalsmithPitchNative_nativePreRollFrames(
    JNIEnv* env, jobject, jint sampleRate, jint channelCount) {
    if (sampleRate <= 0 || channelCount <= 0 || channelCount > 8) {
        ThrowIllegalArgument(env, "Invalid audio format for vocal pitch pre-roll.");
        return 0;
    }
    try {
        signalsmith::stretch::SignalsmithStretch<float> s(kRandomSeed + sampleRate + channelCount);
        s.presetDefault(channelCount, static_cast<float>(sampleRate), true);
        return s.inputLatency() + s.outputLatency();
    } catch (const std::exception& e) {
        ThrowNativeException(env, e);
    } catch (...) {
        ThrowIllegalState(env, "Could not determine vocal pitch pre-roll.");
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_freetushkan_revocal_audio_SignalsmithPitchNative_nativeProcess(
    JNIEnv* env, jobject, jlong handle, jobject inputBuffer, jobject outputBuffer,
    jint frameCount, jint encoding) {
    auto* p = FromHandle(handle);
    if (p == nullptr || frameCount < 0) {
        ThrowIllegalArgument(env, "Invalid vocal pitch processor handle or frame count.");
        return 0;
    }
    if (frameCount == 0) return 0;
    const int bps = BytesPerSample(encoding);
    if (bps == 0) {
        ThrowIllegalArgument(env, "Unsupported PCM encoding.");
        return 0;
    }
    const jlong bytes = static_cast<jlong>(frameCount) * p->channelCount * bps;
    auto* in = static_cast<const uint8_t*>(env->GetDirectBufferAddress(inputBuffer));
    auto* out = static_cast<uint8_t*>(env->GetDirectBufferAddress(outputBuffer));
    if (in == nullptr || out == nullptr || env->GetDirectBufferCapacity(inputBuffer) < bytes ||
        env->GetDirectBufferCapacity(outputBuffer) < bytes) {
        ThrowIllegalArgument(env, "Vocal pitch requires direct PCM buffers of sufficient size.");
        return 0;
    }
    try {
        p->totalInputFrames += frameCount;
        int sourceOffset = 0;
        if (!p->primed) {
            const int take = std::min(frameCount, p->preRollFrames - p->pendingInitialFrames);
            for (int c = 0; c < p->channelCount; ++c) {
                auto& initial = p->initialChannels[c];
                for (int f = 0; f < take; ++f) {
                    const size_t i = static_cast<size_t>(f) * p->channelCount + c;
                    initial[p->pendingInitialFrames + f] = ReadSample(in, i, encoding);
                }
            }
            p->pendingInitialFrames += take;
            sourceOffset += take;
            if (p->pendingInitialFrames == p->preRollFrames) p->prime();
        }
        const int remaining = frameCount - sourceOffset;
        if (remaining <= 0 || !p->primed) return 0;

        LoadInput(p, in, sourceOffset, remaining, encoding);
        for (int c = 0; c < p->channelCount; ++c) {
            auto& outChannel = p->outputChannels[c];
            outChannel.resize(static_cast<size_t>(remaining));
            p->outputPointers[c] = outChannel.data();
        }
        p->stretcher.process(p->inputPointers, remaining, p->outputPointers, remaining);
        StoreOutput(p, out, remaining, encoding);
        p->totalOutputFrames += remaining;
        return remaining;
    } catch (const std::exception& e) {
        ThrowNativeException(env, e);
    } catch (...) {
        ThrowIllegalState(env, "Unknown error while processing the vocal audio stream.");
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_freetushkan_revocal_audio_SignalsmithPitchNative_nativeFinish(
    JNIEnv* env, jobject, jlong handle, jobject outputBuffer, jint maxFrames, jint encoding) {
    auto* p = FromHandle(handle);
    if (p == nullptr || maxFrames < 0) {
        ThrowIllegalArgument(env, "Invalid vocal pitch finish request.");
        return 0;
    }
    if (maxFrames == 0 || p->totalInputFrames == 0) return 0;
    const int bps = BytesPerSample(encoding);
    if (bps == 0 || maxFrames < p->preRollFrames) {
        ThrowIllegalArgument(env, "Invalid PCM encoding or undersized finish buffer.");
        return 0;
    }
    const jlong bytes = static_cast<jlong>(maxFrames) * p->channelCount * bps;
    auto* out = static_cast<uint8_t*>(env->GetDirectBufferAddress(outputBuffer));
    if (out == nullptr || env->GetDirectBufferCapacity(outputBuffer) < bytes) {
        ThrowIllegalArgument(env, "Vocal pitch finish buffer is too small.");
        return 0;
    }
    try {
        if (!p->primed) {
            for (int c = 0; c < p->channelCount; ++c) {
                auto& v = p->initialChannels[c];
                const float tail = p->pendingInitialFrames > 0 ? v[p->pendingInitialFrames - 1] : 0.0f;
                std::fill(v.begin() + p->pendingInitialFrames, v.end(), tail);
            }
            p->prime();
        }
        const int64_t missing64 = p->totalInputFrames - p->totalOutputFrames;
        if (missing64 < 0 || missing64 > p->preRollFrames || missing64 > maxFrames) {
            ThrowIllegalState(env, "Vocal pitch output length became inconsistent.");
            return 0;
        }
        const int missing = static_cast<int>(missing64);
        if (missing == 0) return 0;

        std::vector<std::vector<float>> zeros(p->channelCount);
        std::vector<std::vector<float>> processTail(p->channelCount);
        std::vector<std::vector<float>> flushTail(p->channelCount);
        std::vector<float*> zeroPointers(p->channelCount);
        std::vector<float*> processPointers(p->channelCount);
        std::vector<float*> flushPointers(p->channelCount);
        for (int c = 0; c < p->channelCount; ++c) {
            zeros[c].assign(static_cast<size_t>(p->inputLatency), 0.0f);
            processTail[c].resize(static_cast<size_t>(p->inputLatency));
            flushTail[c].resize(static_cast<size_t>(p->outputLatency));
            zeroPointers[c] = zeros[c].data();
            processPointers[c] = processTail[c].data();
            flushPointers[c] = flushTail[c].data();
        }
        p->stretcher.process(zeroPointers, p->inputLatency, processPointers, p->inputLatency);
        p->stretcher.flush(flushPointers, p->outputLatency, 1.0f);

        const int processFrames = std::min(missing, p->inputLatency);
        for (int c = 0; c < p->channelCount; ++c) {
            for (int f = 0; f < processFrames; ++f) {
                WriteSample(out, static_cast<size_t>(f) * p->channelCount + c, encoding, processTail[c][f]);
            }
        }
        const int flushFrames = missing - processFrames;
        for (int c = 0; c < p->channelCount; ++c) {
            for (int f = 0; f < flushFrames; ++f) {
                WriteSample(out, static_cast<size_t>(processFrames + f) * p->channelCount + c,
                    encoding, flushTail[c][f]);
            }
        }
        p->totalOutputFrames += missing;
        return missing;
    } catch (const std::exception& e) {
        ThrowNativeException(env, e);
    } catch (...) {
        ThrowIllegalState(env, "Unknown error while finalizing vocal audio.");
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_freetushkan_revocal_audio_SignalsmithPitchNative_nativeReset(
    JNIEnv*, jobject, jlong handle) {
    auto* p = FromHandle(handle);
    if (p != nullptr) p->reset();
}
extern "C" JNIEXPORT void JNICALL
Java_com_freetushkan_revocal_audio_SignalsmithPitchNative_nativeDestroy(
    JNIEnv*, jobject, jlong handle) {
    delete FromHandle(handle);
}
