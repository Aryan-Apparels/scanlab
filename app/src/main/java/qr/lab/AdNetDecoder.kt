package qr.lab

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.DigestInputStream
import java.security.MessageDigest

// Keep native pixels for tiny codes while bounding EG-Restormer's activation footprint.
private const val SIZE = 160
private const val PIXELS = SIZE * SIZE
private const val SHARP_THRESHOLD = 100.0
private val MODEL_SHAPE = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())

internal class AdNetDecoder(context: Context) : LabDecoder {
    private val appContext = context.applicationContext
    private val environment = OrtEnvironment.getEnvironment()
    private val zbar = ZbarDecoder()

    override fun decode(frame: LabFrame): String? {
        require(frame.width >= SIZE && frame.height >= SIZE) {
            "ADNet requires a camera frame at least ${SIZE}×$SIZE pixels."
        }
        val luma = frame.luma()
        val left = (frame.width - SIZE) / 2
        val top = (frame.height - SIZE) / 2
        val crop = ByteArray(PIXELS)
        repeat(SIZE) { row ->
            val offset = (top + row) * frame.width + left
            luma.copyInto(crop, row * SIZE, offset, offset + SIZE)
        }
        val tryLight = laplacianVariance(crop) > SHARP_THRESHOLD
        val input = tensorBuffer()
        for (i in crop.indices) {
            val normalized = (crop[i].toInt() and 0xff) / 255f
            input.put(i, normalized)
            input.put(i + PIXELS, normalized)
            input.put(i + 2 * PIXELS, normalized)
        }
        val output = tensorBuffer()
        OnnxTensor.createTensor(environment, input, MODEL_SHAPE).use { inputTensor ->
            OnnxTensor.createTensor(environment, output, MODEL_SHAPE).use { outputTensor ->
                val inputs = mapOf("input" to inputTensor)
                val outputs = mapOf("restored" to outputTensor)
                if (tryLight) restore(Branch.LIGHT, inputs, outputs, output, crop)?.let { return it }
                return restore(Branch.HEAVY, inputs, outputs, output, crop)
            }
        }
    }

    private fun restore(
        branch: Branch,
        inputs: Map<String, OnnxTensor>,
        outputs: Map<String, OnnxTensor>,
        output: FloatBuffer,
        crop: ByteArray,
    ): String? {
        val model = modelFile(branch)
        // A tap runs one session at a time. Release native allocations before fallback.
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(false)
            options.addConfigEntry("session.disable_prepacking", "1")
            environment.createSession(model.absolutePath, options).use { session ->
                session.run(inputs, outputs).use { /* Output is pinned in the caller's direct buffer. */ }
            }
        }
        // pyzbar's NumPy input path uses the first channel, not an RGB-to-luma mix.
        for (i in crop.indices) {
            val scaled = output[i].coerceIn(0f, 1f) * 255f
            crop[i] = Math.rint(scaled.toDouble()).toInt().toByte()
        }
        return zbar.decodeLuma(crop, SIZE, SIZE)
    }

    private fun modelFile(branch: Branch): File {
        // These are APK assets exported from ADNet's published checkpoints, not user-supplied models.
        // ONNX Runtime takes a path so the ~101 MiB heavy graph never enters the Java heap.
        val directory = File(appContext.cacheDir, "adnet")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create ADNet model cache")
        }
        val target = File(directory, "${branch.sha256}.onnx")
        if (target.length() == branch.bytes) return target
        val temporary = File.createTempFile("adnet-", ".tmp", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val size = DigestInputStream(appContext.assets.open(branch.asset), digest).use { source ->
                temporary.outputStream().use { destination -> source.copyTo(destination) }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (size != branch.bytes || hash != branch.sha256 || !temporary.renameTo(target)) {
                throw IOException("Cannot install verified ADNet model: ${branch.asset}")
            }
        } finally {
            temporary.delete()
        }
        return target
    }

    override fun close() = zbar.close()

    // https://github.com/leejianping/ADNet at 8df3dd2989b7d96f3848377e6e770d4747d0f9bc (FP32, ONNX opset 17).
    private enum class Branch(val asset: String, val bytes: Long, val sha256: String) {
        LIGHT("adnet/le.onnx", 1181646L, "169654134bab2e034ec28f37af3f3e310fc9a513cebf8819f5585749a8414fb5"),
        HEAVY("adnet/eg.onnx", 105779026L, "69a56ce2af4923ba98b9840d470a4d98cc95c43cec3d3ea6b0f97f50df992752"),
    }

    private companion object {
        fun tensorBuffer(): FloatBuffer = ByteBuffer.allocateDirect(3 * PIXELS * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()

        // Matches OpenCV Laplacian(ksize=1, BORDER_REFLECT_101).var() on the isolated crop.
        fun laplacianVariance(pixels: ByteArray): Double {
            var sum = 0L
            var squares = 0L
            for (row in 0 until SIZE) {
                val here = row * SIZE
                val above = if (row == 0) SIZE else here - SIZE
                val below = if (row == SIZE - 1) here - SIZE else here + SIZE
                for (column in 0 until SIZE) {
                    val left = if (column == 0) 1 else column - 1
                    val right = if (column == SIZE - 1) SIZE - 2 else column + 1
                    val laplacian = (pixels[above + column].toInt() and 0xff) +
                        (pixels[below + column].toInt() and 0xff) +
                        (pixels[here + left].toInt() and 0xff) +
                        (pixels[here + right].toInt() and 0xff) -
                        4 * (pixels[here + column].toInt() and 0xff)
                    sum += laplacian
                    squares += laplacian * laplacian
                }
            }
            val mean = sum.toDouble() / PIXELS
            return squares.toDouble() / PIXELS - mean * mean
        }
    }
}
