package com.ljyh.mei.playback.automix

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * Runs the MusicUnderstanding InstrumentActivity model (CoreML -> ONNX, 33 MB fp32) over a song's
 * 128-bin mel spectrogram and exposes its four per-frame activity rows (vocals, drums, bass,
 * others) as [AutoMixInstrumentActivity].
 *
 * Model contract (from InstrumentActivityModel.mlmodelc/metadata.json):
 *  - input MelSpectrogram [1, frames, 128, 1] dB, 24 kHz mono, window 2048, hop 1200 (0.05 s),
 *    128 mel filters over 27.5..12000 Hz, at most 6000 frames; use
 *    AutoMixMelFrontend.mel(audio, 128) for the frames;
 *  - outputs vocals, drums, bass, others, each [1, frames] (resolved by name, with the positional
 *    order as fallback);
 *  - targetKinds = vocals/drums/bass/others; the metadata has no post-processing block, so the
 *    thresholds in [AutoMixInstrumentActivityPost] are chosen from the preview measurements
 *    (see model-conversion notes).
 *
 * Asset: automix/instrument_activity.onnx, copied from model-conversion/out_InstrumentActivityModel.onnx.
 * Like structural_features.onnx (31 MB) it is stored in assets, so it adds 33 MB to the APK
 * (current debug APK ~126 MB); a dynamic int8 quantisation of the convolution weights would bring
 * it down to roughly 8 MB if that matters (not done here).
 */
internal class AutoMixInstrumentAnalyzer(private val context: Context) {
    private var session: OrtSession? = null
    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val outputIndices: IntArray by lazy { resolveOutputIndices() }

    /** Model bytes stay in assets until the first analysis; 33 MB fp32. */
    private fun session(): OrtSession {
        session?.let { return it }
        val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(2)
        }
        return environment.createSession(bytes, options).also { session = it }
    }

    /** Map the four output names (vocals, drums, bass, others) to their tensor positions. */
    private fun resolveOutputIndices(): IntArray {
        val names = session().outputNames.toList()
        val expected = listOf("vocals", "drums", "bass", "others")
        val indices = IntArray(EXPECTED_OUTPUTS.size) { names.indexOf(expected[it]) }
        return if (indices.all { it >= 0 } && indices.toSet().size == EXPECTED_OUTPUTS.size) {
            indices
        } else {
            intArrayOf(0, 1, 2, 3)
        }
    }

    /**
     * Runs the model on a [frames] x 128 mel spectrogram (row-major, as returned by
     * AutoMixMelFrontend.mel(audio, 128)) and returns the activity, or null for degenerate input.
     */
    fun analyze(mel: FloatArray, frames: Int): AutoMixInstrumentActivity? {
        if (frames < MIN_FRAMES || mel.size < frames * MEL_BINS) return null
        val input = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(mel),
            longArrayOf(1, frames.toLong(), MEL_BINS.toLong(), 1L),
        )
        val output = try {
            session().run(mapOf(INPUT_NAME to input))
        } finally {
            input.close()
        }
        return try {
            val indices = outputIndices
            val rows = Array(EXPECTED_OUTPUTS.size) { slot ->
                (output.get(indices[slot]).value as Array<FloatArray>)[0]
            }
            AutoMixInstrumentActivity.fromRows(rows[0], rows[1], rows[2], rows[3], frames)
        } finally {
            output.close()
        }
    }

    fun close() {
        session?.close()
        session = null
    }

    companion object {
        const val MODEL_ASSET: String = "automix/instrument_activity.onnx"
        const val INPUT_NAME: String = "MelSpectrogram"

        /** The model's mel filter count; note StructuralFeatures uses 256. */
        const val MEL_BINS: Int = 128

        /** Below half a second the frame count is too small for the conv receptive field. */
        const val MIN_FRAMES: Int = 10

        val EXPECTED_OUTPUTS: List<String> = listOf("vocals", "drums", "bass", "others")
    }
}
