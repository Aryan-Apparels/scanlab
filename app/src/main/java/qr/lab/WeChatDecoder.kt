package qr.lab

import android.content.Context
import java.io.File
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.wechat_qrcode.WeChatQRCode

internal class WeChatDecoder(context: Context, superResolution: Boolean) : LabDecoder {
    private val reader = WeChatRuntime.create(context, superResolution)
    private val input = Mat()

    override fun decode(frame: LabFrame): String? {
        input.create(frame.height, frame.width, CvType.CV_8UC1)
        input.put(0, 0, frame.luma())
        return reader.read(input)
    }

    override fun close() {
        input.release()
        reader.dispose()
    }
}

private object WeChatRuntime {
    init {
        System.loadLibrary("opencv_java4")
        Core.setNumThreads(1) // Same thread limit as the desktop benchmark.
    }

    fun create(context: Context, superResolution: Boolean): OwnedWeChatQRCode {
        // OpenCV's Caffe loader needs filesystem paths rather than APK asset streams.
        val directory = File(context.cacheDir, "wechat-3487ef7")
        directory.mkdirs()
        fun model(name: String): String {
            val file = File(directory, name)
            if (!file.isFile) {
                val temporary = File.createTempFile(name, ".tmp", directory)
                try {
                    context.assets.open("wechat/$name").use { asset ->
                        temporary.outputStream().use { asset.copyTo(it) }
                    }
                    check(temporary.renameTo(file)) { "Cannot cache WeChat model $name" }
                } finally {
                    temporary.delete()
                }
            }
            return file.absolutePath
        }
        return OwnedWeChatQRCode(
            model("detect.prototxt"),
            model("detect.caffemodel"),
            if (superResolution) model("sr.prototxt") else "",
            if (superResolution) model("sr.caffemodel") else "",
        )
    }
}

private class OwnedWeChatQRCode(detector: String, detectorWeights: String, sr: String, srWeights: String) :
    WeChatQRCode(detector, detectorWeights, sr, srWeights) {
    private var disposed = false

    @Synchronized
    fun read(input: Mat): String? = detectAndDecode(input).firstOrNull()

    // The generated OpenCV adapter exposes native destruction only through its finalizer.
    @Synchronized
    fun dispose() {
        if (disposed) return
        disposed = true
        super.finalize()
    }

    protected override fun finalize() = dispose()
}
