package com.metrolist.music.playback.audio.bitperfect

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.metrolist.music.constants.DacModeKey
import com.metrolist.music.constants.UsbDacBitPerfectKey
import com.metrolist.music.playback.audio.bitperfect.usb.UsbAccess
import com.metrolist.music.playback.audio.bitperfect.usb.nextAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DacRoutingTest {
    @Test
    fun `legacy setting never silently takes over a USB device`() {
        val prefs = mutablePreferencesOf()
        assertEquals(DacMode.OFF, DacSettings(prefs).mode)
        prefs[UsbDacBitPerfectKey] = true
        assertEquals(DacMode.USB_ANDROID, DacSettings(prefs).mode)
        prefs[DacModeKey] = DacMode.USB_DIRECT.name
        assertEquals(DacMode.USB_DIRECT, DacSettings(prefs).mode)
        assertFalse(DacSettings(prefs).allowFixedVolume)
        prefs[DacModeKey] = DacMode.OFF.name
        assertEquals(DacMode.OFF, DacSettings(prefs).mode)
    }

    @Test
    fun `denial sticks until manual retry or a new device and only system grant enables audio`() {
        fun next(old: UsbAccess, change: Boolean = false, grant: Boolean = false, result: Boolean = false, retry: Boolean = false) =
            nextAccess(old, change, grant, result, retry)
        assertEquals(UsbAccess.REQUESTING, next(UsbAccess.DISCONNECTED, change = true))
        assertEquals(UsbAccess.DENIED, next(UsbAccess.REQUESTING, result = true))
        assertEquals(UsbAccess.DENIED, next(UsbAccess.DENIED))
        assertEquals(UsbAccess.REQUESTING, next(UsbAccess.DENIED, retry = true))
        assertEquals(UsbAccess.REQUESTING, next(UsbAccess.DENIED, change = true))
        assertEquals(UsbAccess.GRANTED, next(UsbAccess.REQUESTING, grant = true, result = true))
        assertEquals(UsbAccess.DENIED, next(UsbAccess.GRANTED))
    }

    @Test
    fun `lossy streams and padded or converted PCM do not acquire a hi res label`() {
        assertTrue(isLosslessSource("audio/flac"))
        assertFalse(isLosslessSource("audio/opus"))
        assertFalse(isLosslessSource("audio/mp4a-latm"))
        val cd = BitPerfectStatus(active = true, exact = true, sourceBits = 16, outputBits = 32, sourceRateHz = 44100)
        assertFalse(cd.hiRes)
        assertTrue(cd.copy(sourceRateHz = 96000).hiRes)
        assertTrue(cd.copy(sourceBits = 24).hiRes)
        assertFalse(cd.copy(sourceBits = 24, dacLimited = true).hiRes)
        assertFalse(cd.copy(sourceBits = 24, exact = false).hiRes)
    }
}
