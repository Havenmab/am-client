package com.ljyh.mei.playback.automix

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import dev.amautomix.automix.model.LoudnessSample
import java.nio.FloatBuffer

/** Phrase / section boundaries of one song, in song-local seconds. */
data class AutoMixStructure(
    val phrases: List<Double>,
    val sections: List<Double>,
    val durationSeconds: Double,
    /**
     * InstrumentActivity scan of the song (vocals/drums/bass/others rows), when it ran. It rides
     * on the structure result because the controller forwards only this object into the planner
     * bridge; null when the instrument model was skipped (time budget) or failed.
     */
    val instrument: AutoMixInstrumentActivity? = null,
    /**
     * Coarse whole-song loudness curve at the BeatNet 50 fps grid (see [AutoMixLoudnessCurve]),
     * when the structure scan decoded the song. It rides on the structure result for the same
     * reason as [instrument]: the controller forwards only this object into the planner bridge,
     * where the bridge's loudness provider prefers it over the 32 s BeatNet window maps (the
     * outgoing loudness gate and trailing-loudness ratio then see candidates outside the window).
     * Null when the structure scan did not run or decoding failed; callers fall back to the
     * window map.
     */
    val loudness: List<LoudnessSample>? = null,
)

/**
 * Runs the MusicUnderstanding StructuralFeatures O-NNX model (converted from CoreML) on a song's
 * mel spectrogram and turns its boundary probabilities into phrase / section start times.
 *
 * The model takes [1, frames, 256, 1] dB mel frames (see [AutoMixMelFrontend]) and returns
 * phrases [1, frames], segments [1, frames], sections [1, frames], kind [1, 3, frames] and
 * pace [1, 41, frames]; only phrases and sections are consumed here.
 */
internal class AutoMixStructureAnalyzer(private val context: Context) {
    private var session: OrtSession? = null
    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()

    /** Model bytes stay on disk (assets) until the first analysis; 31 MB fp32. */
    private fun session(): OrtSession {
        session?.let { return it }
        val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(2)
        }
        return environment.createSession(bytes, options).also { session = it }
    }

    fun analyze(mel: FloatArray, frames: Int, bpm: Double): AutoMixStructure? {
        if (frames < MIN_FRAMES) return null
        val input = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(mel),
            longArrayOf(1, frames.toLong(), 256L, 1L),
        )
        val output = try {
            session().run(mapOf(INPUT_NAME to input))
        } finally {
            input.close()
        }
        return try {
            val phraseProbabilities = output.get(0).value as Array<FloatArray>
            val sectionProbabilities = output.get(2).value as Array<FloatArray>
            val frameSeconds = AutoMixMelFrontend.FRAME_SECONDS
            val barSeconds = 4.0 * 60.0 / if (bpm.isFinite() && bpm > 20.0) bpm else 120.0
            AutoMixStructure(
                phrases = AutoMixStructurePeaks.pick(
                    phraseProbabilities[0],
                    frameSeconds,
                    PHRASE_THRESHOLD,
                    maxOf(1.0, barSeconds),
                ),
                sections = AutoMixStructurePeaks.pick(
                    sectionProbabilities[0],
                    frameSeconds,
                    SECTION_THRESHOLD,
                    maxOf(4.0, 3.0 * barSeconds),
                ),
                durationSeconds = frames * frameSeconds,
            )
        } finally {
            output.close()
        }
    }

    fun close() {
        session?.close()
        session = null
    }

    private companion object {
        const val MODEL_ASSET = "automix/structural_features.onnx"
        const val INPUT_NAME = "MelSpectrogram"
        const val PHRASE_THRESHOLD = 0.33
        const val SECTION_THRESHOLD = 0.33
        const val MIN_FRAMES = 400
    }
}
