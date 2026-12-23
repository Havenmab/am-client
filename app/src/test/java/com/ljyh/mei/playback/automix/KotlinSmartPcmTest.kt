package com.ljyh.mei.playback.automix

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class KotlinSmartPcmTest {
    @Test
    fun style33RendersActiveWindowAndDrainsTheTail() {
        val rate = 8000
        val engine = KotlinSmartPcm(33, rate, 0.0, 0.5, 1.0, 2.0)
        assertEquals(4000L, engine.startFrame())
        // 6 s high decay + 0.5 s safety margin.
        assertEquals(4000L + 52_000L, engine.tailEndFrame())
        assertFalse(engine.tailFinished())

        val frames = 4000
        val bytes = frames * 2 * 2
        val active = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        for (index in 0 until frames) {
            val sample = (0.25 * sin(2.0 * PI * 220.0 * index / rate)).toFloat()
            active.putShort((sample * 32767).toInt().toShort())
            active.putShort((sample * 32767).toInt().toShort())
        }
        active.position(0)
        assertTrue(engine.process(active, frames, 2, 0))
        active.position(0)
        var activePeak = 0
        repeat(frames) {
            activePeak = maxOf(activePeak, kotlin.math.abs(active.getShort().toInt()))
            active.getShort()
        }
        assertTrue(activePeak > 0, "active window must not be silent")

        // Drain the 6.5 s tail with zero excitation. The reverb state must emit non-zero audio.
        val tail = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        var tailPeak = 0
        var position = frames.toLong()
        while (position < engine.tailEndFrame()) {
            val count = minOf(frames, (engine.tailEndFrame() - position).toInt())
            tail.clear()
            for (index in 0 until count * 2) tail.putShort(0)
            tail.position(0)
            assertTrue(engine.process(tail, count, 2, position))
            tail.position(0)
            repeat(count) {
                tailPeak = maxOf(tailPeak, kotlin.math.abs(tail.getShort().toInt()))
                tail.getShort()
            }
            position += count
        }
        assertTrue(tailPeak > 0, "reverb tail must contain audio")
        assertTrue(engine.tailFinished())
        assertEquals(engine.tailEndFrame(), engine.processedThroughFrame())
    }

    @Test
    fun stylesWithoutOutgoingReverbAreDry() {
        val engine = KotlinSmartPcm(3, 8000, 0.0, 0.5, 1.0, 2.0)
        val frames = 128
        val buffer = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        for (index in 0 until frames * 2) buffer.putShort((index * 31).toShort())
        buffer.position(0)
        assertTrue(engine.process(buffer, frames, 2, 0))
        buffer.position(0)
        for (index in 0 until frames * 2) {
            assertEquals((index * 31).toShort().toInt(), buffer.getShort().toInt())
        }
    }
}
