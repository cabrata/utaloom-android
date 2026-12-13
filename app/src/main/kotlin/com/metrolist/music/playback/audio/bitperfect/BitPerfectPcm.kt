package com.metrolist.music.playback.audio.bitperfect

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.round

/**
 * Lossless integer PCM representation conversion and 24-bit float recovery.
 *
 * Android's FLAC decoders often emit [C.ENCODING_PCM_FLOAT] for 24-bit sources.
 * We recover the original 24-bit integer sample and verify round-trip fidelity
 * against both `x / 2^23` (decoder scaling) and `x / 0x7FFFFFFF` (Media3 scaling).
 */
@OptIn(UnstableApi::class)
internal object BitPerfectPcm {

    private val INTEGER_BITS = listOf(16, 24, 32)
    private const val MEDIA3_FLOAT_FACTOR = 1.0 / 0x7FFFFFFF
    private const val FLOAT24_SCALE = 8388608.0
    private const val INT24_MIN = -8388608
    private const val INT24_MAX = 8388607

    fun outputBits(sourceBits: Int, supported: Collection<Int>): Int? =
        supported.filter { it in INTEGER_BITS && it >= sourceBits }.minOrNull()

    fun sourceBits(encoding: Int): Int? = when (encoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        else -> null
    }

    fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    /**
     * Converts whole frames from [input] into little-endian [outputBits] integer PCM in [output].
     * Returns `true` when every sample survived losslessly; `false` if any sample needed rounding/clamping.
     */
    fun convert(
        input: ByteBuffer,
        encoding: Int,
        channelCount: Int,
        outputBits: Int,
        output: ByteBuffer,
    ): Boolean {
        val inBytes = bytesPerSample(encoding)
        require(inBytes > 0 && channelCount > 0 && outputBits in INTEGER_BITS) {
            "Unsupported PCM conversion: encoding=$encoding channels=$channelCount outputBits=$outputBits"
        }
        val outBytes = outputBits / 8
        val inFrameBytes = inBytes * channelCount
        val outFrameBytes = outBytes * channelCount
        val frames = minOf(input.remaining() / inFrameBytes, output.remaining() / outFrameBytes)
        if (frames <= 0) return true

        val samples = frames * channelCount
        var exact = true

        // Fast path: identical little-endian integer encoding.
        val isIdenticalLe = when (outputBits) {
            16 -> encoding == C.ENCODING_PCM_16BIT
            24 -> encoding == C.ENCODING_PCM_24BIT
            32 -> encoding == C.ENCODING_PCM_32BIT
            else -> false
        }
        if (isIdenticalLe && input.order() == ByteOrder.LITTLE_ENDIAN && output.order() == ByteOrder.LITTLE_ENDIAN) {
            val byteCount = frames * inFrameBytes
            val slice = input.slice()
            slice.limit(byteCount)
            output.put(slice)
            input.position(input.position() + byteCount)
            return true
        }

        val inView = input.slice().order(ByteOrder.LITTLE_ENDIAN)
        val outView = output.slice().order(ByteOrder.LITTLE_ENDIAN)

        for (i in 0 until samples) {
            val sampleInt32: Int = when (encoding) {
                C.ENCODING_PCM_16BIT -> inView.getShort().toInt() shl 16
                C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
                    val b0 = inView.get().toInt()
                    val b1 = inView.get().toInt() and 0xFF
                    ((b0 shl 8) or b1).toShort().toInt() shl 16
                }
                C.ENCODING_PCM_24BIT -> {
                    val b0 = inView.get().toInt() and 0xFF
                    val b1 = inView.get().toInt() and 0xFF
                    val b2 = inView.get().toInt()
                    ((b2 shl 24) or (b1 shl 16) or (b0 shl 8))
                }
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                    val b0 = inView.get().toInt()
                    val b1 = inView.get().toInt() and 0xFF
                    val b2 = inView.get().toInt() and 0xFF
                    ((b0 shl 24) or (b1 shl 16) or (b2 shl 8))
                }
                C.ENCODING_PCM_32BIT -> inView.getInt()
                C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                    val b0 = inView.get().toInt() and 0xFF
                    val b1 = inView.get().toInt() and 0xFF
                    val b2 = inView.get().toInt() and 0xFF
                    val b3 = inView.get().toInt() and 0xFF
                    (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
                }
                C.ENCODING_PCM_FLOAT -> {
                    val f = inView.getFloat()
                    if (!f.isFinite()) {
                        exact = false
                        0
                    } else {
                        val recovered24 = round(f * FLOAT24_SCALE).toInt().coerceIn(INT24_MIN, INT24_MAX)
                        val fromDiv23 = (recovered24 / FLOAT24_SCALE).toFloat()
                        val fromMedia3 = ((recovered24 shl 8) * MEDIA3_FLOAT_FACTOR).toFloat()
                        if (f != fromDiv23 && f != fromMedia3) {
                            exact = false
                        }
                        recovered24 shl 8
                    }
                }
                else -> 0
            }

            when (outputBits) {
                16 -> {
                    if ((sampleInt32 and 0xFFFF) != 0) exact = false
                    outView.putShort((sampleInt32 shr 16).toShort())
                }
                24 -> {
                    if ((sampleInt32 and 0xFF) != 0) exact = false
                    val s24 = sampleInt32 shr 8
                    outView.put((s24 and 0xFF).toByte())
                    outView.put(((s24 shr 8) and 0xFF).toByte())
                    outView.put(((s24 shr 16) and 0xFF).toByte())
                }
                32 -> {
                    outView.putInt(sampleInt32)
                }
            }
        }

        input.position(input.position() + frames * inFrameBytes)
        output.position(output.position() + frames * outFrameBytes)
        return exact
    }
}
