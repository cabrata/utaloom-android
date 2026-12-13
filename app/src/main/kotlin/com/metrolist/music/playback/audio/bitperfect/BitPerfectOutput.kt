package com.metrolist.music.playback.audio.bitperfect

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.metrolist.music.playback.audio.bitperfect.usb.UsbAccess
import com.metrolist.music.playback.audio.bitperfect.usb.UsbDacAccess
import com.metrolist.music.playback.audio.bitperfect.usb.UsbDirectTransport
import com.metrolist.music.playback.audio.bitperfect.usb.UsbVolume
import com.metrolist.music.playback.audio.bitperfect.usb.UsbVolumeIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

/** One DAC owner shared by the service's primary and crossfade renderers. */
internal class BitPerfectOutput(
    context: Context,
    scope: CoroutineScope,
    private val routeChanged: (disconnected: Boolean) -> Unit,
) {
    private val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
    val usb = UsbDacAccess(context) { updateRoute() }
    private val volumePrefs = context.getSharedPreferences("usb_dac_levels", Context.MODE_PRIVATE)
    private val levels = Channel<Pair<UsbDirectTransport, Double>>(Channel.CONFLATED)
    private val _volume = MutableStateFlow<UsbVolume.Snapshot?>(null)
    val volume = _volume.asStateFlow()
    private val _status = MutableStateFlow(BitPerfectStatus())
    val status = _status.asStateFlow()
    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    @Volatile var settings = DacSettings()
        private set
    @Volatile private var preferred: AudioDeviceInfo? = null
    @Volatile private var direct: UsbDirectTransport? = null
    @Volatile private var owner: BitPerfectAudioSink? = null
    @Volatile private var handbackUntil = 0L
    private var routeId: Int? = null
    private var configuring = false

    init {
        scope.launch(Dispatchers.IO) {
            for ((transport, db) in levels) {
                if (transport !== direct) continue
                runCatching { transport.setVolume(db) }
                    .onSuccess { snapshot ->
                        if (transport === direct) {
                            _volume.value = snapshot
                            transport.usbVolumeKey?.let { volumePrefs.edit().putFloat(it, snapshot.currentDb.toFloat()).apply() }
                        }
                    }
                    .onFailure { Timber.w(it, "DAC rejected volume change") }
            }
        }
    }

    fun setLevel(fraction: Float) {
        val range = volume.value ?: return
        setVolume(range.minDb + fraction.coerceIn(0f, 1f) * (range.maxDb - range.minDb))
    }

    fun setVolume(db: Double) {
        val snapshot = volume.value ?: return
        if (db.isFinite()) direct?.let { levels.trySend(it to db.coerceIn(snapshot.minDb, snapshot.maxDb)) }
    }

    fun configure(value: DacSettings) {
        if (settings == value) return
        val rebuild = settings.floatOutput != value.floatOutput || ready.value
        settings = value
        configuring = true
        try {
            usb.watch(value.mode == DacMode.USB_DIRECT)
        } finally {
            configuring = false
        }
        updateRoute(force = rebuild)
    }

    fun select(device: AudioDeviceInfo?) {
        preferred = device
        updateRoute()
    }

    fun updateRoute(force: Boolean = false) {
        if (configuring) return
        val mode = settings.mode
        val target = preferred
        val id = if (Build.VERSION.SDK_INT < mode.minimumSdk) null else when (mode) {
            DacMode.OFF -> null
            DacMode.USB_DIRECT -> usb.device?.deviceId?.takeIf {
                usb.access.value == UsbAccess.GRANTED && (target == null || isUsbAudioDevice(target))
            }
            DacMode.USB_ANDROID -> if (Build.VERSION.SDK_INT >= 34) UsbBitPerfectTransport.findUsbDevice(audio, target)?.id else null
            DacMode.DAP_EXCLUSIVE -> audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                (target == null || target.id == it.id) &&
                    (it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET)
            }?.id
        }
        if (!force && routeId == id) return
        if (mode == DacMode.USB_DIRECT && usb.device?.deviceId != routeId) direct?.markDetached()
        val disconnected = !force && routeId != null && id == null && target == null
        routeId = id
        _ready.value = id != null
        _status.value = BitPerfectStatus()
        routeChanged(disconnected)
    }

    fun canOpen(requester: BitPerfectAudioSink): Boolean = ready.value && (owner == null || owner === requester)

    @Synchronized
    fun open(rate: Int, channels: Int, bits: Int, requester: BitPerfectAudioSink): BitPerfectTransport {
        if (!canOpen(requester)) throw BitPerfectTransportException("busy")
        val config = settings
        val transport = try {
            when (config.mode) {
                DacMode.USB_DIRECT -> {
                    val device = usb.device ?: throw BitPerfectTransportException("no_usb")
                    val manager = usb.manager ?: throw BitPerfectTransportException("no_usb")
                    if (!manager.hasPermission(device)) throw BitPerfectTransportException("permission_denied")
                    val key = UsbVolumeIdentity.stableKey(runCatching { device.serialNumber }.getOrNull())
                    val previous = key?.let { volumePrefs.getFloat(it, Float.NaN).takeIf(Float::isFinite)?.toDouble() }
                    UsbDirectTransport.open(manager, device, rate, channels, bits, config.convert, config.allowFixedVolume, previous)
                }
                DacMode.USB_ANDROID -> {
                    if (Build.VERSION.SDK_INT < 34) throw BitPerfectTransportException("android_version")
                    UsbBitPerfectTransport.open(audio, preferred, rate, channels, bits, config.convert)
                }
                DacMode.DAP_EXCLUSIVE -> ExclusiveTransport.open(audio, rate, channels, bits, config.convert)
                DacMode.OFF -> throw BitPerfectTransportException("off")
            }
        } catch (error: RuntimeException) {
            throw BitPerfectTransportException("unsupported", error)
        } catch (error: LinkageError) {
            throw BitPerfectTransportException("driver_unavailable", error)
        }
        owner = requester
        direct = transport as? UsbDirectTransport
        _volume.value = direct?.volume
        return transport
    }

    @Synchronized
    fun release(requester: BitPerfectAudioSink) {
        if (owner !== requester) return
        if (direct != null) handbackUntil = SystemClock.elapsedRealtime() + 3000
        direct = null
        _volume.value = null
        owner = null
        if (status.value.active) _status.value = BitPerfectStatus()
    }

    fun normalOutputPending(): Boolean {
        if (SystemClock.elapsedRealtime() >= handbackUntil) return false
        if (audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none(::isUsbAudioDevice)) return true
        handbackUntil = 0L
        return false
    }

    fun markFailed(reason: String) {
        if (settings.mode == DacMode.USB_DIRECT) handbackUntil = SystemClock.elapsedRealtime() + 3000
        _status.value = BitPerfectStatus(fallbackReason = reason)
    }

    fun publish(value: BitPerfectStatus) { _status.value = value }

    fun clearFailure() {
        if (status.value.fallbackReason != null) _status.value = BitPerfectStatus()
    }
}
