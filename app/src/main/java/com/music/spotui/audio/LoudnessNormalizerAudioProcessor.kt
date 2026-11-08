package com.music.spotui.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Media3 [AudioProcessor] providing real-time audio volume normalization and soft-knee
 * peak limiting matching the Spotify standard (-14 dB LUFS).
 *
 * - Normal: -14.0 dB LUFS (Spotify standard target)
 * - Quiet:  -19.0 dB LUFS
 * - Loud:   -11.0 dB LUFS
 *
 * Uses an envelope follower with smooth attack/release transitions to prevent pumping,
 * and polynomial soft-saturation to eliminate digital clipping on louder peaks.
 */
@UnstableApi
class LoudnessNormalizerAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var targetLufs: Float = TARGET_NORMAL
        set(value) {
            field = value
            targetRms = 10f.pow(value / 20f).toDouble()
        }

    private var targetRms: Double = 10f.pow(TARGET_NORMAL / 20f).toDouble()

    private var sampleRate = 0
    private var channelCount = 0

    // Smooth gain multiplier tracking
    private var currentGain = 1.0
    private var shortTermRms = 0.15

    companion object {
        const val TARGET_QUIET = -19.0f
        const val TARGET_NORMAL = -14.0f
        const val TARGET_LOUD = -11.0f

        private const val MAX_GAIN = 3.5 // +10.8 dB max boost
        private const val MIN_GAIN = 0.25 // -12 dB max cut
        private const val LIMITER_THRESHOLD = 0.88 // Soft knee threshold
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (!enabled || sampleRate == 0) {
            val output = replaceOutputBuffer(remaining)
            copyBuffer(inputBuffer, output, remaining)
            output.flip()
            return
        }

        val output = replaceOutputBuffer(remaining)
        inputBuffer.order(ByteOrder.nativeOrder())

        when (channelCount) {
            1 -> processMono(inputBuffer, output)
            2 -> processStereo(inputBuffer, output)
            else -> copyBuffer(inputBuffer, output, remaining)
        }

        output.flip()
    }

    private fun copyBuffer(src: ByteBuffer, dst: ByteBuffer, size: Int) {
        if (src === dst) {
            dst.position(0)
            dst.limit(size)
            return
        }
        val pos = src.position()
        for (i in 0 until size) {
            dst.put(src.get(pos + i))
        }
        src.position(pos + size)
    }

    private fun processMono(input: ByteBuffer, output: ByteBuffer) {
        // Measure block energy
        var sumSquares = 0.0
        var sampleCount = 0
        val startPos = input.position()

        while (input.remaining() >= 2) {
            val sample = input.short.toDouble() / Short.MAX_VALUE
            sumSquares += sample * sample
            sampleCount++
        }

        input.position(startPos)

        if (sampleCount > 0) {
            val blockRms = sqrt(sumSquares / sampleCount)
            updateGain(blockRms)
        }

        while (input.remaining() >= 2) {
            val sample = input.short.toDouble() / Short.MAX_VALUE
            val normalized = applyGainAndLimit(sample * currentGain)
            output.putShort((normalized * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
    }

    private fun processStereo(input: ByteBuffer, output: ByteBuffer) {
        var sumSquares = 0.0
        var sampleCount = 0
        val startPos = input.position()

        while (input.remaining() >= 4) {
            val left = input.short.toDouble() / Short.MAX_VALUE
            val right = input.short.toDouble() / Short.MAX_VALUE
            sumSquares += (left * left + right * right) * 0.5
            sampleCount++
        }

        input.position(startPos)

        if (sampleCount > 0) {
            val blockRms = sqrt(sumSquares / sampleCount)
            updateGain(blockRms)
        }

        while (input.remaining() >= 4) {
            val left = input.short.toDouble() / Short.MAX_VALUE
            val right = input.short.toDouble() / Short.MAX_VALUE

            val normL = applyGainAndLimit(left * currentGain)
            val normR = applyGainAndLimit(right * currentGain)

            output.putShort((normL * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            output.putShort((normR * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
    }

    private fun updateGain(blockRms: Double) {
        if (blockRms < 0.005) {
            // Near-silence: preserve existing gain without boosting noise floor
            return
        }

        // Smoothly update running RMS
        val alphaRms = 0.08
        shortTermRms = (1.0 - alphaRms) * shortTermRms + alphaRms * blockRms

        val desiredGain = (targetRms / max(0.01, shortTermRms)).coerceIn(MIN_GAIN, MAX_GAIN)

        // Asymmetric attack/release: fast attack to tame sudden spikes, slow release for natural decay
        val smoothing = if (desiredGain < currentGain) 0.15 else 0.03
        currentGain += (desiredGain - currentGain) * smoothing
    }

    /**
     * Soft-knee peak limiter: compresses signal above LIMITER_THRESHOLD smoothly
     * using quadratic polynomial knee to prevent digital clipping while retaining punch.
     */
    private fun applyGainAndLimit(sample: Double): Double {
        val absSample = abs(sample)
        if (absSample <= LIMITER_THRESHOLD) {
            return sample
        }
        val over = absSample - LIMITER_THRESHOLD
        val range = 1.0 - LIMITER_THRESHOLD
        val compressed = LIMITER_THRESHOLD + range * (1.0 - 1.0 / (1.0 + over / range))
        return if (sample < 0) -compressed.coerceAtMost(0.999) else compressed.coerceAtMost(0.999)
    }

    override fun onFlush() {
        super.onFlush()
        currentGain = 1.0
        shortTermRms = 0.15
    }

    override fun onReset() {
        super.onReset()
        enabled = true
        targetLufs = TARGET_NORMAL
        currentGain = 1.0
        shortTermRms = 0.15
    }
}

