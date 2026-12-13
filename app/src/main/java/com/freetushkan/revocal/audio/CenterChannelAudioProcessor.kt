package com.freetushkan.revocal.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Lightweight frequency-selective center reduction.
 *
 * The stereo signal is treated as Mid = (L + R) / 2 and Side = (L - R) / 2.
 * A band-pass filter isolates the vocal-focused range in Mid; only that part
 * is attenuated. Side remains untouched, and low bass / upper treble in Mid
 * are retained as much as the filter slopes allow.
 */
@UnstableApi
class CenterChannelAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var targetIntensity = DEFAULT_INTENSITY

    private var currentIntensity = DEFAULT_INTENSITY

    private val midHighPass = BiquadFilter()
    private val midLowPass = BiquadFilter()

    fun setIntensity(intensity: Float) {
        targetIntensity = intensity.coerceIn(0f, 1f)
    }

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT

        if (inputAudioFormat.channelCount != 2 || !supportedEncoding ||
            inputAudioFormat.sampleRate <= 0
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }

        val sampleRate = inputAudioFormat.sampleRate.toDouble()
        val highCutoff = minOf(VOCAL_HIGH_CUTOFF_HZ, sampleRate * 0.45)
        val lowCutoff = minOf(VOCAL_LOW_CUTOFF_HZ, highCutoff * 0.25)
        midHighPass.configure(
            cutoffHz = lowCutoff,
            sampleRateHz = sampleRate,
            highPass = true,
        )
        midLowPass.configure(
            cutoffHz = highCutoff,
            sampleRateHz = sampleRate,
            highPass = false,
        )
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        currentIntensity = targetIntensity
        midHighPass.reset()
        midLowPass.reset()
    }

    override fun onReset() {
        targetIntensity = DEFAULT_INTENSITY
        currentIntensity = DEFAULT_INTENSITY
        midHighPass.reset()
        midLowPass.reset()
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val frameSize = inputAudioFormat.bytesPerFrame
        if (frameSize <= 0) return

        val frameCount = inputBuffer.remaining() / frameSize
        val outputBuffer = replaceOutputBuffer(frameCount * frameSize)
        val source = inputBuffer.order(ByteOrder.nativeOrder())
        val target = outputBuffer.order(ByteOrder.nativeOrder())

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                repeat(frameCount) {
                    currentIntensity += (targetIntensity - currentIntensity) * SMOOTHING
                    val left = source.short.toDouble()
                    val right = source.short.toDouble()

                    val mid = (left + right) * 0.5
                    val side = (left - right) * 0.5
                    val vocalBand = midLowPass.process(midHighPass.process(mid))
                    val reducedMid = mid - vocalBand * currentIntensity

                    val processedLeft = (reducedMid + side)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    val processedRight = (reducedMid - side)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

                    target.putShort(processedLeft.toShort())
                    target.putShort(processedRight.toShort())
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                repeat(frameCount) {
                    currentIntensity += (targetIntensity - currentIntensity) * SMOOTHING
                    val left = source.float.toDouble()
                    val right = source.float.toDouble()

                    val mid = (left + right) * 0.5
                    val side = (left - right) * 0.5
                    val vocalBand = midLowPass.process(midHighPass.process(mid))
                    val reducedMid = mid - vocalBand * currentIntensity

                    target.putFloat((reducedMid + side).coerceIn(-1.0, 1.0).toFloat())
                    target.putFloat((reducedMid - side).coerceIn(-1.0, 1.0).toFloat())
                }
            }
        }

        inputBuffer.position(inputBuffer.limit())
        target.flip()
    }

    private companion object {
        const val DEFAULT_INTENSITY = 1f
        const val VOCAL_LOW_CUTOFF_HZ = 120.0
        const val VOCAL_HIGH_CUTOFF_HZ = 7_000.0

        // Smooth changes over a few milliseconds to avoid clicks while moving the slider.
        const val SMOOTHING = 0.0025f
    }
}

/** Second-order Butterworth biquad in transposed direct-form II. */
private class BiquadFilter {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var z1 = 0.0
    private var z2 = 0.0

    fun configure(cutoffHz: Double, sampleRateHz: Double, highPass: Boolean) {
        val safeSampleRate = sampleRateHz.coerceAtLeast(1.0)
        val safeCutoff = cutoffHz.coerceIn(1.0, safeSampleRate * 0.49)
        val omega = 2.0 * PI * safeCutoff / safeSampleRate
        val cosine = cos(omega)
        val alpha = sin(omega) / (2.0 * BUTTERWORTH_Q)
        val a0 = 1.0 + alpha
        val scale = 1.0 / a0

        if (highPass) {
            val onePlusCosine = 1.0 + cosine
            b0 = onePlusCosine * 0.5 * scale
            b1 = -onePlusCosine * scale
            b2 = onePlusCosine * 0.5 * scale
        } else {
            val oneMinusCosine = 1.0 - cosine
            b0 = oneMinusCosine * 0.5 * scale
            b1 = oneMinusCosine * scale
            b2 = oneMinusCosine * 0.5 * scale
        }

        a1 = -2.0 * cosine * scale
        a2 = (1.0 - alpha) * scale
        reset()
    }

    fun process(input: Double): Double {
        val output = b0 * input + z1
        z1 = b1 * input - a1 * output + z2
        z2 = b2 * input - a2 * output
        return output
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    private companion object {
        const val BUTTERWORTH_Q = 0.7071067811865476
    }
}
