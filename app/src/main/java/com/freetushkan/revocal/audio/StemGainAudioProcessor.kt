package com.freetushkan.revocal.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Applies a live gain to one stem before it reaches the shared composition mixer.
 * Each sequence owns its own instance, so source recreation cannot swap music/vocal gains.
 */
@UnstableApi
internal class StemGainAudioProcessor(initialGain: Float) : BaseAudioProcessor() {
    @Volatile
    private var targetGain = initialGain.coerceIn(0f, 1f)

    private var currentGain = targetGain

    fun setGain(gain: Float) {
        targetGain = gain.coerceIn(0f, 1f)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        return if (inputAudioFormat.channelCount > 0 && supportedEncoding) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        currentGain = targetGain
    }

    override fun onReset() {
        currentGain = targetGain
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frameSize = inputAudioFormat.bytesPerFrame
        val channelCount = inputAudioFormat.channelCount
        if (frameSize <= 0 || channelCount <= 0) return

        val frameCount = inputBuffer.remaining() / frameSize
        val outputBuffer = replaceOutputBuffer(frameCount * frameSize)
        val source = inputBuffer.order(ByteOrder.nativeOrder())
        val target = outputBuffer.order(ByteOrder.nativeOrder())

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                repeat(frameCount) {
                    currentGain += (targetGain - currentGain) * SMOOTHING
                    repeat(channelCount) {
                        val sample = source.short.toFloat()
                        val scaled = (sample * currentGain)
                            .roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        target.putShort(scaled.toShort())
                    }
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                repeat(frameCount) {
                    currentGain += (targetGain - currentGain) * SMOOTHING
                    repeat(channelCount) {
                        target.putFloat((source.float * currentGain).coerceIn(-1f, 1f))
                    }
                }
            }
        }

        inputBuffer.position(inputBuffer.limit())
        target.flip()
    }

    private companion object {
        const val SMOOTHING = 0.0025f
    }
}
