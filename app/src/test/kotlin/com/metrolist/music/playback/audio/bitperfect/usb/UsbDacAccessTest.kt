package com.metrolist.music.playback.audio.bitperfect.usb

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowUsbManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, shadows = [UsbDacAccessTest.Host::class])
class UsbDacAccessTest {
    @Implements(UsbManager::class)
    class Host : ShadowUsbManager() {
        val requests = mutableListOf<PendingIntent>()

        @Implementation
        fun requestPermission(device: UsbDevice, callback: PendingIntent) {
            check(device.isPlaybackDac())
            requests.add(callback)
        }
    }

    @Test
    fun `attach requests once, denial waits for retry, grant and detach change route`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val access = UsbDacAccess(app) {}
        val host = Shadow.extract<Host>(requireNotNull(access.manager))
        val device = audioDevice(1)
        host.addOrUpdateUsbDevice(audioDevice(129), false)
        access.watch(true)
        try {
            assertEquals(UsbAccess.DISCONNECTED, access.access.value)
            host.addOrUpdateUsbDevice(device, false)
            access.onReceive(app, Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED))
            access.refresh()
            assertEquals(UsbAccess.REQUESTING, access.access.value)
            host.requests.single().send()
            shadowOf(Looper.getMainLooper()).idle()
            access.refresh()
            assertEquals(UsbAccess.DENIED, access.access.value)
            assertEquals(1, host.requests.size)
            access.refresh(retry = true)
            assertEquals(2, host.requests.size)
            host.addOrUpdateUsbDevice(device, true)
            host.requests.last().send()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UsbAccess.GRANTED, access.access.value)
            host.removeUsbDevice(device)
            access.onReceive(app, Intent(UsbManager.ACTION_USB_DEVICE_DETACHED))
            assertEquals(UsbAccess.DISCONNECTED, access.access.value)
        } finally {
            access.watch(false)
        }
    }

    // API 28 USB objects have hidden constructors. Use their Parcelable layout.
    private fun audioDevice(address: Int): UsbDevice {
        val endpoint = fromParcel(UsbEndpoint.CREATOR) {
            listOf(address, 1, 192, 1).forEach(::writeInt)
        }
        val port = fromParcel(UsbInterface.CREATOR) {
            writeInt(1)
            writeInt(1)
            writeString("Audio")
            listOf(1, 2, 0).forEach(::writeInt)
            writeParcelableArray(arrayOf(endpoint), 0)
        }
        val config = fromParcel(UsbConfiguration.CREATOR) {
            writeInt(1)
            writeString("USB")
            writeInt(128)
            writeInt(50)
            writeParcelableArray(arrayOf(port), 0)
        }
        return fromParcel(UsbDevice.CREATOR) {
            writeString("/dev/bus/usb/001/$address")
            listOf(1, 2, 0, 0, 0).forEach(::writeInt)
            listOf("Test", "Audio", "1.0", "serial").forEach(::writeString)
            writeParcelableArray(arrayOf(config), 0)
        }
    }

    private fun <T> fromParcel(creator: Parcelable.Creator<T>, write: Parcel.() -> Unit): T {
        val data = Parcel.obtain()
        return try {
            data.write()
            data.setDataPosition(0)
            creator.createFromParcel(data)
        } finally {
            data.recycle()
        }
    }
}
