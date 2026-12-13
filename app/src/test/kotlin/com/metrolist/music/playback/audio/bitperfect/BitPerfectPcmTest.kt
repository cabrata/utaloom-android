package com.metrolist.music.playback.audio.bitperfect

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BitPerfectPcmTest {

    @Test
    fun sourceBits_mapsSupportedEncodings() {
        assertEquals(16, BitPerfectPcm.sourceBits(C.ENCODING_PCM_16BIT))
        assertEquals(24, BitPerfectPcm.sourceBits(C.ENCODING_PCM_24BIT))
        assertEquals(24, BitPerfectPcm.sourceBits(C.ENCODING_PCM_FLOAT))
        assertEquals(32, BitPerfectPcm.sourceBits(C.ENCODING_PCM_32BIT))
        assertNull(BitPerfectPcm.sourceBits(C.ENCODING_MP3))
    }

    @Test
    fun outputBits_picksNarrowestLosslessDepth() {
        assertEquals(16, BitPerfectPcm.outputBits(16, listOf(16, 24, 32)))
        assertEquals(24, BitPerfectPcm.outputBits(24, listOf(16, 24, 32)))
        assertEquals(32, BitPerfectPcm.outputBits(24, listOf(16, 32)))
        assertNull(BitPerfectPcm.outputBits(24, listOf(16)))
    }

    @Test
    fun convert_16bitIdentityAnd32bitPacking_areExact() {
        val input = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(1234).putShort(-5678).putShort(32767).putShort(-32768)
        input.flip()

        val out16 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(BitPerfectPcm.convert(input.duplicate(), C.ENCODING_PCM_16BIT, 2, 16, out16))
        out16.flip()
        assertEquals(1234.toShort(), out16.getShort())
        assertEquals((-5678).toShort(), out16.getShort())

        val out32 = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(BitPerfectPcm.convert(input, C.ENCODING_PCM_16BIT, 2, 32, out32))
        out32.flip()
        assertEquals(1234 shl 16, out32.getInt())
        assertEquals(-5678 shl 16, out32.getInt())
    }

    @Test
    fun convert_float24ExactRecovery_andNonExactDetection() {
        val exactInt24 = 4_194_304 // 0.5 in 24-bit signed
        val exactFloatDiv23 = (exactInt24 / 8_388_608.0).toFloat()
        val exactFloatMedia3 = ((exactInt24 shl 8) * (1.0 / 0x7FFFFFFF)).toFloat()

        val inExact = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        inExact.putFloat(exactFloatDiv23).putFloat(exactFloatMedia3)
        inExact.flip()

        val out24 = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(BitPerfectPcm.convert(inExact, C.ENCODING_PCM_FLOAT, 2, 24, out24))

        // Arbitrary float that cannot represent an exact 24-bit integer sample
        val inInexact = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        inInexact.putFloat(0.12345678f).putFloat(-0.654321f)
        inInexact.flip()
        val out24Inexact = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        assertFalse(BitPerfectPcm.convert(inInexact, C.ENCODING_PCM_FLOAT, 2, 24, out24Inexact))
    }

    @Test
    fun audioOutputPolicy_blocksSamsungUnsafeFloatFlacDecoder() {
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.sec.flac.decoder"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.SEC.flac.decoder"))
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.android.flac.decoder"))
    }
}
