package com.ljyh.mei.sing

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import timber.log.Timber

/**
 * Band-SCNet 的 ONNX 会话：一块频谱输入 + 28 个循环状态进，一块频谱输出 + 28 个新状态出。
 *
 * 状态属于模型本身（SCNet 类结构），必须跨块传递；[reset] 把它们清零，seek/切歌/flush 时调用，
 * 否则上一段音频会以残响的形式漏进来。
 *
 * 输入/输出按**位置**绑定：主张量是第一个，其余 28 个按名字末尾的数字排序——不能靠字典序，
 * 否则 input_10 会排在 input_2 前面。
 */
internal class BandscnetModel(
    modelFile: File,
    threads: Int = DEFAULT_THREADS,
) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        modelFile.absolutePath,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        },
    )

    private val mainInputName: String
    private val mainOutputName: String
    private val stateInputNames: List<String>
    private val stateOutputNames: List<String>

    private val inputBuffer: FloatBuffer = directBuffer(BandscnetDsp.INPUT_SIZE)
    private val mainInputTensor: OnnxTensor

    /** 两组状态缓冲轮转：本块读 A 写 B，下一块读 B 写 A，热路径不分配。 */
    private val stateBuffersA: Array<FloatBuffer>
    private val stateBuffersB: Array<FloatBuffer>
    private val stateTensorsA: Array<OnnxTensor>
    private val stateTensorsB: Array<OnnxTensor>
    private var useA = true

    init {
        val inputs = session.inputNames.toList()
        val outputs = session.outputNames.toList()
        require(inputs.size == STATE_COUNT + 1 && outputs.size == STATE_COUNT + 1) {
            "Band-SCNet expects 29 inputs/outputs, got ${inputs.size}/${outputs.size}"
        }
        mainInputName = inputs.first()
        mainOutputName = outputs.first()
        stateInputNames = sortedStates(inputs.drop(1))
        stateOutputNames = sortedStates(outputs.drop(1))

        val mainShape = shapeOf(session.inputInfo[mainInputName])
        require(mainShape.product() == BandscnetDsp.INPUT_SIZE.toLong()) {
            "Main input ${mainInputName} has shape ${mainShape.joinToString(",")}, " +
                "expected ${BandscnetDsp.INPUT_SIZE} values"
        }
        val mainOutShape = shapeOf(session.outputInfo[mainOutputName])
        require(mainOutShape.product() == BandscnetDsp.OUTPUT_SIZE.toLong()) {
            "Main output ${mainOutputName} has shape ${mainOutShape.joinToString(",")}, " +
                "expected ${BandscnetDsp.OUTPUT_SIZE} values"
        }

        val stateShapes = stateInputNames.map { name ->
            shapeOf(session.inputInfo[name]).also { shape ->
                require(shape.product() > 0L) { "State ${name} is empty" }
            }
        }
        stateBuffersA = stateShapes.map { directBuffer(it.product().toInt()) }.toTypedArray()
        stateBuffersB = stateShapes.map { directBuffer(it.product().toInt()) }.toTypedArray()
        stateTensorsA = stateBuffersA.mapIndexed { index, buffer ->
            OnnxTensor.createTensor(env, buffer, stateShapes[index])
        }.toTypedArray()
        stateTensorsB = stateBuffersB.mapIndexed { index, buffer ->
            OnnxTensor.createTensor(env, buffer, stateShapes[index])
        }.toTypedArray()
        mainInputTensor = OnnxTensor.createTensor(env, inputBuffer, mainShape)

        Timber.tag(TAG).d(
            "Band-SCNet session ready: %s -> %s, %d states, %d state floats",
            mainShape.joinToString(","),
            mainOutShape.joinToString(","),
            STATE_COUNT,
            stateShapes.sumOf { it.product() },
        )
    }

    /** 一块频谱 → 一块人声/伴奏频谱。数组长度分别是 [BandscnetDsp.INPUT_SIZE] 与 [BandscnetDsp.OUTPUT_SIZE]。 */
    fun process(spectralIn: FloatArray, spectralOut: FloatArray) {
        require(spectralIn.size >= BandscnetDsp.INPUT_SIZE) { "Input tensor too small" }
        require(spectralOut.size >= BandscnetDsp.OUTPUT_SIZE) { "Output tensor too small" }
        inputBuffer.clear()
        inputBuffer.put(spectralIn, 0, BandscnetDsp.INPUT_SIZE)
        inputBuffer.rewind()

        val stateTensors = if (useA) stateTensorsA else stateTensorsB
        val nextBuffers = if (useA) stateBuffersB else stateBuffersA
        val feeds = HashMap<String, OnnxTensor>(STATE_COUNT + 1)
        feeds[mainInputName] = mainInputTensor
        stateInputNames.forEachIndexed { index, name -> feeds[name] = stateTensors[index] }

        session.run(feeds).use { result ->
            val mainValue = result.get(mainOutputName).orElseThrow {
                IllegalStateException("Band-SCNet output ${mainOutputName} missing")
            } as OnnxTensor
            mainValue.floatBuffer.get(spectralOut, 0, BandscnetDsp.OUTPUT_SIZE)
            stateOutputNames.forEachIndexed { index, name ->
                val value = result.get(name).orElseThrow {
                    IllegalStateException("Band-SCNet state output ${name} missing")
                } as OnnxTensor
                val target = nextBuffers[index]
                target.clear()
                target.put(value.floatBuffer)
                target.rewind()
            }
        }
        useA = !useA
    }

    /** 清零所有循环状态：seek、换歌、flush 都要调用。 */
    fun reset() {
        (stateBuffersA + stateBuffersB).forEach { buffer ->
            buffer.clear()
            repeat(buffer.capacity()) { buffer.put(0f) }
            buffer.rewind()
        }
    }

    override fun close() {
        stateTensorsA.forEach { it.close() }
        stateTensorsB.forEach { it.close() }
        mainInputTensor.close()
        session.close()
    }

    private fun sortedStates(names: List<String>): List<String> = names.sortedBy { name ->
        name.substringAfterLast('_').toIntOrNull() ?: Int.MAX_VALUE
    }

    private fun shapeOf(info: NodeInfo?): LongArray =
        (info?.info as? TensorInfo)?.shape ?: throw IllegalStateException("Missing tensor info")

    private fun LongArray.product(): Long = fold(1L) { acc, value -> acc * value }

    private fun directBuffer(floats: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floats * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    private companion object {
        const val TAG = "BandscnetModel"
        const val STATE_COUNT = 28
        const val DEFAULT_THREADS = 2
    }
}
