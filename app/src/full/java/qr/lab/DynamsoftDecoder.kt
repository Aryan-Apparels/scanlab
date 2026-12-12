package qr.lab

import android.content.Context
import com.dynamsoft.core.basic_structures.EnumErrorCode
import com.dynamsoft.core.basic_structures.EnumImagePixelFormat
import com.dynamsoft.core.basic_structures.ImageData
import com.dynamsoft.cvr.CaptureVisionRouter
import com.dynamsoft.cvr.EnumPresetTemplate
import com.dynamsoft.dbr.EnumBarcodeFormat
import com.dynamsoft.license.LicenseManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class DynamsoftDecoder(context: Context, profile: String) : LabDecoder {
    private val template = when (profile) {
        "default" -> EnumPresetTemplate.PT_READ_BARCODES
        "read_rate" -> EnumPresetTemplate.PT_READ_BARCODES_READ_RATE_FIRST
        "dense" -> "ReadDenseQRCode"
        else -> throw IllegalArgumentException("Unknown Dynamsoft profile: $profile")
    }

    private var router: CaptureVisionRouter? = openRouter(context, profile)

    private fun openRouter(context: Context, profile: String): CaptureVisionRouter {
        awaitPublicLicense()
        return CaptureVisionRouter().apply {
            if (profile == "dense") {
                val json = context.assets.open("dynamsoft/ReadDenseQRCode.json").bufferedReader().use { it.readText() }
                initSettings(json)
            } else {
                val settings = getSimplifiedSettings(template)
                val barcodeSettings = checkNotNull(settings.barcodeSettings) {
                    "Dynamsoft template $template has no barcode settings"
                }
                barcodeSettings.barcodeFormatIds = EnumBarcodeFormat.BF_QR_CODE
                barcodeSettings.expectedBarcodesCount = 1
                updateSettings(template, settings)
            }
        }
    }

    override fun decode(frame: LabFrame): String? {
        val activeRouter = checkNotNull(router) { "Dynamsoft decoder is closed" }
        val image = ImageData().apply {
            bytes = frame.luma()
            width = frame.width
            height = frame.height
            stride = width
            format = EnumImagePixelFormat.IPF_GRAYSCALED
            orientation = 0
        }
        val result = activeRouter.capture(image, template)
        check(result.errorCode == EnumErrorCode.EC_OK) {
            "Dynamsoft capture failed (${result.errorCode}): ${result.errorMessage}"
        }
        return result.decodedBarcodesResult?.items?.firstOrNull { it.format == EnumBarcodeFormat.BF_QR_CODE }?.text
    }

    override fun close() {
        // Single-image capture has no active stream to stop. The SDK finalizes its native router.
        router = null
    }

    private companion object {
        // Public Android sample license, not a production license.
        private const val PUBLIC_LICENSE = "DLS2eyJvcmdhbml6YXRpb25JRCI6IjIwMDAwMSJ9"
        private var activation: CompletableFuture<Unit>? = null

        @Synchronized
        private fun requestLicense(): CompletableFuture<Unit> {
            activation?.takeUnless { it.isCompletedExceptionally }?.let { return it }
            val pending = CompletableFuture<Unit>()
            LicenseManager.initLicense(PUBLIC_LICENSE) { success, error ->
                if (success) pending.complete(Unit)
                else pending.completeExceptionally(error ?: IllegalStateException("Public license rejected"))
            }
            activation = pending
            return pending
        }

        private fun awaitPublicLicense() {
            try {
                requestLicense().get(15, TimeUnit.SECONDS)
            } catch (error: TimeoutException) {
                throw IllegalStateException("Dynamsoft public license activation timed out; check internet access", error)
            } catch (error: ExecutionException) {
                val cause = error.cause ?: error
                throw IllegalStateException("Dynamsoft public license activation failed: ${cause.message}", cause)
            }
        }
    }
}
