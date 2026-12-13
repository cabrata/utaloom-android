package com.metrolist.music.discord

import com.metrolist.music.ui.player.AudioQualityInfo
import java.util.Locale

private const val DISCORD_TEXT_LIMIT = 128

/**
 * Formats the optional audio quality line shown on Discord Rich Presence.
 *
 * Only premium formats (Lossless, Hi-Res Lossless, Dolby Atmos) are surfaced,
 * matching BitChord's Discord card behavior.
 */
internal fun discordAudioQualityLine(
    info: AudioQualityInfo?,
    channelCount: Int? = null,
): String? {
    info ?: return null

    val tierLabel = when (info.tier) {
        AudioQualityInfo.Tier.DOLBY_ATMOS -> "Dolby Atmos"
        AudioQualityInfo.Tier.HI_RES -> "Hi-Res Lossless"
        AudioQualityInfo.Tier.LOSSLESS -> "Lossless"
        AudioQualityInfo.Tier.HIGH_QUALITY, AudioQualityInfo.Tier.LOSSY -> return null
    }

    return buildList {
        add(tierLabel)
        info.codec.takeIf { it.isNotBlank() }?.let(::add)
        info.bitrateKbps?.takeIf { it > 0 }?.let { add("$it kbps") }
        info.bitDepth?.takeIf { it > 0 }?.let { add("$it-bit") }
        info.sampleRateHz?.takeIf { it > 0 }?.let { hz ->
            val khz = String.format(Locale.ROOT, "%.1f", hz / 1000f).removeSuffix(".0")
            add("$khz kHz")
        }
        channelCount?.takeIf { it > 0 }?.let { ch ->
            add(
                when (ch) {
                    1 -> "Mono"
                    2 -> "Stereo"
                    else -> "$ch ch"
                },
            )
        }
    }.joinToString(" · ").take(DISCORD_TEXT_LIMIT).trimEnd()
}
