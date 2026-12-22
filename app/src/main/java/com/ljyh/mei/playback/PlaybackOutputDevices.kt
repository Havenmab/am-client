package com.ljyh.mei.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.R
import com.ljyh.mei.constants.AudioOutputMode
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

internal enum class OutputKind {
    Speaker, Bluetooth, AirPods, AirPodsPro, AirPodsMax, Headphones, Usb, Display,
}

internal fun mediaOutputKind(type: Int, name: String): OutputKind? = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> OutputKind.Speaker
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_HEARING_AID -> {
        val model = name.lowercase().replace(" ", "")
        when {
            "airpodsmax" in model -> OutputKind.AirPodsMax
            "airpodspro" in model -> OutputKind.AirPodsPro
            "airpods" in model -> OutputKind.AirPods
            else -> OutputKind.Bluetooth
        }
    }
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> OutputKind.Headphones
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_USB_HEADSET -> OutputKind.Usb
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
    AudioDeviceInfo.TYPE_HDMI_EARC -> OutputKind.Display
    else -> null
}

internal data class OutputDevice(val id: Int, val name: String, val kind: OutputKind)
internal data class OutputChoices(val devices: List<OutputDevice>, val selected: Int?, val pending: Int?)

internal fun outputChoices(
    devices: List<OutputDevice>,
    playing: Boolean,
    routed: Int?,
    preferred: Int?,
    system: Int?,
    verifying: Boolean,
): OutputChoices {
    val selected = if (playing) routed else preferred ?: routed ?: system ?: devices.singleOrNull()?.id
    return OutputChoices(
        devices, selected?.takeIf { id -> devices.any { it.id == id } },
        preferred?.takeIf { id -> verifying && playing && id != routed && devices.any { it.id == id } },
    )
}

/** The player owns the preference, so a route survives panel dismissal and AutoMix handoffs. */
@UnstableApi
internal class PlaybackOutputDevices(
    private val context: Context,
    private val player: StableDeckPlayer,
    private val scope: CoroutineScope,
    private val outputMode: () -> AudioOutputMode,
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val tracks = AtomicReferenceArray<WeakReference<AudioTrack>>(player.deckPlayers.size)
    private var devices = emptyList<OutputDevice>()
    private var preferred: Int? = null
    private var verification: Job? = null
    private var verifying = false
    private val playbackListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) verifyWhenPlaying() else verification?.cancel()
        }
    }
    private var released = false
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    init {
        player.addListener(playbackListener)
        manager.registerAudioDeviceCallback(callback, Handler(context.mainLooper))
        refresh()
    }

    // Called by the playback threads. Never retain a released platform track.
    fun trackCreated(slot: Int, track: AudioTrack) {
        tracks.set(slot, WeakReference(track))
    }

    private fun outputs() = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

    private fun refresh() {
        if (released) return
        devices = outputs().mapNotNull { info ->
            val name = info.productName.toString().trim()
            val kind = mediaOutputKind(info.type, name) ?: return@mapNotNull null
            OutputDevice(info.id, name, kind)
        }.distinctBy { it.id }.sortedBy { it.kind != OutputKind.Speaker }
        if (preferred != null && devices.none { it.id == preferred }) clearPreference()
    }

    private fun routedId(): Int? = runCatching {
        tracks.get(player.activeDeckSlot)?.get()?.routedDevice?.id
    }.getOrNull()

    private fun systemRoute(): Int? = if (Build.VERSION.SDK_INT >= 33) runCatching {
        manager.getAudioDevicesForAttributes(AudioAttributes.DEFAULT.platformAudioAttributes).firstOrNull()?.id
    }.getOrNull() else null

    // Only sample the active deck while visible. A platform route can change without a hotplug event.
    val choices = flow {
        refresh()
        while (!released) {
            val playing = player.isPlaying
            val routed = routedId()
            val system = if (playing || preferred != null || routed != null) null else systemRoute()
            emit(outputChoices(devices, playing, routed, preferred, system, verifying))
            delay(250)
        }
    }.distinctUntilChanged()

    fun select(id: Int) {
        if (released) return
        if (outputMode() != AudioOutputMode.AudioTrack) {
            Toast.makeText(context, R.string.player_output_engine, Toast.LENGTH_LONG).show()
            return
        }
        val target = outputs().firstOrNull { it.id == id && mediaOutputKind(it.type, it.productName.toString()) != null }
        if (target == null) {
            refresh()
            failed()
            return
        }
        preferred = id
        verifying = true
        if (runCatching { player.deckPlayers.forEach { it.setPreferredAudioDevice(target) } }.isFailure) {
            clearPreference()
            failed()
            return
        }
        verifyWhenPlaying()
    }

    // A paused track has no physical route. Start the timeout only once audio is playing.
    private fun verifyWhenPlaying() {
        verification?.cancel()
        val id = preferred ?: return
        if (!verifying || !player.isPlaying) return
        verification = scope.launch {
            repeat(20) {
                delay(150)
                if (routedId() == id) {
                    verifying = false
                    return@launch
                }
            }
            clearPreference()
            failed()
        }
    }

    private fun failed() = Toast.makeText(context, R.string.player_output_failed, Toast.LENGTH_SHORT).show()

    fun clearPreference() {
        verification?.cancel()
        if (preferred == null) return
        preferred = null
        verifying = false
        player.deckPlayers.forEach { it.setPreferredAudioDevice(null) }
    }

    fun release() {
        released = true
        verification?.cancel()
        player.removeListener(playbackListener)
        manager.unregisterAudioDeviceCallback(callback)
    }
}
