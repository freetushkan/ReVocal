package com.freetushkan.revocal.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Live formant-aware pitch shifting for the isolated AI vocal stem.
 *
 * outputSeek() primes the phase-vocoder with look-ahead samples and aligns the first
 * returned output frame with the start of the media item. The end-of-stream tail is
 * drained so consecutive AI segments retain their shared timeline.
 */
@UnstableApi
internal class VocalFormantPitchAudioProcessor(
    private val pitchHalfSemitones: Int,
) : BaseAudioProcessor() {
    private var nativeHandle = 0L
    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var finishFrames = 0
    private var bytesPerFrame = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supportedEncoding || inputAudioFormat.sampleRate <= 0 ||
            inputAudioFormat.channelCount <= 0
        ) {
            releaseNative()
            return AudioProcessor.AudioFormat.NOT_SET
        }

        releaseNative()
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        bytesPerFrame = inputAudioFormat.bytesPerFrame
        finishFrames = SignalsmithPitchNative.preRollFrames(sampleRate, channelCount)
        nativeHandle = SignalsmithPitchNative.create(
            sampleRate = sampleRate,
            channelCount = channelCount,
            pitchSemitones = pitchHalfSemitones / 2f,
        )
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (nativeHandle == 0L && sampleRate > 0 && channelCount > 0) {
            nativeHandle = SignalsmithPitchNative.create(
                sampleRate = sampleRate,
                channelCount = channelCount,
                pitchSemitones = pitchHalfSemitones / 2f,
            )
        } else if (nativeHandle != 0L) {
            SignalsmithPitchNative.reset(nativeHandle)
        }
    }

    override fun onReset() {
        releaseNative()
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        finishFrames = 0
        bytesPerFrame = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (nativeHandle == 0L || bytesPerFrame <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val inputBytes = inputBuffer.remaining()
        val frameCount = inputBytes / bytesPerFrame
        val outputBuffer = replaceOutputBuffer(inputBytes)
        val outputFrames = if (frameCount > 0) {
            SignalsmithPitchNative.process(
                handle = nativeHandle,
                input = inputBuffer.slice().order(ByteOrder.nativeOrder()),
                output = outputBuffer.slice().order(ByteOrder.nativeOrder()),
                frameCount = frameCount,
                encoding = encoding,
            )
        } else {
            0
        }
        inputBuffer.position(inputBuffer.limit())
        outputBuffer.position(outputFrames * bytesPerFrame)
        outputBuffer.flip()
    }

    override fun onQueueEndOfStream() {
        if (nativeHandle == 0L || finishFrames <= 0 || bytesPerFrame <= 0) return

        val outputBuffer = replaceOutputBuffer(finishFrames * bytesPerFrame)
        val outputFrames = SignalsmithPitchNative.finish(
            handle = nativeHandle,
            output = outputBuffer.slice().order(ByteOrder.nativeOrder()),
            maxFrames = finishFrames,
            encoding = encoding,
        )
        outputBuffer.position(outputFrames * bytesPerFrame)
        outputBuffer.flip()
        releaseNative()
    }

    private fun releaseNative() {
        if (nativeHandle != 0L) {
            SignalsmithPitchNative.destroy(nativeHandle)
            nativeHandle = 0L
        }
    }
}

/** JNI bridge to the MIT-licensed Signalsmith Stretch implementation. */
internal object SignalsmithPitchNative {
    @Volatile
    private var loaded = false

    private val finishFrameCache = ConcurrentHashMap<Long, Int>()

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        System.loadLibrary("revocal_ai")
        loaded = true
    }

    fun isAvailable(): Boolean = runCatching {
        ensureLoaded()
        true
    }.getOrDefault(false)

    fun create(sampleRate: Int, channelCount: Int, pitchSemitones: Float): Long {
        ensureLoaded()
        return nativeCreate(sampleRate, channelCount, pitchSemitones).also {
            check(it != 0L) { "Could not initialize the vocal pitch processor." }
        }
    }

    fun preRollFrames(sampleRate: Int, channelCount: Int): Int {
        ensureLoaded()
        val key = (sampleRate.toLong() shl 32) or (channelCount.toLong() and 0xffffffffL)
        return finishFrameCache.computeIfAbsent(key) {
            nativePreRollFrames(sampleRate, channelCount).also { frames ->
                check(frames > 0) { "Could not determine vocal pitch pre-roll." }
            }
        }
    }

    fun process(
        handle: Long,
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        encoding: Int,
    ): Int = nativeProcess(handle, input, output, frameCount, encoding)

    fun finish(handle: Long, output: ByteBuffer, maxFrames: Int, encoding: Int): Int =
        nativeFinish(handle, output, maxFrames, encoding)

    fun reset(handle: Long) = nativeReset(handle)
    fun destroy(handle: Long) = nativeDestroy(handle)

    private external fun nativeCreate(sampleRate: Int, channelCount: Int, pitchSemitones: Float): Long
    private external fun nativePreRollFrames(sampleRate: Int, channelCount: Int): Int
    private external fun nativeProcess(
        handle: Long,
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        encoding: Int,
    ): Int
    private external fun nativeFinish(
        handle: Long,
        output: ByteBuffer,
        maxFrames: Int,
        encoding: Int,
    ): Int
    private external fun nativeReset(handle: Long)
    private external fun nativeDestroy(handle: Long)
}
