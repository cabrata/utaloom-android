package com.metrolist.music.playback.audio.bitperfect

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.Format
import androidx.media3.extractor.FlacStreamMetadata
import com.metrolist.music.constants.DacConvertKey
import com.metrolist.music.constants.DacFixedVolumeKey
import com.metrolist.music.constants.DacModeKey
import com.metrolist.music.constants.UsbDacBitPerfectKey
import com.metrolist.music.constants.UsbDacFloatOutputKey
import com.metrolist.music.extensions.toEnum

internal enum class DacMode(val minimumSdk: Int) {
    OFF(26), USB_DIRECT(26), USB_ANDROID(34), DAP_EXCLUSIVE(27),
}

internal data class DacSettings(
    val mode: DacMode = DacMode.OFF,
    val convert: Boolean = false,
    val allowFixedVolume: Boolean = false,
    val floatOutput: Boolean = false,
) {
    constructor(prefs: Preferences) : this(
        mode = prefs[DacModeKey].toEnum(if (prefs[UsbDacBitPerfectKey] == true) DacMode.USB_ANDROID else DacMode.OFF),
        convert = prefs[DacConvertKey] == true,
        allowFixedVolume = prefs[DacFixedVolumeKey] == true,
        floatOutput = prefs[UsbDacFloatOutputKey] == true,
    )
}

data class BitPerfectStatus(
    val active: Boolean = false,
    val driver: String? = null,
    val verified: Boolean = false,
    val dacLimited: Boolean = false,
    val sourceRateHz: Int = 0,
    val deviceName: String? = null,
    val sampleRateHz: Int = 0,
    val outputBits: Int = 0,
    val sourceBits: Int = 0,
    val exact: Boolean = false,
    val fallbackReason: String? = null,
) {
    internal val directUsb get() = active && driver == BitPerfectDriver.USB_DIRECT.label
    internal val hiRes get() = active && exact && !dacLimited && (sourceBits > 16 || sourceRateHz > 48_000)
}

// FLAC decoders can emit float for both CD and 24-bit tracks. Use the STREAMINFO block, not the container width.
internal fun Format.flacBits(): Int? {
    if (sampleMimeType != "audio/flac" && sampleMimeType != "audio/x-flac") return null
    val header = initializationData.firstOrNull() ?: return null
    if (header.size < 42 || String(header, 0, 4, Charsets.US_ASCII) != "fLaC" || (header[4].toInt() and 0x7f) != 0) return null
    return FlacStreamMetadata(header, 8).bitsPerSample.takeIf { it in 4..32 }
}

// Media3 delivers decoded audio/raw even for AAC and Opus. Check the original stream.
internal fun isLosslessSource(mime: String?): Boolean = when (mime) {
    "audio/raw", "audio/flac", "audio/x-flac", "audio/alac", "audio/wav", "audio/x-wav", "audio/ape", "audio/aiff" -> true
    else -> false
}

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
