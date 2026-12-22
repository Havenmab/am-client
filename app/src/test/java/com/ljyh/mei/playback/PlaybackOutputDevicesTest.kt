package com.ljyh.mei.playback

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackOutputDevicesTest {
    private val speaker = OutputDevice(1, "Phone", OutputKind.Speaker)
    private val buds = OutputDevice(2, "AirPods", OutputKind.AirPods)
    private val both = listOf(speaker, buds)

    @Test
    fun callAndVirtualPortsDoNotAppearInMusicPicker() {
        for (type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_TELEPHONY, AudioDeviceInfo.TYPE_REMOTE_SUBMIX, AudioDeviceInfo.TYPE_UNKNOWN)) {
            assertNull(mediaOutputKind(type, "AirPods"))
        }
    }

    @Test
    fun airPodsDetectionIsLimitedToBluetoothAndPreservesProductFamily() {
        assertEquals(OutputKind.Speaker, mediaOutputKind(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "AirPods"))
        assertEquals(OutputKind.AirPods, mediaOutputKind(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "小李的 AIRPODS 4"))
        assertEquals(OutputKind.AirPodsPro, mediaOutputKind(AudioDeviceInfo.TYPE_BLE_HEADSET, "AirPods Pro 2"))
        assertEquals(OutputKind.AirPodsMax, mediaOutputKind(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "AirPodsMax"))
        assertEquals(OutputKind.Bluetooth, mediaOutputKind(AudioDeviceInfo.TYPE_BLE_SPEAKER, "Room"))
        assertEquals(OutputKind.Usb, mediaOutputKind(AudioDeviceInfo.TYPE_USB_HEADSET, "DAC"))
        assertEquals(OutputKind.Headphones, mediaOutputKind(AudioDeviceInfo.TYPE_WIRED_HEADSET, "Headset"))
    }

    @Test
    fun actualRouteWinsWhilePlayingUntilTransferCompletes() {
        val waiting = outputChoices(both, playing = true, routed = 1, preferred = 2, system = 2, verifying = true)
        assertEquals(1, waiting.selected)
        assertEquals(2, waiting.pending)
        val switched = outputChoices(both, playing = true, routed = 2, preferred = 2, system = 1, verifying = true)
        assertEquals(2, switched.selected)
        assertNull(switched.pending)
        val externalChange = outputChoices(both, true, 1, 2, 1, verifying = false)
        assertEquals(1, externalChange.selected)
        assertNull(externalChange.pending)
        assertNull(outputChoices(both, true, null, 2, 1, true).selected)
    }

    @Test
    fun pauseUsesTheNextPlaybackPreferenceAndDisconnectClearsStaleRows() {
        assertEquals(2, outputChoices(both, false, null, 2, 1, true).selected)
        assertEquals(1, outputChoices(both, false, null, null, 1, false).selected)
        val unplugged = outputChoices(listOf(speaker), true, 1, 2, null, true)
        assertNull(unplugged.pending)
        assertEquals(1, unplugged.selected)
        assertNull(outputChoices(listOf(speaker), true, 2, null, 1, false).selected)
    }
}
