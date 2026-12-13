package com.metrolist.music.playback.audio.bitperfect

import android.media.AudioDeviceInfo
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import timber.log.Timber
import java.nio.ByteBuffer

/**
 * Routes each configured stream to [bitPerfect] when eligible on the selected DAC,
 * or to [normal] otherwise, falling back seamlessly to [normal] if the DAC refuses.
 */
@OptIn(UnstableApi::class)
internal class BitPerfectRoutingSink(
    private val normal: AudioSink,
    private val bitPerfect: BitPerfectAudioSink,
    private val canUseDac: () -> Boolean,
    private val onNormalOutput: () -> Unit,
) : AudioSink {

    private data class LastConfig(
        val format: Format,
        val specifiedBufferSize: Int,
        val outputChannels: IntArray?,
    )

    var sourceFormat: Format? = null
    private var active: AudioSink = normal
    private var retiring: AudioSink? = null
    private var lastConfig: LastConfig? = null
    private var playing = false

    val isBitPerfect: Boolean
        get() = active === bitPerfect

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?,
    ) {
        lastConfig = LastConfig(inputFormat, specifiedBufferSize, outputChannels)
        val target = if (canUseDac() && isLosslessSource(sourceFormat?.sampleMimeType) && bitPerfect.canAccept(inputFormat)) {
            try {
                bitPerfect.sourceBitDepth = sourceFormat?.flacBits()
                bitPerfect.configure(inputFormat, specifiedBufferSize, outputChannels)
                bitPerfect
            } catch (error: AudioSink.ConfigurationException) {
                Timber.tag(TAG).i("Bit-perfect configure declined (%s); using normal sink", error.message)
                normal.configure(inputFormat, specifiedBufferSize, outputChannels)
                normal
            }
        } else {
            normal.configure(inputFormat, specifiedBufferSize, outputChannels)
            normal
        }
        if (target === normal) onNormalOutput()
        switchTo(target)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        retiring?.let { outgoing ->
            outgoing.playToEndOfStream()
            if (!outgoing.isEnded()) return false
            outgoing.reset()
            retiring = null
            if (playing) active.play()
        }
        if (active !== bitPerfect) {
            if (bitPerfect.holdsNormalOutput()) return false
            return active.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        return try {
            bitPerfect.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        } catch (error: AudioSink.InitializationException) {
            fallBack(error)
            !bitPerfect.holdsNormalOutput() && normal.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        } catch (error: AudioSink.WriteException) {
            fallBack(error)
            !bitPerfect.holdsNormalOutput() && normal.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
    }

    override fun playToEndOfStream() {
        retiring?.let { outgoing ->
            outgoing.playToEndOfStream()
            if (!outgoing.isEnded()) return
            outgoing.reset()
            retiring = null
            if (playing) active.play()
        }
        if (active !== bitPerfect) {
            normal.playToEndOfStream()
            return
        }
        try {
            bitPerfect.playToEndOfStream()
        } catch (error: AudioSink.WriteException) {
            fallBack(error)
        }
    }

    override fun isEnded(): Boolean = retiring == null && active.isEnded()

    override fun hasPendingData(): Boolean =
        retiring?.hasPendingData() == true || active.hasPendingData()

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        (retiring ?: active).getCurrentPositionUs(sourceEnded)

    override fun play() {
        playing = true
        (retiring ?: active).play()
    }

    override fun pause() {
        playing = false
        retiring?.pause()
        active.pause()
    }

    override fun flush() {
        retiring?.let {
            it.flush()
            it.reset()
        }
        retiring = null
        active.flush()
    }

    override fun reset() {
        retiring?.reset()
        retiring = null
        normal.reset()
        bitPerfect.reset()
        active = normal
    }

    override fun release() {
        normal.release()
        bitPerfect.release()
    }

    override fun handleDiscontinuity() = active.handleDiscontinuity()

    override fun supportsFormat(format: Format): Boolean =
        (canUseDac() && bitPerfect.canAccept(format)) || normal.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (canUseDac() && bitPerfect.canAccept(format)) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            normal.getFormatSupport(format)
        }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        normal.getFormatOffloadSupport(format)

    override fun getAudioTrackBufferSizeUs(): Long = active.getAudioTrackBufferSizeUs()

    override fun getPlaybackParameters(): PlaybackParameters = active.playbackParameters

    override fun getSkipSilenceEnabled(): Boolean = active.skipSilenceEnabled

    override fun getAudioAttributes(): AudioAttributes = normal.audioAttributes ?: bitPerfect.audioAttributes

    override fun getAudioCapabilities(): AudioCapabilities? = normal.audioCapabilities

    override fun setListener(listener: AudioSink.Listener) = both { it.setListener(listener) }

    override fun setPlayerId(playerId: PlayerId?) = both { it.setPlayerId(playerId) }

    override fun setClock(clock: Clock) = both { it.setClock(clock) }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) =
        both { it.setPlaybackParameters(playbackParameters) }

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) =
        both { it.setSkipSilenceEnabled(skipSilenceEnabled) }

    override fun setAudioAttributes(audioAttributes: AudioAttributes) =
        both { it.setAudioAttributes(audioAttributes) }

    override fun setAudioSessionId(audioSessionId: Int) =
        both { it.setAudioSessionId(audioSessionId) }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) =
        both { it.setAuxEffectInfo(auxEffectInfo) }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) =
        both { it.setPreferredDevice(audioDeviceInfo) }

    override fun setVirtualDeviceId(virtualDeviceId: Int) =
        both { it.setVirtualDeviceId(virtualDeviceId) }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) =
        both { it.setOutputStreamOffsetUs(outputStreamOffsetUs) }

    override fun setVolume(volume: Float) =
        both { it.setVolume(volume) }

    override fun setOffloadMode(offloadMode: Int) = normal.setOffloadMode(offloadMode)

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) =
        normal.setOffloadDelayPadding(delayInFrames, paddingInFrames)

    override fun setAudioOutputProvider(audioOutputProvider: AudioOutputProvider) =
        normal.setAudioOutputProvider(audioOutputProvider)

    override fun enableTunnelingV21() = normal.enableTunnelingV21()

    override fun disableTunneling() = normal.disableTunneling()

    private fun switchTo(target: AudioSink) {
        if (target === active) return
        val outgoing = active
        active = target
        if (outgoing.hasPendingData()) {
            retiring = outgoing
        } else {
            outgoing.reset()
            if (playing) target.play()
        }
    }

    private fun fallBack(error: Exception) {
        Timber.tag(TAG).w(error, "Bit-perfect output failed; falling back to normal sink")
        bitPerfect.reset()
        active = normal
        lastConfig?.let {
            normal.configure(it.format, it.specifiedBufferSize, it.outputChannels)
        }
        if (playing) normal.play()
    }

    private inline fun both(action: (AudioSink) -> Unit) {
        action(normal)
        action(bitPerfect)
    }

    private companion object {
        const val TAG = "BitPerfectRoutingSink"
    }
}
