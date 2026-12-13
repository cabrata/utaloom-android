package com.metrolist.music.discord

import com.metrolist.music.ui.player.AudioQualityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordAudioQualityTest {

    @Test
    fun returnsNullForLossyAndHighQuality() {
        assertNull(discordAudioQualityLine(null))
        assertNull(
            discordAudioQualityLine(
                AudioQualityInfo(
                    tier = AudioQualityInfo.Tier.LOSSY,
                    codec = "Opus",
                    addon = null,
                    bitrateKbps = 128,
                    sampleRateHz = 48_000,
                ),
            ),
        )
        assertNull(
            discordAudioQualityLine(
                AudioQualityInfo(
                    tier = AudioQualityInfo.Tier.HIGH_QUALITY,
                    codec = "AAC",
                    addon = null,
                    bitrateKbps = 256,
                    sampleRateHz = 44_100,
                ),
            ),
        )
    }

    @Test
    fun formatsHiResLosslessLosslessAndDolbyAtmos() {
        val hiRes = discordAudioQualityLine(
            AudioQualityInfo(
                tier = AudioQualityInfo.Tier.HI_RES,
                codec = "FLAC",
                addon = "Addon",
                bitDepth = 24,
                sampleRateHz = 96_000,
                bitrateKbps = 4608,
            ),
            channelCount = 2,
        )
        assertEquals("Hi-Res Lossless · FLAC · 4608 kbps · 24-bit · 96 kHz · Stereo", hiRes)

        val lossless = discordAudioQualityLine(
            AudioQualityInfo(
                tier = AudioQualityInfo.Tier.LOSSLESS,
                codec = "FLAC",
                addon = "Addon",
                bitDepth = 16,
                sampleRateHz = 44_100,
            ),
            channelCount = 2,
        )
        assertEquals("Lossless · FLAC · 16-bit · 44.1 kHz · Stereo", lossless)

        val atmos = discordAudioQualityLine(
            AudioQualityInfo(
                tier = AudioQualityInfo.Tier.DOLBY_ATMOS,
                codec = "E-AC-3 JOC",
                addon = "Addon",
                bitrateKbps = 768,
            ),
            channelCount = 6,
        )
        assertEquals("Dolby Atmos · E-AC-3 JOC · 768 kbps · 6 ch", atmos)
        assertTrue((hiRes?.length ?: 0) <= 128)
    }
}
