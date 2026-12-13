package com.metrolist.music.playback.audio.bitperfect

import android.media.AudioDeviceInfo
import android.media.AudioFormat

/**
 * Live telemetry of the Android 14+ USB DAC bit-perfect audio path.
 */
data class BitPerfectStatus(
    val active: Boolean = false,
    val deviceName: String? = null,
    val sampleRateHz: Int = 0,
    val outputBits: Int = 0,
    val sourceBits: Int = 0,
    val exact: Boolean = false,
    val fallbackReason: String? = null,
)

fun isUsbAudioDevice(device: AudioDeviceInfo): Boolean =
    device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
        device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
        device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY

/**
 * Route-aware PCM float output policy.
 *
 * Built-in phone speakers must stay on integer PCM because some OEM mixer paths
 * accept float AudioTracks and then distort or mis-timestamp FLAC output.
 * External routes (USB, Wired, HDMI, Bluetooth) may use Float32 when enabled
 * and advertised by the active [AudioDeviceInfo].
 */
object AudioOutputPolicy {
    fun shouldUseFloatOutput(
        enabled: Boolean,
        device: AudioDeviceInfo?,
    ): Boolean {
        if (!enabled || device == null) return false
        if (device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
            device.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        ) {
            return false
        }
        return device.encodings.contains(AudioFormat.ENCODING_PCM_FLOAT)
    }

    /** Samsung's vendor FLAC decoder emits invalid timestamps with PCM float. */
    fun isUnsafeFloatFlacDecoder(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized == "c2.sec.flac.decoder" ||
            (normalized.startsWith("omx.sec.") && normalized.contains("flac"))
    }
}
