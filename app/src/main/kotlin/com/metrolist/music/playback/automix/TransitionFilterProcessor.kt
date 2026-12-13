package com.metrolist.music.playback.automix

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.tan

/**
 * 4th-order Butterworth (24 dB/octave) cascaded state-variable low-pass and high-pass filter
 * with smooth per-block cutoff gliding for Automix transitions.
 */
@UnstableApi
class TransitionFilterProcessor : BaseAudioProcessor() {

    @Volatile
    private var targetLowPassHz: Float = OPEN_HZ

    @Volatile
    private var targetHighPassHz: Float = OFF_HZ

    private var encoding = C.ENCODING_INVALID
    private var channelCount = 0
    private var sampleRate = 0

    private var currentLowPassHz = OPEN_HZ
    private var currentHighPassHz = OFF_HZ

    private var lowState = FloatArray(0)
    private var highState = FloatArray(0)

    private val lowA1 = FloatArray(STAGES)
    private val lowA2 = FloatArray(STAGES)
    private val lowA3 = FloatArray(STAGES)
    private val highA1 = FloatArray(STAGES)
    private val highA2 = FloatArray(STAGES)
    private val highA3 = FloatArray(STAGES)
    private val highK = FloatArray(STAGES)

    private var filterStateDirty = false

    fun setCutoffs(lowPassHz: Float, highPassHz: Float) {
        targetLowPassHz = lowPassHz.coerceIn(MIN_HZ, OPEN_HZ)
        targetHighPassHz = highPassHz.coerceIn(OFF_HZ, MAX_HIGH_PASS_HZ)
    }

    fun open() = setCutoffs(OPEN_HZ, OFF_HZ)

    fun resetNow() {
        targetLowPassHz = OPEN_HZ
        targetHighPassHz = OFF_HZ
        currentLowPassHz = OPEN_HZ
        currentHighPassHz = OFF_HZ
        lowState.fill(0f)
        highState.fill(0f)
        filterStateDirty = false
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supported || inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            encoding = C.ENCODING_INVALID
            return AudioProcessor.AudioFormat.NOT_SET
        }
        encoding = inputAudioFormat.encoding
        channelCount = inputAudioFormat.channelCount
        sampleRate = inputAudioFormat.sampleRate
        lowState = FloatArray(channelCount * STAGES * 2)
        highState = FloatArray(channelCount * STAGES * 2)
        filterStateDirty = false
        updateLowCoefficients(currentLowPassHz)
        updateHighCoefficients(currentHighPassHz)
        return inputAudioFormat
    }

    override fun onFlush() {
        lowState.fill(0f)
        highState.fill(0f)
        filterStateDirty = false
        currentLowPassHz = targetLowPassHz
        currentHighPassHz = targetHighPassHz
        if (sampleRate > 0) {
            updateLowCoefficients(currentLowPassHz)
            updateHighCoefficients(currentHighPassHz)
        }
    }

    override fun onReset() {
        encoding = C.ENCODING_INVALID
        channelCount = 0
        sampleRate = 0
        lowState = FloatArray(0)
        highState = FloatArray(0)
        resetNow()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameBytes = bytesPerSample * channelCount
        if (frameBytes <= 0) return

        val totalFrames = inputBuffer.remaining() / frameBytes
        if (totalFrames <= 0) return

        val output = replaceOutputBuffer(totalFrames * frameBytes)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)

        // Fast bypass when both filters are parked and settled.
        if (currentLowPassHz >= OPEN_HZ - SETTLED_HZ &&
            targetLowPassHz >= OPEN_HZ - SETTLED_HZ &&
            currentHighPassHz <= OFF_HZ + SETTLED_HZ &&
            targetHighPassHz <= OFF_HZ + SETTLED_HZ
        ) {
            if (filterStateDirty) {
                lowState.fill(0f)
                highState.fill(0f)
                filterStateDirty = false
            }
            val slice = inputBuffer.slice()
            slice.limit(totalFrames * frameBytes)
            output.put(slice)
            inputBuffer.position(inputBuffer.position() + totalFrames * frameBytes)
            output.flip()
            return
        }

        var framesLeft = totalFrames
        while (framesLeft > 0) {
            val blockFrames = min(framesLeft, GLIDE_FRAMES)
            glideCutoffs()
            val lpActive = currentLowPassHz < OPEN_HZ - SETTLED_HZ
            val hpActive = currentHighPassHz > OFF_HZ + SETTLED_HZ
            if (lpActive || hpActive) filterStateDirty = true

            for (f in 0 until blockFrames) {
                for (ch in 0 until channelCount) {
                    var x = if (encoding == C.ENCODING_PCM_FLOAT) {
                        inputBuffer.getFloat()
                    } else {
                        inputBuffer.getShort() / 32768f
                    }
                    if (!x.isFinite()) x = 0f
                    if (hpActive) x = highPass(ch, x)
                    if (lpActive) x = lowPass(ch, x)
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        output.putFloat(x.coerceIn(-1f, 1f))
                    } else {
                        output.putShort((x.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                    }
                }
            }
            framesLeft -= blockFrames
        }
        output.flip()
    }

    private fun glideCutoffs() {
        val targetLp = targetLowPassHz
        val targetHp = targetHighPassHz
        val lpDiff = targetLp - currentLowPassHz
        val hpDiff = targetHp - currentHighPassHz

        if (kotlin.math.abs(lpDiff) <= SETTLED_HZ) {
            currentLowPassHz = targetLp
        } else {
            currentLowPassHz += lpDiff * GLIDE_RATE
        }
        if (kotlin.math.abs(hpDiff) <= SETTLED_HZ) {
            currentHighPassHz = targetHp
        } else {
            currentHighPassHz += hpDiff * GLIDE_RATE
        }
        updateLowCoefficients(currentLowPassHz)
        updateHighCoefficients(currentHighPassHz)
    }

    private fun updateLowCoefficients(cutoffHz: Float) {
        if (sampleRate <= 0) return
        val maxHz = sampleRate * MAX_CUTOFF_FRACTION
        val g = tan(PI * cutoffHz.coerceIn(MIN_HZ, maxHz) / sampleRate).toFloat()
        for (s in 0 until STAGES) {
            val k = 1f / BUTTERWORTH_Q[s]
            val a1 = 1f / (1f + g * (g + k))
            val a2 = g * a1
            val a3 = g * a2
            lowA1[s] = a1
            lowA2[s] = a2
            lowA3[s] = a3
        }
    }

    private fun updateHighCoefficients(cutoffHz: Float) {
        if (sampleRate <= 0) return
        val maxHz = sampleRate * MAX_CUTOFF_FRACTION
        val g = tan(PI * cutoffHz.coerceIn(MIN_HZ, maxHz) / sampleRate).toFloat()
        for (s in 0 until STAGES) {
            val k = 1f / BUTTERWORTH_Q[s]
            val a1 = 1f / (1f + g * (g + k))
            val a2 = g * a1
            val a3 = g * a2
            highA1[s] = a1
            highA2[s] = a2
            highA3[s] = a3
            highK[s] = k
        }
    }

    private fun lowPass(channel: Int, input: Float): Float {
        var value = input
        for (stage in 0 until STAGES) {
            val i = (channel * STAGES + stage) * 2
            val ic1 = lowState[i]
            val ic2 = lowState[i + 1]
            val v3 = value - ic2
            val v1 = lowA1[stage] * ic1 + lowA2[stage] * v3
            val v2 = ic2 + lowA2[stage] * ic1 + lowA3[stage] * v3
            lowState[i] = 2f * v1 - ic1
            lowState[i + 1] = 2f * v2 - ic2
            value = v2
        }
        return value
    }

    private fun highPass(channel: Int, input: Float): Float {
        var value = input
        for (stage in 0 until STAGES) {
            val i = (channel * STAGES + stage) * 2
            val ic1 = highState[i]
            val ic2 = highState[i + 1]
            val v3 = value - ic2
            val v1 = highA1[stage] * ic1 + highA2[stage] * v3
            val v2 = ic2 + highA2[stage] * ic1 + highA3[stage] * v3
            highState[i] = 2f * v1 - ic1
            highState[i + 1] = 2f * v2 - ic2
            value -= highK[stage] * v1 + v2
        }
        return value
    }

    companion object {
        const val OPEN_HZ = 20_000f
        const val OFF_HZ = 20f
        const val MAX_HIGH_PASS_HZ = 2_000f
        private const val MIN_HZ = 10f
        private const val STAGES = 2
        private val BUTTERWORTH_Q = floatArrayOf(0.54120f, 1.30656f)
        private const val GLIDE_FRAMES = 64
        private const val GLIDE_RATE = 0.05f
        private const val SETTLED_HZ = 1f
        private const val MAX_CUTOFF_FRACTION = 0.45f
    }
}
