package qr.lab

import androidx.camera.core.ExperimentalGetImage
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage

internal class MlKitDecoder : LabDecoder {
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )

    @ExperimentalGetImage
    override fun decode(frame: LabFrame): String? {
        val proxy = frame.image
        val input = if (proxy != null) {
            InputImage.fromMediaImage(proxy.image ?: return null, frame.rotationDegrees)
        } else {
            InputImage.fromBitmap(frame.replayBitmap(), 0)
        }
        return Tasks.await(scanner.process(input)).firstNotNullOfOrNull { it.rawValue }
    }

    override fun close() = scanner.close()
}
