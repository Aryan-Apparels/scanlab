package qr.lab

internal class ZxingDecoder : LabDecoder {
    override fun decode(frame: LabFrame): String? =
        scan(frame.luma(), frame.width, frame.height)?.toString(Charsets.UTF_8)

    private external fun scan(bytes: ByteArray, width: Int, height: Int): ByteArray?

    private companion object {
        init {
            System.loadLibrary("qr_lab_zxing")
        }
    }
}
