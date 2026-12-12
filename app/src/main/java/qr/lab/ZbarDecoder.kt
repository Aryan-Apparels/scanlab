package qr.lab

internal class ZbarDecoder : LabDecoder {
    private var scanner = createScanner()

    override fun decode(frame: LabFrame): String? = decodeLuma(frame.luma(), frame.width, frame.height)

    fun decodeLuma(bytes: ByteArray, width: Int, height: Int): String? {
        check(scanner != 0L) { "ZBar decoder is closed" }
        require(width > 0 && height > 0 && width.toLong() * height == bytes.size.toLong()) {
            "Expected a tightly packed luma frame"
        }
        return scan(scanner, bytes, width, height)?.toString(Charsets.UTF_8)
    }

    override fun close() {
        if (scanner != 0L) {
            destroyScanner(scanner)
            scanner = 0L
        }
    }

    private external fun createScanner(): Long
    private external fun destroyScanner(scanner: Long)
    private external fun scan(scanner: Long, bytes: ByteArray, width: Int, height: Int): ByteArray?

    private companion object {
        init {
            System.loadLibrary("qr_lab_zbar")
        }
    }
}
