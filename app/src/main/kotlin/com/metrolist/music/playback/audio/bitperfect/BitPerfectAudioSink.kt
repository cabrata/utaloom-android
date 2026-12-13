package com.metrolist.music.playback.audio.bitperfect

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Media3 [AudioSink] that writes decoded PCM directly to [UsbBitPerfectTransport]
 * without Media3 float mixing, volume scaling, or speed resampling.
 */
@OptIn(UnstableApi::class)
internal class BitPerfectAudioSink(
    context: Context,
    private val isEnabled: () -> Boolean,
    private val isTransitioning: () -> Boolean,
    private val onStatusChanged: (BitPerfectStatus) -> Unit,
) : AudioSink {

    private val audioManager = context.getSystemService(AudioManager::class.java)

    private var listener: AudioSink.Listener? = null
    private var audioAttributes: AudioAttributes = AudioAttributes.DEFAULT
    private var preferredDevice: AudioDeviceInfo? = null
    private var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
    private var skipSilenceEnabled: Boolean = false

    private var configuredFormat: Format? = null
    private var activeFormat: Format? = null
    private var transport: UsbBitPerfectTransport? = null
    private var transportStarted = false
    private var playing = false

    private var stagingBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    private var stagingFrameBytes = 0
    private var writtenFrames = 0L
    private var submittedFrames = 0L
    private var startMediaTimeUs = C.TIME_UNSET
    private var needsResync = false
    private var endOfStream = false
    private var stopped = false
    private var exact = true
    private var advancingReported = false

    fun canAccept(format: Format): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        if (!isEnabled() || isTransitioning()) return false
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return false
        if (format.channelCount !in 1..2 || format.sampleRate <= 0) return false
        if (BitPerfectPcm.sourceBits(format.pcmEncoding) == null) return false
        val manager = audioManager ?: return false
        return UsbBitPerfectTransport.findUsbDevice(manager, preferredDevice) != null
    }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format): Boolean = canAccept(format)

    override fun getFormatSupport(format: Format): Int =
        if (canAccept(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (!canAccept(inputFormat)) {
            throw AudioSink.ConfigurationException("Bit-perfect cannot accept format $inputFormat", inputFormat)
        }
        val previous = configuredFormat
        configuredFormat = inputFormat
        exact = true

        val formatChanged = previous == null ||
            previous.sampleRate != inputFormat.sampleRate ||
            previous.channelCount != inputFormat.channelCount ||
            previous.pcmEncoding != inputFormat.pcmEncoding

        if (formatChanged && transport != null) {
            releaseTransport()
            resetCounters()
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            throw writeException("Requires Android 14+")
        }
        val format = configuredFormat ?: return false
        val activeTransport = ensureTransport(format)

        if (activeFormat == null) {
            activeFormat = format
        }
        if (startMediaTimeUs == C.TIME_UNSET) {
            startMediaTimeUs = presentationTimeUs
            needsResync = false
        } else {
            val expectedUs = startMediaTimeUs + Util.sampleCountToDurationUs(submittedFrames, format.sampleRate)
            if (needsResync || abs(expectedUs - presentationTimeUs) > MAX_TIMESTAMP_DRIFT_US) {
                startMediaTimeUs += presentationTimeUs - expectedUs
                listener?.onPositionDiscontinuity()
                needsResync = false
            }
        }

        // Drain any remaining converted staging bytes first.
        if (stagingBuffer.hasRemaining()) {
            val wrote = writeTransport(activeTransport)
            if (stagingBuffer.hasRemaining()) {
                return wrote > 0 && !buffer.hasRemaining()
            }
        }

        val inputFrameBytes = BitPerfectPcm.bytesPerSample(format.pcmEncoding) * format.channelCount
        if (inputFrameBytes <= 0 || buffer.remaining() < inputFrameBytes) return true

        val outFrameBytes = activeTransport.channelCount * (activeTransport.outputBits / 8)
        ensureStagingCapacity(OUTPUT_CHUNK_FRAMES * outFrameBytes)
        stagingFrameBytes = outFrameBytes

        val startPos = buffer.position()
        stagingBuffer.clear()
        val convertedExact = BitPerfectPcm.convert(
            input = buffer,
            encoding = format.pcmEncoding,
            channelCount = format.channelCount,
            outputBits = activeTransport.outputBits,
            output = stagingBuffer,
        )
        if (!convertedExact) {
            if (exact) {
                exact = false
                publishStatus(activeTransport)
            }
        }
        stagingBuffer.flip()
        val consumedFrames = (buffer.position() - startPos) / inputFrameBytes
        submittedFrames += consumedFrames.toLong()

        writeTransport(activeTransport)
        if (playing && !transportStarted && writtenFrames > 0) {
            try {
                activeTransport.play()
                transportStarted = true
                if (!advancingReported) {
                    advancingReported = true
                    listener?.onPositionAdvancing(SystemClock.elapsedRealtime())
                }
            } catch (e: BitPerfectTransportException) {
                throw writeException(e.message ?: "play failed", e)
            }
        }
        return !buffer.hasRemaining() && !stagingBuffer.hasRemaining()
    }

    override fun play() {
        playing = true
        val active = transport ?: return
        if (!transportStarted && writtenFrames > 0) {
            try {
                active.play()
                transportStarted = true
                if (!advancingReported) {
                    advancingReported = true
                    listener?.onPositionAdvancing(SystemClock.elapsedRealtime())
                }
            } catch (e: BitPerfectTransportException) {
                onStatusChanged(BitPerfectStatus(active = false, fallbackReason = e.message))
            }
        }
    }

    override fun pause() {
        playing = false
        transport?.pause()
        transportStarted = false
    }

    override fun flush() {
        transport?.flush()
        transportStarted = false
        resetCounters()
    }

    override fun reset() {
        releaseTransport()
        resetCounters()
        configuredFormat = null
        activeFormat = null
        onStatusChanged(BitPerfectStatus())
    }

    override fun release() {
        reset()
    }

    override fun playToEndOfStream() {
        endOfStream = true
        val active = transport ?: return
        if (stagingBuffer.hasRemaining()) {
            writeTransport(active)
        }
        if (!stagingBuffer.hasRemaining() && !stopped) {
            try {
                active.stop()
                stopped = true
            } catch (e: BitPerfectTransportException) {
                throw writeException(e.message ?: "stop failed", e)
            }
        }
    }

    override fun isEnded(): Boolean {
        if (!endOfStream || stagingBuffer.hasRemaining()) return false
        val active = transport ?: return true
        return active.playedFrames() >= writtenFrames
    }

    override fun hasPendingData(): Boolean {
        if (stagingBuffer.hasRemaining()) return true
        val active = transport ?: return false
        return active.playedFrames() < writtenFrames
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val active = transport ?: return AudioSink.CURRENT_POSITION_NOT_SET
        if (startMediaTimeUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val played = active.playedFrames()
        if (played <= 0L && !transportStarted) return AudioSink.CURRENT_POSITION_NOT_SET
        return startMediaTimeUs + Util.sampleCountToDurationUs(played, active.sampleRate)
    }

    override fun handleDiscontinuity() {
        needsResync = true
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        this.skipSilenceEnabled = skipSilenceEnabled
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilenceEnabled

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) = Unit

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        if (preferredDevice?.id != audioDeviceInfo?.id) {
            preferredDevice = audioDeviceInfo
            if (transport != null && (audioDeviceInfo == null || !isUsbAudioDevice(audioDeviceInfo))) {
                releaseTransport()
                resetCounters()
                onStatusChanged(BitPerfectStatus())
            }
        }
    }

    override fun getAudioTrackBufferSizeUs(): Long {
        val active = transport ?: return 0L
        return Util.sampleCountToDurationUs(active.bufferSizeFrames, active.sampleRate)
    }

    override fun enableTunnelingV21() = Unit

    override fun disableTunneling() = Unit

    override fun setVolume(volume: Float) = Unit

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun ensureTransport(format: Format): UsbBitPerfectTransport {
        transport?.let { return it }
        val manager = audioManager ?: throw initException(format, "AudioManager unavailable")
        val sourceBits = BitPerfectPcm.sourceBits(format.pcmEncoding)
            ?: throw initException(format, "Unsupported PCM encoding")
        val opened = try {
            UsbBitPerfectTransport.open(
                manager = manager,
                preferredDevice = preferredDevice,
                sampleRate = format.sampleRate,
                channels = format.channelCount,
                sourceBits = sourceBits,
            )
        } catch (e: BitPerfectTransportException) {
            onStatusChanged(BitPerfectStatus(active = false, fallbackReason = e.message))
            throw initException(format, e.message ?: "USB DAC open failed", e)
        }
        transport = opened
        transportStarted = false
        publishStatus(opened)
        listener?.onAudioTrackInitialized(
            AudioSink.AudioTrackConfig(
                opened.androidEncoding,
                opened.sampleRate,
                opened.channelMask,
                false,
                false,
                opened.bufferBytes,
            ),
        )
        return opened
    }

    private fun writeTransport(active: UsbBitPerfectTransport): Int {
        if (!stagingBuffer.hasRemaining()) return 0
        val written = try {
            active.write(stagingBuffer)
        } catch (e: BitPerfectTransportException) {
            onStatusChanged(BitPerfectStatus(active = false, fallbackReason = e.message))
            throw writeException(e.message ?: "write failed", e)
        }
        if (written > 0 && stagingFrameBytes > 0) {
            writtenFrames += (written / stagingFrameBytes).toLong()
        }
        return written
    }

    private fun publishStatus(active: UsbBitPerfectTransport) {
        val sourceBits = BitPerfectPcm.sourceBits(configuredFormat?.pcmEncoding ?: C.ENCODING_INVALID) ?: active.outputBits
        onStatusChanged(
            BitPerfectStatus(
                active = true,
                deviceName = active.deviceName,
                sampleRateHz = active.sampleRate,
                outputBits = active.outputBits,
                sourceBits = sourceBits,
                exact = exact,
                fallbackReason = null,
            ),
        )
    }

    private fun releaseTransport() {
        val active = transport ?: return
        transport = null
        transportStarted = false
        active.release()
    }

    private fun resetCounters() {
        stagingBuffer.clear().limit(0)
        writtenFrames = 0L
        submittedFrames = 0L
        startMediaTimeUs = C.TIME_UNSET
        needsResync = false
        endOfStream = false
        stopped = false
        advancingReported = false
    }

    private fun ensureStagingCapacity(bytes: Int) {
        if (stagingBuffer.capacity() < bytes) {
            stagingBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
        }
    }

    private fun initException(format: Format, reason: String, cause: Throwable? = null) =
        AudioSink.InitializationException(
            reason,
            0,
            format,
            /* isRecoverable = */ true,
            cause,
        )

    private fun writeException(reason: String, cause: Throwable? = null): AudioSink.WriteException =
        AudioSink.WriteException(
            android.media.AudioTrack.ERROR_DEAD_OBJECT,
            activeFormat ?: configuredFormat ?: Format.Builder().build(),
            /* isRecoverable = */ true,
        ).apply {
            if (cause != null) initCause(cause)
        }

    companion object {
        private const val OUTPUT_CHUNK_FRAMES = 4096
        private const val MAX_TIMESTAMP_DRIFT_US = 200_000L
    }
}
