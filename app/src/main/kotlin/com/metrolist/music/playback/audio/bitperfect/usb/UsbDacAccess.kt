package com.metrolist.music.playback.audio.bitperfect.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

internal enum class UsbAccess { DISCONNECTED, REQUESTING, DENIED, GRANTED }

internal fun nextAccess(old: UsbAccess, changed: Boolean, granted: Boolean, result: Boolean, retry: Boolean) = when {
    granted -> UsbAccess.GRANTED
    changed -> UsbAccess.REQUESTING
    result || old == UsbAccess.GRANTED -> UsbAccess.DENIED
    retry && old == UsbAccess.DENIED -> UsbAccess.REQUESTING
    else -> old
}

internal fun UsbDevice.isPlaybackDac(): Boolean = (0 until interfaceCount).any { index ->
    val port = getInterface(index)
    port.interfaceClass == UsbConstants.USB_CLASS_AUDIO && port.interfaceSubclass == 2 &&
        (0 until port.endpointCount).any {
            val endpoint = port.getEndpoint(it)
            endpoint.direction == UsbConstants.USB_DIR_OUT && endpoint.type == UsbConstants.USB_ENDPOINT_XFER_ISOC
        }
}

/** Keep following the USB device even while Android has relinquished its audio route. */
internal class UsbDacAccess(private val context: Context, private val onChange: () -> Unit) : BroadcastReceiver() {
    val manager = context.getSystemService(UsbManager::class.java)
    private val action = "${context.packageName}.USB_DAC_PERMISSION"
    private val _access = MutableStateFlow(UsbAccess.DISCONNECTED)
    val access = _access.asStateFlow()
    private var enabled = false
    @Volatile var device: UsbDevice? = null
        private set

    fun watch(direct: Boolean) {
        if (enabled == direct) return
        enabled = direct
        if (direct) {
            ContextCompat.registerReceiver(context, this, IntentFilter(action).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            refresh()
        } else {
            context.unregisterReceiver(this)
            device = null
            _access.value = UsbAccess.DISCONNECTED
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!enabled) return
        val result = intent.action == action
        if (result && intent.getIntExtra(DEVICE_ID, -1) != device?.deviceId) return
        refresh(result = result)
    }

    fun refresh(retry: Boolean = false, result: Boolean = false) {
        if (!enabled || manager == null) return
        val before = device
        val old = access.value
        val attached = runCatching { manager.deviceList.values }.getOrElse {
            Timber.w(it, "Cannot enumerate USB devices")
            return
        }
        val dac = attached.firstOrNull { it.deviceId == before?.deviceId && it.isPlaybackDac() }
            ?: attached.filter { it.isPlaybackDac() }.minByOrNull { it.deviceId }
        val changed = before?.deviceId != dac?.deviceId
        device = dac
        val next = if (dac == null) UsbAccess.DISCONNECTED else nextAccess(
            old, changed, runCatching { manager.hasPermission(dac) }.getOrDefault(false), result, retry,
        )
        _access.value = if (dac != null && next == UsbAccess.REQUESTING && (changed || old != next)) {
            try {
                // No mutable fill-in extras: the OS permission check above is authoritative.
                val callback = Intent(action).setPackage(context.packageName).putExtra(DEVICE_ID, dac.deviceId)
                manager.requestPermission(dac, PendingIntent.getBroadcast(
                    context, dac.deviceId, callback, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ))
                UsbAccess.REQUESTING
            } catch (error: RuntimeException) {
                Timber.w(error, "USB permission request failed")
                UsbAccess.DENIED
            }
        } else next
        if (changed || old != access.value) onChange()
    }

    private companion object { const val DEVICE_ID = "dac_id" }
}
