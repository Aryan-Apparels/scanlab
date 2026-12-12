package qr.lab

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.roundToInt

internal class QReaderDecoder(context: Context) : LabDecoder {
    private val environment = OrtEnvironment.getEnvironment()
    private val input = ByteBuffer.allocateDirect(3 * INPUT * INPUT * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        environment.createSession(modelFile(context).absolutePath, options)
    }
    private val zbar = try {
        ZbarDecoder()
    } catch (failure: Throwable) {
        try {
            session.close()
        } catch (cleanup: Throwable) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }

    override fun decode(frame: LabFrame): String? {
        val image = Gray(frame.luma(), frame.width, frame.height)
        val letterbox = Letterbox(image.width, image.height)
        letterbox.write(image, input)
        return OnnxTensor.createTensor(environment, input, letterbox.shape).use { tensor ->
            session.run(mapOf("images" to tensor)).use { result -> decodeResult(result, image, letterbox) }
        }
    }

    private fun decodeResult(result: OrtSession.Result, image: Gray, letterbox: Letterbox): String? {
        val boxes = (result.get(0) as OnnxTensor).floatBuffer
        val anchors = boxes.remaining() / (5 + MASK_CHANNELS)
        val detections = selectBoxes(boxes, anchors)
        if (detections.isEmpty()) return null
        val masks by lazy(LazyThreadSafetyMode.NONE) { (result.get(1) as OnnxTensor).floatBuffer }
        for (box in detections) {
            val crop = letterbox.crop(image, box) ?: continue
            val corrected by lazy(LazyThreadSafetyMode.NONE) {
                fitQuad(maskHull(masks, boxes, anchors, box, letterbox), box, letterbox)?.let(image::warp)
            }
            for (scale in SCALES) {
                decodeAtScale(crop, scale)?.let { return it }
                corrected?.let { decodeAtScale(it, scale) }?.let { return it }
            }
        }
        return null
    }

    override fun close() {
        try {
            zbar.close()
        } finally {
            session.close()
        }
    }

    private fun decodeAtScale(image: Gray, scale: Double): String? {
        if (scale != 1.0 && (image.width !in 26..1023 || image.height !in 26..1023)) return null
        val resized = if (scale == 1.0) image else image.resize(scale)
        fun read(bytes: ByteArray) = zbar.decodeLuma(bytes, resized.width, resized.height)
        read(resized.bytes)?.let { return it }
        val scratch = ByteArray(resized.bytes.size)
        for (i in scratch.indices) scratch[i] = resized.bytes[i].toInt().inv().toByte()
        read(scratch)?.let { return it }
        resized.thresholdInto(scratch)
        read(scratch)?.let { return it }
        val horizontal = IntArray(scratch.size)
        for (kernel in BLUR_KERNELS) {
            resized.blurInto(kernel, horizontal, scratch)
            read(scratch)?.let { return it }
        }
        val sharpened = resized.sharpen()
        read(sharpened.bytes)?.let { return it }
        sharpened.thresholdInto(scratch)
        read(scratch)?.let { return it }
        sharpened.blurInto(BLUR_3, horizontal, scratch)
        return read(scratch)
    }

    private class Letterbox(sourceWidth: Int, sourceHeight: Int) {
        val gain = INPUT.toDouble() / maxOf(sourceWidth, sourceHeight)
        private val scaledWidth = round(sourceWidth * gain).toInt().coerceAtLeast(1)
        private val scaledHeight = round(sourceHeight * gain).toInt().coerceAtLeast(1)
        private val padX = (INPUT - scaledWidth) % 32
        private val padY = (INPUT - scaledHeight) % 32
        val width = scaledWidth + padX
        val height = scaledHeight + padY
        private val left = padX / 2
        private val top = padY / 2
        private val scaleX = sourceWidth.toDouble() / scaledWidth
        private val scaleY = sourceHeight.toDouble() / scaledHeight
        val shape = longArrayOf(1, 3, height.toLong(), width.toLong())

        fun write(image: Gray, buffer: FloatBuffer) {
            val plane = width * height
            buffer.clear()
            for (y in 0 until height) {
                val sy = (y - top + 0.5) * scaleY - 0.5
                val inRow = y in top until top + scaledHeight
                for (x in 0 until width) {
                    val value = if (!inRow || x !in left until left + scaledWidth) 114
                    else if (scaleX == 1.0 && scaleY == 1.0) image[x - left, y - top]
                    else image.linear((x - left + 0.5) * scaleX - 0.5, sy)
                    val i = y * width + x
                    val f = value / 255f
                    buffer.put(i, f).put(i + plane, f).put(i + 2 * plane, f)
                }
            }
            buffer.limit(3 * plane)
        }

        fun toSource(point: Point) = Point((point.x - left) * scaleX, (point.y - top) * scaleY)

        fun crop(image: Gray, box: Box): Gray? {
            val x0 = floor((box.x0 - left) / gain).toInt().coerceIn(0, image.width)
            val x1 = ceil((box.x1 - left) / gain).toInt().coerceIn(0, image.width)
            val y0 = floor((box.y0 - top) / gain).toInt().coerceIn(0, image.height)
            val y1 = ceil((box.y1 - top) / gain).toInt().coerceIn(0, image.height)
            if (x1 <= x0 || y1 <= y0) return null
            val w = x1 - x0
            return Gray(ByteArray(w * (y1 - y0)).also { bytes ->
                for (y in y0 until y1) {
                    val start = y * image.width + x0
                    image.bytes.copyInto(bytes, (y - y0) * w, start, start + w)
                }
            }, w, y1 - y0)
        }
    }

    private data class Box(val index: Int, val score: Float, val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
        fun iou(other: Box): Float {
            val overlap = (minOf(x1, other.x1) - maxOf(x0, other.x0)).coerceAtLeast(0f) *
                (minOf(y1, other.y1) - maxOf(y0, other.y0)).coerceAtLeast(0f)
            val area = (x1 - x0) * (y1 - y0) + (other.x1 - other.x0) * (other.y1 - other.y0)
            return overlap / (area - overlap)
        }
    }

    private data class Point(val x: Double, val y: Double) {
        operator fun minus(other: Point) = Point(x - other.x, y - other.y)
        fun cross(other: Point) = x * other.y - y * other.x
        fun length() = hypot(x, y)
    }

    private class Gray(val bytes: ByteArray, val width: Int, val height: Int) {
        operator fun get(x: Int, y: Int) = bytes[y * width + x].toInt() and 255

        fun linear(x: Double, y: Double, whiteBorder: Boolean = false): Int {
            val ix = floor(x).toInt()
            val iy = floor(y).toInt()
            val dx = x - ix
            val dy = y - iy
            fun getAt(i: Int, j: Int): Int {
                if (whiteBorder && (i !in 0 until width || j !in 0 until height)) return 255
                return get(i.coerceIn(0, width - 1), j.coerceIn(0, height - 1))
            }
            return ((getAt(ix, iy) * (1 - dx) + getAt(ix + 1, iy) * dx) * (1 - dy) +
                (getAt(ix, iy + 1) * (1 - dx) + getAt(ix + 1, iy + 1) * dx) * dy).roundToInt()
        }

        fun warp(quad: List<Point>): Gray? {
            val (p0, p1, p2, p3) = quad
            val n = maxOf((p0 - p1).length(), (p1 - p2).length(), (p2 - p3).length(), (p3 - p0).length()).toInt()
            if (n < 2) return null
            // Map the destination unit square directly to the quadrilateral in sensor coordinates.
            val a = p1 - p2
            val b = p3 - p2
            val c = (p0 - p1) - (p3 - p2)
            val d = a.cross(b)
            if (abs(d) < 1e-6) return null
            val g = c.cross(b) / d
            val h = a.cross(c) / d
            val xx = p1.x - p0.x + g * p1.x
            val xy = p3.x - p0.x + h * p3.x
            val yx = p1.y - p0.y + g * p1.y
            val yy = p3.y - p0.y + h * p3.y
            return Gray(ByteArray(n * n).also { dst ->
                for (y in 0 until n) {
                    val v = y / (n - 1.0)
                    for (x in 0 until n) {
                        val u = x / (n - 1.0)
                        val k = 1 + g * u + h * v
                        dst[y * n + x] = linear((xx * u + xy * v + p0.x) / k,
                            (yx * u + yy * v + p0.y) / k, whiteBorder = true).toByte()
                    }
                }
            }, n, n)
        }

        fun resize(scale: Double): Gray {
            val w = round(width * scale).toInt()
            val h = round(height * scale).toInt()
            val xWeights = Array(w) { cubicWeights((it + 0.5) / scale - 0.5) }
            val xStarts = IntArray(w) { floor((it + 0.5) / scale - 0.5).toInt() - 1 }
            return Gray(ByteArray(w * h).also { dst ->
                for (y in 0 until h) {
                    val sy = (y + 0.5) / scale - 0.5
                    val iy = floor(sy).toInt() - 1
                    val wy = cubicWeights(sy)
                    for (x in 0 until w) {
                        var value = 0.0
                        for (j in 0..3) {
                            val row = (iy + j).coerceIn(0, height - 1)
                            var line = 0.0
                            for (i in 0..3) line += get((xStarts[x] + i).coerceIn(0, width - 1), row) * xWeights[x][i]
                            value += line * wy[j]
                        }
                        dst[y * w + x] = value.roundToInt().coerceIn(0, 255).toByte()
                    }
                }
            }, w, h)
        }

        fun thresholdInto(dst: ByteArray) {
            val counts = IntArray(256)
            for (value in bytes) counts[value.toInt() and 255]++
            val total = counts.indices.sumOf { it.toLong() * counts[it] }
            var leftSum = 0L
            var leftCount = 0
            var best = 0.0
            var threshold = 0
            for (i in counts.indices) {
                leftCount += counts[i]
                if (leftCount == 0) continue
                val rightCount = bytes.size - leftCount
                if (rightCount == 0) break
                leftSum += i.toLong() * counts[i]
                val delta = leftSum.toDouble() / leftCount - (total - leftSum).toDouble() / rightCount
                val variance = leftCount.toDouble() * rightCount * delta * delta
                if (variance > best) {
                    best = variance
                    threshold = i
                }
            }
            for (i in bytes.indices) dst[i] = if ((bytes[i].toInt() and 255) > threshold) -1 else 0
        }

        fun blurInto(kernel: IntArray, horizontal: IntArray, dst: ByteArray) {
            val radius = kernel.size / 2
            val norm = kernel.sum().let { it * it }
            for (y in 0 until height) for (x in 0 until width) {
                var value = 0
                for (i in kernel.indices) value += kernel[i] * get(reflect(x + i - radius, width), y)
                horizontal[y * width + x] = value
            }
            for (y in 0 until height) for (x in 0 until width) {
                var value = 0
                for (i in kernel.indices) value += kernel[i] * horizontal[reflect(y + i - radius, height) * width + x]
                dst[y * width + x] = ((value + norm / 2) / norm).toByte()
            }
        }

        fun sharpen() = Gray(ByteArray(bytes.size).also { dst ->
            for (y in 0 until height) for (x in 0 until width) {
                var value = 10 * get(x, y)
                for (j in -1..1) for (i in -1..1) value -= get(reflect(x + i, width), reflect(y + j, height))
                dst[y * width + x] = value.coerceIn(0, 255).toByte()
            }
        }, width, height)
    }

    private companion object {
        const val INPUT = 640
        const val MASK_CHANNELS = 32
        val SCALES = doubleArrayOf(1.0, 0.5, 2.0, 0.25, 3.0, 4.0)
        val BLUR_3 = intArrayOf(1, 2, 1)
        val BLUR_KERNELS = arrayOf(intArrayOf(1, 4, 6, 4, 1), intArrayOf(2, 7, 14, 18, 14, 7, 2))

        fun modelFile(context: Context): File {
            // ORT 1.23.2 native format avoids parsing ONNX protobuf on strict-alignment ARMv7.
            val cached = File(context.cacheDir, "qrdet-s-ort1232.ort")
            if (cached.isFile) return cached
            val temporary = File.createTempFile("qrdet-s-", ".ort", context.cacheDir)
            try {
                context.assets.open("qreader/qrdet-s.ort").use { input ->
                    temporary.outputStream().use { input.copyTo(it) }
                }
                check(temporary.renameTo(cached)) { "Could not cache the QRDet model" }
                return cached
            } finally {
                temporary.delete()
            }
        }

        fun selectBoxes(output: FloatBuffer, anchors: Int): List<Box> {
            val candidates = ArrayList<Box>()
            for (i in 0 until anchors) {
                val score = output[4 * anchors + i]
                if (score <= 0.5f) continue
                val x = output[i]
                val y = output[anchors + i]
                val w = output[2 * anchors + i] * 0.5f
                val h = output[3 * anchors + i] * 0.5f
                candidates += Box(i, score, x - w, y - h, x + w, y + h)
            }
            candidates.sortByDescending(Box::score)
            val selected = ArrayList<Box>()
            for (box in candidates) {
                if (selected.any { it.iou(box) > 0.3f }) continue
                selected += box
                if (selected.size == 100) break
            }
            return selected
        }

        fun maskHull(proto: FloatBuffer, detection: FloatBuffer, anchors: Int, box: Box, shape: Letterbox): List<Point> {
            val x0 = ceil(box.x0).toInt().coerceIn(0, shape.width)
            val x1 = ceil(box.x1).toInt().coerceIn(0, shape.width)
            val y0 = ceil(box.y0).toInt().coerceIn(0, shape.height)
            val y1 = ceil(box.y1).toInt().coerceIn(0, shape.height)
            if (x1 <= x0 || y1 <= y0) return emptyList()

            val width = shape.width / 4
            val height = shape.height / 4
            fun origin(pixel: Int, size: Int) = ((pixel + 0.5f) / 4f - 0.5f).coerceIn(0f, size - 1f)
            // Combine the prototypes only where the cropped, bilinearly upsampled mask will sample.
            val px0 = origin(x0, width).toInt()
            val py0 = origin(y0, height).toInt()
            val px1 = ceil(origin(x1 - 1, width)).toInt()
            val py1 = ceil(origin(y1 - 1, height)).toInt()
            val patchWidth = px1 - px0 + 1
            val logits = FloatArray(patchWidth * (py1 - py0 + 1))
            for (k in 0 until MASK_CHANNELS) {
                val weight = detection[(5 + k) * anchors + box.index]
                for (y in py0..py1) {
                    val src = (k * height + y) * width + px0
                    val dst = (y - py0) * patchWidth
                    for (x in 0 until patchWidth) logits[dst + x] += weight * proto[src + x]
                }
            }

            val points = ArrayList<Point>()
            // The hull only needs each mask row's outermost foreground pixels.
            for (y in y0 until y1) {
                val fy = origin(y, height) - py0
                val iy = fy.toInt()
                val dy = fy - iy
                val row0 = iy * patchWidth
                val row1 = minOf(iy + 1, py1 - py0) * patchWidth
                var left = x1
                var right = x0
                for (x in x0 until x1) {
                    val fx = origin(x, width) - px0
                    val ix = fx.toInt()
                    val dx = fx - ix
                    val jx = minOf(ix + 1, patchWidth - 1)
                    val a = logits[row0 + ix] * (1 - dx) + logits[row0 + jx] * dx
                    val b = logits[row1 + ix] * (1 - dx) + logits[row1 + jx] * dx
                    if (a * (1 - dy) + b * dy <= 0f) continue
                    if (left == x1) left = x
                    right = x
                }
                if (right < left) continue
                points += Point(left.toDouble(), y.toDouble())
                if (right != left) points += Point(right.toDouble(), y.toDouble())
            }
            val sorted = points.sortedWith(compareBy(Point::x, Point::y))
            fun half(sequence: Iterable<Point>): MutableList<Point> {
                val list = ArrayList<Point>()
                for (point in sequence) {
                    while (list.size >= 2 && (list.last() - list[list.lastIndex - 1]).cross(point - list.last()) <= 0) {
                        list.removeAt(list.lastIndex)
                    }
                    list += point
                }
                if (list.isNotEmpty()) list.removeAt(list.lastIndex)
                return list
            }
            return half(sorted).apply { addAll(half(sorted.asReversed())) }
        }

        fun fitQuad(hull: List<Point>, box: Box, letterbox: Letterbox): List<Point>? {
            if (hull.size < 4) return null
            val vertices = hull.toMutableList()
            while (vertices.size > 4) {
                val n = vertices.size
                val index = vertices.indices.minByOrNull { i ->
                    val point = vertices[i]
                    abs((vertices[(i + n - 1) % n] - point).cross(vertices[(i + 1) % n] - point))
                }!!
                vertices.removeAt(index)
            }
            // Move the four support lines out to enclose the original mask and leave a quiet margin.
            val margin = maxOf(2.0, minOf(box.x1 - box.x0, box.y1 - box.y0) * 0.06)
            val normals = vertices.indices.map { i ->
                val edge = vertices[(i + 1) % 4] - vertices[i]
                val length = edge.length()
                Point(edge.y / length, -edge.x / length)
            }
            val offsets = normals.map { normal -> hull.maxOf { normal.x * it.x + normal.y * it.y } + margin }
            return normals.indices.map { i ->
                val next = (i + 1) % 4
                val a = normals[i]
                val b = normals[next]
                val det = a.cross(b)
                if (det < 0.1) return null
                val x = (offsets[i] * b.y - offsets[next] * a.y) / det
                val y = (offsets[next] * a.x - offsets[i] * b.x) / det
                val w = box.x1 - box.x0
                val h = box.y1 - box.y0
                if (x < box.x0 - w || x > box.x1 + w || y < box.y0 - h || y > box.y1 + h) return null
                letterbox.toSource(Point(x, y))
            }
        }

        fun reflect(coordinate: Int, length: Int): Int {
            if (length == 1) return 0
            var i = coordinate
            while (i !in 0 until length) i = if (i < 0) -i else 2 * length - 2 - i
            return i
        }

        fun cubicWeights(x: Double): DoubleArray {
            val phase = x - floor(x)
            return DoubleArray(4) { i ->
                val d = abs(phase + 1 - i)
                if (d <= 1.0) (1.25 * d - 2.25) * d * d + 1
                else ((-0.75 * d + 3.75) * d - 6) * d + 3
            }
        }
    }
}
