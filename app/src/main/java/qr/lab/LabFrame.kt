package qr.lab

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy

internal interface LabDecoder : AutoCloseable {
    fun decode(frame: LabFrame): String?
    override fun close() {}
}

internal class LumaBuffer {
    private var bytes = ByteArray(0)

    fun forSize(size: Int): ByteArray {
        if (bytes.size != size) bytes = ByteArray(size)
        return bytes
    }
}

internal class LabFrame private constructor(
    val image: ImageProxy?,
    private val replay: Bitmap?,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    private val buffer: LumaBuffer,
) : AutoCloseable {
    constructor(image: ImageProxy, buffer: LumaBuffer) :
        this(image, null, image.width, image.height, image.imageInfo.rotationDegrees, buffer)
    constructor(bitmap: Bitmap, buffer: LumaBuffer) : this(null, bitmap, bitmap.width, bitmap.height, 0, buffer)

    private var packed: ByteArray? = null
    private var grayscale: Bitmap? = null

    fun luma(): ByteArray {
        packed?.let { return it }
        val result = buffer.forSize(width * height)
        if (image != null) {
            val plane = image.planes[0]
            val source = plane.buffer.duplicate()
            val start = source.position()
            if (plane.pixelStride == 1 && plane.rowStride == width) {
                source.get(result)
            } else {
                for (y in 0 until height) {
                    val row = start + y * plane.rowStride
                    if (plane.pixelStride == 1) {
                        source.position(row)
                        source.get(result, y * width, width)
                    } else {
                        for (x in 0 until width) result[y * width + x] = source.get(row + x * plane.pixelStride)
                    }
                }
            }
        } else {
            val pixels = IntArray(width)
            for (y in 0 until height) {
                requireNotNull(replay).getPixels(pixels, 0, width, 0, y, width, 1)
                for (x in 0 until width) {
                    val rgb = pixels[x]
                    val r = rgb shr 16 and 255
                    val g = rgb shr 8 and 255
                    val b = rgb and 255
                    result[y * width + x] = ((77*r + 150*g + 29*b + 128) shr 8).toByte()
                }
            }
        }
        packed = result
        return result
    }

    fun grayBitmap(): Bitmap {
        grayscale?.let { return it }
        val values = luma()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = 0xff000000.toInt() or ((values[y*width+x].toInt() and 255) * 0x010101)
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        grayscale = bitmap
        return bitmap
    }

    fun replayBitmap(): Bitmap = requireNotNull(replay)

    override fun close() { grayscale?.recycle() }
}
