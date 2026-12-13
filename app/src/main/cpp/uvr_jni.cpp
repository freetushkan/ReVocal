#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>

#include <algorithm>
#include <cstdint>
#include <new>
#include <exception>
#include <string>
#include <vector>

namespace {

constexpr char kLogTag[] = "ReVocalAI";

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)

struct SpleeterModelConfig {
    const char* vocals;
    const char* accompaniment;
};

struct UvrModelConfig {
    const char* model;
};

struct SourceSeparationModelConfig {
    SpleeterModelConfig spleeter;
    UvrModelConfig uvr;
    int32_t numThreads;
    int32_t debug;
    const char* provider;
};

struct SourceSeparationConfig {
    SourceSeparationModelConfig model;
};

struct SourceSeparation;
struct SourceSeparationStem {
    float** samples;
    int32_t numChannels;
    int32_t numSamples;
};

struct SourceSeparationOutput {
    const SourceSeparationStem* stems;
    int32_t numStems;
    int32_t sampleRate;
};

using CreateFn = const SourceSeparation* (*)(const SourceSeparationConfig*);
using DestroyFn = void (*)(const SourceSeparation*);
using ProcessFn = const SourceSeparationOutput* (*)(
    const SourceSeparation*, const float* const*, int32_t, int32_t, int32_t);
using ProgressCallbackFn = int32_t (*)(int32_t, int32_t, void*);
using ProcessWithCallbackFn = const SourceSeparationOutput* (*)(
    const SourceSeparation*, const float* const*, int32_t, int32_t, int32_t,
    ProgressCallbackFn, void*);
using DestroyOutputFn = void (*)(const SourceSeparationOutput*);

struct ProgressContext {
    JNIEnv* env;
    jobject listener;
    jmethodID method;
};

int32_t OnSourceSeparationProgress(int32_t completed, int32_t total, void* opaque) {
    auto* context = static_cast<ProgressContext*>(opaque);
    if (context == nullptr || context->env == nullptr ||
        context->listener == nullptr || context->method == nullptr) {
        return 0;
    }
    if (context->env->ExceptionCheck()) return 1;

    const float fraction = total > 0
        ? std::max(0.0f, std::min(
            1.0f, static_cast<float>(completed) / static_cast<float>(total)))
        : 0.0f;
    const jboolean shouldCancel = context->env->CallBooleanMethod(
        context->listener, context->method, static_cast<jfloat>(fraction));
    return context->env->ExceptionCheck() || shouldCancel == JNI_TRUE ? 1 : 0;
}

struct Engine {
    void* library = nullptr;
    const SourceSeparation* handle = nullptr;
    DestroyFn destroy = nullptr;
    ProcessFn process = nullptr;
    ProcessWithCallbackFn processWithCallback = nullptr;
    DestroyOutputFn destroyOutput = nullptr;
};

void ThrowIllegalState(JNIEnv* env, const std::string& message) {
    jclass exceptionClass = env->FindClass("java/lang/IllegalStateException");
    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message.c_str());
    }
}

void ThrowOutOfMemory(JNIEnv* env, const char* message) {
    jclass exceptionClass = env->FindClass("java/lang/OutOfMemoryError");
    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message);
    }
}

template <typename T>
T Resolve(void* library, const char* name) {
    return reinterpret_cast<T>(dlsym(library, name));
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_freetushkan_revocal_audio_UvrNative_nativeCreate(
    JNIEnv* env,
    jobject /* thiz */,
    jstring modelPathValue,
    jstring nativeLibraryDirValue,
    jint numThreads,
    jboolean preferNnapi) {
    if (modelPathValue == nullptr || nativeLibraryDirValue == nullptr) {
        ThrowIllegalState(env, "The AI model path or native library directory is missing.");
        return 0;
    }

    const char* modelPathChars = env->GetStringUTFChars(modelPathValue, nullptr);
    const char* libraryDirChars = env->GetStringUTFChars(nativeLibraryDirValue, nullptr);
    if (modelPathChars == nullptr || libraryDirChars == nullptr) {
        if (modelPathChars != nullptr) env->ReleaseStringUTFChars(modelPathValue, modelPathChars);
        if (libraryDirChars != nullptr) env->ReleaseStringUTFChars(nativeLibraryDirValue, libraryDirChars);
        return 0;
    }

    const std::string modelPath(modelPathChars);
    const std::string libraryPath =
        std::string(libraryDirChars) + "/libsherpa-onnx-c-api.so";

    env->ReleaseStringUTFChars(modelPathValue, modelPathChars);
    env->ReleaseStringUTFChars(nativeLibraryDirValue, libraryDirChars);

    auto* engine = new Engine();
    // The Kotlin bridge loads the C API first. Resolve the already-loaded soname
    // before falling back to the extracted native-library directory.
    engine->library = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW | RTLD_LOCAL);
    if (engine->library == nullptr) {
        engine->library = dlopen(libraryPath.c_str(), RTLD_NOW | RTLD_LOCAL);
    }
    if (engine->library == nullptr) {
        const char* error = dlerror();
        ThrowIllegalState(env, std::string("Could not load sherpa-onnx: ") +
            (error == nullptr ? "unknown linker error" : error));
        delete engine;
        return 0;
    }

    const auto create = Resolve<CreateFn>(
        engine->library, "SherpaOnnxCreateOfflineSourceSeparation");
    engine->destroy = Resolve<DestroyFn>(
        engine->library, "SherpaOnnxDestroyOfflineSourceSeparation");
    engine->process = Resolve<ProcessFn>(
        engine->library, "SherpaOnnxOfflineSourceSeparationProcess");
    engine->processWithCallback = Resolve<ProcessWithCallbackFn>(
        engine->library, "SherpaOnnxOfflineSourceSeparationProcessWithCallback");
    engine->destroyOutput = Resolve<DestroyOutputFn>(
        engine->library, "SherpaOnnxDestroySourceSeparationOutput");

    if (create == nullptr || engine->destroy == nullptr ||
        (engine->process == nullptr && engine->processWithCallback == nullptr) ||
        engine->destroyOutput == nullptr) {
        ThrowIllegalState(env, "The installed sherpa-onnx library does not expose source separation.");
        dlclose(engine->library);
        delete engine;
        return 0;
    }

    SourceSeparationConfig config{};
    config.model.uvr.model = modelPath.c_str();
    config.model.numThreads = std::max(1, static_cast<int>(numThreads));
    config.model.debug = 0;
    // NNAPI is used only in 64-bit processes. Some 32-bit vendor NNAPI
    // drivers are unstable with the UVR graph; successful session creation does
    // not guarantee that the first inference will be safe.
    if (preferNnapi == JNI_TRUE) {
        config.model.provider = "nnapi";
        LOGI("Initializing UVR with NNAPI (%d intra-op threads).", config.model.numThreads);
        engine->handle = create(&config);
        if (engine->handle == nullptr) {
            LOGE("Could not initialize UVR with NNAPI; retrying with the CPU provider.");
            config.model.provider = "cpu";
            engine->handle = create(&config);
            if (engine->handle != nullptr) {
                LOGI("UVR initialized with CPU execution provider (%d intra-op threads).",
                    config.model.numThreads);
            }
        } else {
            LOGI("UVR initialized with NNAPI execution provider (%d intra-op threads).",
                config.model.numThreads);
        }
    } else {
        config.model.provider = "cpu";
        LOGI("Initializing UVR with CPU execution provider for 32-bit process (%d intra-op threads).",
            config.model.numThreads);
        engine->handle = create(&config);
        if (engine->handle != nullptr) {
            LOGI("UVR initialized with CPU execution provider for 32-bit process.");
        }
    }
    if (engine->handle == nullptr) {
        ThrowIllegalState(env, "Could not initialize the UVR vocal-separation model with NNAPI or CPU.");
        dlclose(engine->library);
        delete engine;
        return 0;
    }

    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_freetushkan_revocal_audio_UvrNative_nativeProcess(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handleValue,
    jint sampleRate,
    jfloatArray leftValue,
    jfloatArray rightValue,
    jobject progressListener) {
    auto* engine = reinterpret_cast<Engine*>(handleValue);
    if (engine == nullptr || engine->handle == nullptr ||
        leftValue == nullptr || rightValue == nullptr) {
        ThrowIllegalState(env, "The AI separation engine is not initialized.");
        return nullptr;
    }

    const jsize leftSize = env->GetArrayLength(leftValue);
    const jsize rightSize = env->GetArrayLength(rightValue);
    if (leftSize <= 0 || leftSize != rightSize ||
        leftSize > INT32_MAX || sampleRate <= 0) {
        ThrowIllegalState(env, "The audio block has an unsupported size or format.");
        return nullptr;
    }

    std::vector<float> left;
    std::vector<float> right;
    try {
        left.resize(static_cast<size_t>(leftSize));
        right.resize(static_cast<size_t>(rightSize));
    } catch (const std::bad_alloc&) {
        ThrowOutOfMemory(env, "Not enough memory to prepare this AI audio block.");
        return nullptr;
    }
    env->GetFloatArrayRegion(leftValue, 0, leftSize, left.data());
    env->GetFloatArrayRegion(rightValue, 0, rightSize, right.data());
    if (env->ExceptionCheck()) return nullptr;

    const float* channels[] = {left.data(), right.data()};
    const SourceSeparationOutput* output = nullptr;
    LOGI("nativeProcess ENTER: sampleRate=%d frames=%d callback=%s",
        sampleRate, static_cast<int32_t>(leftSize),
        progressListener == nullptr ? "disabled" : "enabled");
    jclass listenerClass = nullptr;
    ProgressContext progressContext{env, progressListener, nullptr};

    try {
        if (progressListener != nullptr && engine->processWithCallback != nullptr) {
            listenerClass = env->GetObjectClass(progressListener);
            if (listenerClass == nullptr) return nullptr;
            progressContext.method = env->GetMethodID(listenerClass, "onProgress", "(F)Z");
            if (progressContext.method == nullptr) {
                env->DeleteLocalRef(listenerClass);
                return nullptr;
            }
            output = engine->processWithCallback(
                engine->handle, channels, 2, static_cast<int32_t>(leftSize),
                static_cast<int32_t>(sampleRate), OnSourceSeparationProgress,
                &progressContext);
            env->DeleteLocalRef(listenerClass);
        } else if (engine->process != nullptr) {
            output = engine->process(
                engine->handle, channels, 2, static_cast<int32_t>(leftSize),
                static_cast<int32_t>(sampleRate));
        }
        LOGI("nativeProcess RETURN: output=%s", output == nullptr ? "null" : "non-null");
    } catch (const std::bad_alloc&) {
        if (listenerClass != nullptr) env->DeleteLocalRef(listenerClass);
        ThrowOutOfMemory(env, "The AI engine ran out of memory while processing this audio block.");
        return nullptr;
    } catch (const std::exception& error) {
        if (listenerClass != nullptr) env->DeleteLocalRef(listenerClass);
        ThrowIllegalState(env, error.what());
        return nullptr;
    } catch (...) {
        if (listenerClass != nullptr) env->DeleteLocalRef(listenerClass);
        ThrowIllegalState(env, "The AI engine failed while processing this audio block.");
        return nullptr;
    }

    if (env->ExceptionCheck()) {
        if (output != nullptr) engine->destroyOutput(output);
        return nullptr;
    }

    if (output == nullptr || output->numStems < 2 ||
        output->stems == nullptr) {
        if (output != nullptr) engine->destroyOutput(output);
        ThrowIllegalState(env, "UVR could not separate this audio block into vocals and music.");
        return nullptr;
    }

    // UVR returns stem 0 as vocals and stem 1 as the non-vocal accompaniment.
    const SourceSeparationStem& vocals = output->stems[0];
    const SourceSeparationStem& instrumental = output->stems[1];
    const auto isValidStem = [](const SourceSeparationStem& stem) {
        return stem.numChannels >= 1 && stem.numSamples > 0 &&
            stem.samples != nullptr && stem.samples[0] != nullptr;
    };
    if (!isValidStem(vocals) || !isValidStem(instrumental) ||
        vocals.numSamples != instrumental.numSamples) {
        engine->destroyOutput(output);
        ThrowIllegalState(env, "UVR returned invalid or unsynchronized vocal and music stems.");
        return nullptr;
    }

    const int32_t count = vocals.numSamples;
    jfloatArray vocalsLeft = env->NewFloatArray(count);
    jfloatArray vocalsRight = env->NewFloatArray(count);
    jfloatArray instrumentalLeft = env->NewFloatArray(count);
    jfloatArray instrumentalRight = env->NewFloatArray(count);
    if (vocalsLeft == nullptr || vocalsRight == nullptr ||
        instrumentalLeft == nullptr || instrumentalRight == nullptr) {
        if (vocalsLeft != nullptr) env->DeleteLocalRef(vocalsLeft);
        if (vocalsRight != nullptr) env->DeleteLocalRef(vocalsRight);
        if (instrumentalLeft != nullptr) env->DeleteLocalRef(instrumentalLeft);
        if (instrumentalRight != nullptr) env->DeleteLocalRef(instrumentalRight);
        engine->destroyOutput(output);
        return nullptr;
    }

    const float* vocalRightChannel =
        vocals.numChannels > 1 && vocals.samples[1] != nullptr
            ? vocals.samples[1]
            : vocals.samples[0];
    const float* instrumentalRightChannel =
        instrumental.numChannels > 1 && instrumental.samples[1] != nullptr
            ? instrumental.samples[1]
            : instrumental.samples[0];

    env->SetFloatArrayRegion(vocalsLeft, 0, count, vocals.samples[0]);
    env->SetFloatArrayRegion(vocalsRight, 0, count, vocalRightChannel);
    env->SetFloatArrayRegion(instrumentalLeft, 0, count, instrumental.samples[0]);
    env->SetFloatArrayRegion(instrumentalRight, 0, count, instrumentalRightChannel);

    const int32_t outputSampleRate = output->sampleRate;
    engine->destroyOutput(output);
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(vocalsLeft);
        env->DeleteLocalRef(vocalsRight);
        env->DeleteLocalRef(instrumentalLeft);
        env->DeleteLocalRef(instrumentalRight);
        return nullptr;
    }

    jclass resultClass = env->FindClass(
        "com/freetushkan/revocal/audio/NativeSeparationResult");
    if (resultClass == nullptr) {
        env->DeleteLocalRef(vocalsLeft);
        env->DeleteLocalRef(vocalsRight);
        env->DeleteLocalRef(instrumentalLeft);
        env->DeleteLocalRef(instrumentalRight);
        return nullptr;
    }

    jmethodID constructor = env->GetMethodID(
        resultClass, "<init>", "(I[F[F[F[F)V");
    if (constructor == nullptr) {
        env->DeleteLocalRef(vocalsLeft);
        env->DeleteLocalRef(vocalsRight);
        env->DeleteLocalRef(instrumentalLeft);
        env->DeleteLocalRef(instrumentalRight);
        env->DeleteLocalRef(resultClass);
        return nullptr;
    }

    jobject result = env->NewObject(
        resultClass, constructor, static_cast<jint>(outputSampleRate),
        vocalsLeft, vocalsRight, instrumentalLeft, instrumentalRight);

    env->DeleteLocalRef(vocalsLeft);
    env->DeleteLocalRef(vocalsRight);
    env->DeleteLocalRef(instrumentalLeft);
    env->DeleteLocalRef(instrumentalRight);
    env->DeleteLocalRef(resultClass);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_freetushkan_revocal_audio_UvrNative_nativeDestroy(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handleValue) {
    auto* engine = reinterpret_cast<Engine*>(handleValue);
    if (engine == nullptr) return;

    if (engine->handle != nullptr && engine->destroy != nullptr) {
        engine->destroy(engine->handle);
    }
    if (engine->library != nullptr) {
        dlclose(engine->library);
    }
    delete engine;
}
