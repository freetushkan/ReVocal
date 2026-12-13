package com.freetushkan.revocal.audio

import android.os.Build
import android.os.Process
import com.freetushkan.revocal.util.AppLogger

/** Progress callback from an internal UVR window; true requests cancellation. */
internal fun interface NativeProgressListener {
    fun onProgress(progress: Float): Boolean
}

/** Both synchronized output stems returned by the UVR model. */
internal data class NativeSeparationResult(
    val sampleRate: Int,
    val vocalsLeft: FloatArray,
    val vocalsRight: FloatArray,
    val instrumentalLeft: FloatArray,
    val instrumentalRight: FloatArray,
)

/**
 * Small JNI bridge to sherpa-onnx's stable C API. Native libraries are loaded lazily
 * so unsupported ABIs produce a normal error that the UI can display, not a class-init crash.
 */
object UvrNative {
    @Volatile
    private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        try {
            // The C API is built by scripts/build_sherpa_android.sh and packaged as jniLibs.
            System.loadLibrary("sherpa-onnx-c-api")
            System.loadLibrary("revocal_ai")
            loaded = true
        } catch (error: UnsatisfiedLinkError) {
            throw IllegalStateException(
                "The offline AI runtime is unavailable for this device architecture. " +
                    "Supported architectures are ARM64 and ARMv7 Android.",
                error,
            )
        }
    }

    fun create(
        modelPath: String,
        nativeLibraryDir: String,
        numThreads: Int,
    ): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            throw IllegalStateException(
                "AI separation requires Android 8.1 (API 27) or later on this device.",
            )
        }
        ensureLoaded()
        val preferNnapi = Process.is64Bit()
        AppLogger.aiAttempt(
            "UvrNative.nativeCreate ENTER: threads=$numThreads preferNnapi=$preferNnapi",
        )
        val result = nativeCreate(modelPath, nativeLibraryDir, numThreads, preferNnapi)
        AppLogger.aiAttempt("UvrNative.nativeCreate RETURN: handleValid=${result != 0L}")
        return result
    }

    internal fun process(
        handle: Long,
        sampleRate: Int,
        left: FloatArray,
        right: FloatArray,
        onProgress: (Float) -> Boolean,
    ): NativeSeparationResult {
        ensureLoaded()

        // Avoid calling back from native inference into the JVM on 32-bit ARM.
        // On ARMv7, progress is still reported by AiVocalRemover after each complete
        // model window. This removes a fragile JNI transition from the native worker
        // thread while keeping cancellation checks between windows.
        val progressListener = if (Process.is64Bit()) {
            NativeProgressListener(onProgress)
        } else {
            null
        }
        AppLogger.aiAttempt(
            "UvrNative.nativeProcess ENTER: samples=${left.size} sampleRate=$sampleRate " +
                "callbackEnabled=${progressListener != null}",
        )
        val result = nativeProcess(
            handle,
            sampleRate,
            left,
            right,
            progressListener,
        )
        AppLogger.aiAttempt(
            "UvrNative.nativeProcess RETURN: samples=${result.vocalsLeft.size} outputRate=${result.sampleRate}",
        )
        return result
    }

    fun destroy(handle: Long) {
        if (loaded) nativeDestroy(handle)
    }

    private external fun nativeCreate(
        modelPath: String,
        nativeLibraryDir: String,
        numThreads: Int,
        preferNnapi: Boolean,
    ): Long

    private external fun nativeProcess(
        handle: Long,
        sampleRate: Int,
        left: FloatArray,
        right: FloatArray,
        progressListener: NativeProgressListener?,
    ): NativeSeparationResult

    private external fun nativeDestroy(handle: Long)

}
