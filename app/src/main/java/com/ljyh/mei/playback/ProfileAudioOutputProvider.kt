package com.ljyh.mei.playback

import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import com.ljyh.mei.constants.AudioOutputMode
import kotlin.math.abs

@UnstableApi
internal class ProfileAudioOutputProvider(
    val mode: AudioOutputMode,
    delegate: AudioOutputProvider,
    private val onTrackCreated: (AudioTrack) -> Unit = {},
) : ForwardingAudioOutputProvider(delegate) {
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val output = super.getAudioOutput(config)
        if (output is AudioTrackAudioOutput) onTrackCreated(output.audioTrack)
        return if (output is AudioTrackAudioOutput && !config.isOffload && !config.isTunneling &&
            Util.isEncodingLinearPcm(config.encoding)
        ) BluetoothAudioOutput(output) else output
    }
}

@UnstableApi
private class BluetoothAudioOutput(output: AudioTrackAudioOutput) : ForwardingAudioOutput(output) {
    private val track = output.audioTrack
    private val rate = track.sampleRate
    private val timestamp = AudioTimestamp()
    private var playing = false
    private var route: AudioDeviceInfo? = null
    private var sync: BluetoothPositionSync? = null
    private val routingListener = AudioRouting.OnRoutingChangedListener {
        if (playing) checkRoute()
    }

    init {
        track.addOnRoutingChangedListener(routingListener, Util.createHandlerForCurrentLooper())
    }

    private fun checkRoute() {
        val current = track.routedDevice ?: return
        if (route?.id == current.id) return
        val wasBluetooth = route?.isBluetooth == true
        route = current
        sync = if ((current.isBluetooth || wasBluetooth) && playbackParameters.speed == 1f) {
            BluetoothPositionSync()
        } else null
    }

    private val AudioDeviceInfo.isBluetooth: Boolean
        get() = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_HEARING_AID -> true
            else -> false
        }

    override fun getPositionUs(): Long {
        val positionUs = super.getPositionUs()
        val clock = sync ?: return positionUs
        val nowUs = System.nanoTime() / 1_000
        if (nowUs >= clock.nextSampleUs) {
            val headUs = (track.playbackHeadPosition.toLong() and 0xffffffffL) * 1_000_000 / rate
            val frameUs = if (track.getTimestamp(timestamp)) timestamp.framePosition * 1_000_000 / rate else -1L
            clock.sample(nowUs, positionUs, headUs, frameUs, timestamp.nanoTime / 1_000)
            if (clock.finished) {
                sync = null
                return positionUs
            }
        }
        return clock.positionUs(nowUs, positionUs)
    }

    override fun play() {
        super.play()
        playing = true
        checkRoute()
    }

    override fun pause() {
        stopTracking()
        super.pause()
    }

    override fun stop() {
        stopTracking()
        super.stop()
    }

    override fun flush() {
        stopTracking()
        super.flush()
    }

    private fun stopTracking() {
        playing = false
        route = null
        sync = null
    }

    override fun setPlaybackParameters(playbackParams: PlaybackParameters) {
        super.setPlaybackParameters(playbackParams)
        if (playbackParams.speed != 1f) sync = null
    }

    override fun release() {
        stopTracking()
        track.removeOnRoutingChangedListener(routingListener)
        super.release()
    }
}

internal class BluetoothPositionSync {
    var nextSampleUs = 0L
        private set
    var finished = false
        private set
    private var startedUs = -1L
    private var lastAdvanceUs = -1L
    private var lastFrameUs = -1L
    private var lastTimestampUs = -1L
    private var offsetUs = 0L
    private var limitUs = 0L
    private var alignedSamples = 0

    fun sample(nowUs: Long, playerUs: Long, headUs: Long, frameUs: Long, timestampUs: Long) {
        if (startedUs < 0) startedUs = nowUs
        val projectedUs = frameUs + (nowUs - timestampUs)
        val plausibleFrame = frameUs >= 0 && headUs - frameUs in -100_000L..2_000_000L
        val valid = plausibleFrame && timestampUs >= startedUs - 100_000 && abs(nowUs - timestampUs) <= 500_000 &&
            projectedUs <= headUs + 50_000
        val advancing = valid && lastFrameUs >= 0 && frameUs > lastFrameUs && timestampUs > lastTimestampUs &&
            abs((frameUs - lastFrameUs) - (timestampUs - lastTimestampUs)) <= 20_000
        lastFrameUs = if (valid) frameUs else -1L
        lastTimestampUs = timestampUs
        if (advancing) {
            offsetUs = frameUs - timestampUs
            lastAdvanceUs = nowUs
            limitUs = headUs + 50_000
        } else {
            limitUs = if (valid) minOf(headUs, frameUs) else headUs
        }
        alignedSamples = if (advancing && abs(playerUs - projectedUs) <= 20_000) alignedSamples + 1 else 0
        nextSampleUs = nowUs + if (advancing) (headUs - projectedUs).coerceIn(50_000, 200_000) else 50_000
        finished = alignedSamples >= 3 || nowUs - startedUs >= 15_000_000 ||
            nowUs - maxOf(startedUs, lastAdvanceUs) >= 2_000_000 || abs(headUs - playerUs) > 5_000_000
    }

    fun positionUs(nowUs: Long, playerUs: Long): Long =
        if (lastAdvanceUs < 0) minOf(playerUs, limitUs)
        else (nowUs + offsetUs).coerceIn(0L, limitUs)
}
