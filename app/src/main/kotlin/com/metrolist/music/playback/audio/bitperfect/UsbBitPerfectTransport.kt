package com.metrolist.music.playback.audio.bitperfect

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer

internal class BitPerfectTransportException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Android 14+ (API 34+) bit-perfect USB mixer transport.
 *
 * Requests [AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT] on the active USB DAC,
 * pins a dedicated [AudioTrack] at unity volume, and verifies route + mixer attributes
 * remain intact during playback.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal class UsbBitPerfectTransport private constructor(
    private val manager: AudioManager,
    private val device: AudioDeviceInfo,
    private val mixer: AudioMixerAttributes,
    private val track: AudioTrack,
    val sampleRate: Int,
    val channelCount: Int,
    val outputBits: Int,
    val androidEncoding: Int,
    val channelMask: Int,
    val bufferBytes: Int,
    val bufferSizeFrames: Long,
) {
    val deviceName: String = device.productName?.toString().orEmpty().ifBlank { "USB DAC" }

    @Volatile
    private var failure: String? = null
    private var nextRouteCheckMs = 0L
    private var previousHead = 0L
    private var headWrap = 0L

    private val routingListener = AudioRouting.OnRoutingChangedListener {
        if (track.routedDevice?.id != device.id) {
            failure = "USB route changed"
        }
    }

    private val mixerListener =
        AudioManager.OnPreferredMixerAttributesChangedListener { attr, changed, value ->
            if (attr.usage == AudioAttributes.USAGE_MEDIA &&
                changed.id == device.id &&
                value != mixer
            ) {
                failure = "Bit-perfect mixer attributes changed"
            }
        }

    init {
        track.addOnRoutingChangedListener(routingListener, Handler(Looper.getMainLooper()))
        manager.addOnPreferredMixerAttributesChangedListener(Runnable::run, mixerListener)
    }

    fun write(buffer: ByteBuffer): Int {
        checkRoute()
        val written = track.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
        if (written < 0) throw BitPerfectTransportException("AudioTrack write failed ($written)")
        return written
    }

    fun play() {
        failure?.let { throw BitPerfectTransportException(it) }
        track.play()
        if (!verifiedRoute()) {
            runCatching { track.pause() }
            failure = "USB route verification failed"
            throw BitPerfectTransportException(failure!!)
        }
        nextRouteCheckMs = SystemClock.elapsedRealtime() + ROUTE_CHECK_MS
    }

    fun pause() {
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
            track.pause()
        }
    }

    fun flush() {
        pause()
        track.flush()
        previousHead = 0L
        headWrap = 0L
    }

    fun stop() {
        if (track.playState != AudioTrack.PLAYSTATE_STOPPED) {
            track.stop()
        }
    }

    fun playedFrames(): Long {
        val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        if (head < previousHead) {
            headWrap += 1L shl 32
        }
        previousHead = head
        return headWrap + head
    }

    fun release() {
        runCatching { track.removeOnRoutingChangedListener(routingListener) }
        runCatching { manager.removeOnPreferredMixerAttributesChangedListener(mixerListener) }
        runCatching { track.release() }
        runCatching { manager.clearPreferredMixerAttributes(MEDIA_ATTRIBUTES, device) }
    }

    private fun checkRoute() {
        failure?.let { throw BitPerfectTransportException(it) }
        val now = SystemClock.elapsedRealtime()
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING || now < nextRouteCheckMs) return
        if (!verifiedRoute()) {
            failure = "USB route changed"
            throw BitPerfectTransportException(failure!!)
        }
        nextRouteCheckMs = now + ROUTE_CHECK_MS
    }

    private fun verifiedRoute(): Boolean =
        track.routedDevice?.id == device.id &&
            manager.getPreferredMixerAttributes(MEDIA_ATTRIBUTES, device) == mixer

    companion object {
        private const val ROUTE_CHECK_MS = 1_000L

        val MEDIA_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        fun findUsbDevice(manager: AudioManager, preferredDevice: AudioDeviceInfo?): AudioDeviceInfo? {
            if (preferredDevice != null) {
                return preferredDevice.takeIf(::isUsbAudioDevice)
            }
            return manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull(::isUsbAudioDevice)
        }

        fun open(
            manager: AudioManager,
            preferredDevice: AudioDeviceInfo?,
            sampleRate: Int,
            channels: Int,
            sourceBits: Int,
        ): UsbBitPerfectTransport {
            val usb = findUsbDevice(manager, preferredDevice)
                ?: throw BitPerfectTransportException("No USB DAC attached")

            val bitPerfectAttrs = manager.getSupportedMixerAttributes(usb)
                .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
                .filter { it.format.sampleRate == sampleRate && it.format.channelCount == channels }
                .filter { bitsForEncoding(it.format.encoding) > 0 }

            if (bitPerfectAttrs.isEmpty()) {
                throw BitPerfectTransportException("DAC does not support $sampleRate Hz bit-perfect")
            }

            val supportedBits = bitPerfectAttrs.map { bitsForEncoding(it.format.encoding) }
            val chosenBits = BitPerfectPcm.outputBits(sourceBits, supportedBits)
                ?: throw BitPerfectTransportException("DAC does not support $sourceBits-bit PCM")

            val selected = bitPerfectAttrs.first { bitsForEncoding(it.format.encoding) == chosenBits }

            val accepted = runCatching {
                manager.setPreferredMixerAttributes(MEDIA_ATTRIBUTES, usb, selected)
            }.getOrElse {
                throw BitPerfectTransportException("Mixer rejected bit-perfect attributes", it)
            }
            if (!accepted) {
                throw BitPerfectTransportException("Mixer refused bit-perfect mode")
            }

            var track: AudioTrack? = null
            try {
                val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                val minBuf = AudioTrack.getMinBufferSize(sampleRate, mask, selected.format.encoding)
                if (minBuf <= 0) {
                    throw BitPerfectTransportException("Invalid AudioTrack buffer size ($minBuf)")
                }
                val frameBytes = channels * (chosenBits / 8)
                val bufferBytes = maxOf(minBuf * 2, (sampleRate / 5) * frameBytes)

                track = AudioTrack.Builder()
                    .setAudioAttributes(MEDIA_ATTRIBUTES)
                    .setAudioFormat(selected.format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()

                if (track.state != AudioTrack.STATE_INITIALIZED ||
                    !track.setPreferredDevice(usb) ||
                    track.sampleRate != sampleRate ||
                    track.audioFormat != selected.format.encoding ||
                    track.channelCount != channels
                ) {
                    throw BitPerfectTransportException("AudioTrack format/device mismatch")
                }
                // Volume belongs to the DAC in bit-perfect mode.
                track.setVolume(1f)

                return UsbBitPerfectTransport(
                    manager = manager,
                    device = usb,
                    mixer = selected,
                    track = track,
                    sampleRate = sampleRate,
                    channelCount = channels,
                    outputBits = chosenBits,
                    androidEncoding = selected.format.encoding,
                    channelMask = mask,
                    bufferBytes = bufferBytes,
                    bufferSizeFrames = track.bufferSizeInFrames.toLong(),
                )
            } catch (error: Exception) {
                runCatching { track?.release() }
                runCatching { manager.clearPreferredMixerAttributes(MEDIA_ATTRIBUTES, usb) }
                throw (error as? BitPerfectTransportException)
                    ?: BitPerfectTransportException("Failed to open bit-perfect AudioTrack", error)
            }
        }

        private fun bitsForEncoding(encoding: Int): Int = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 16
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
            AudioFormat.ENCODING_PCM_32BIT -> 32
            else -> 0
        }
    }
}
