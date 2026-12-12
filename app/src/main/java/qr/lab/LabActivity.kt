package qr.lab

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LabActivity : AppCompatActivity() {
    private enum class Mode(val label: Int, val single: Boolean = false) {
        ML_KIT(R.string.lab_mlkit), ZXING(R.string.lab_zxing), ZBAR(R.string.lab_zbar),
        WECHAT(R.string.lab_wechat), WECHAT_PLAIN(R.string.lab_wechat_plain),
        QREADER(R.string.lab_qreader), ADNET(R.string.lab_adnet, single = true),
        DYNAMSOFT(R.string.lab_dynamsoft), DYNAMSOFT_RATE(R.string.lab_dynamsoft_rate),
        DYNAMSOFT_DENSE(R.string.lab_dynamsoft_dense),
    }

    private enum class Resolution(val label: Int, val size: Size) {
        CURRENT(R.string.lab_current, Size(640, 480)),
        HD(R.string.lab_720p, Size(1280, 720)),
        FULL_HD(R.string.lab_1080p, Size(1920, 1080)),
    }

    private class Attempt(val mode: Mode, val replay: Uri?) {
        val armed = AtomicBoolean()
        var reportedMiss = false // Worker only.
    }

    private lateinit var preview: PreviewView
    private lateinit var imageView: ImageView
    private lateinit var stream: TextView
    private lateinit var status: TextView
    private lateinit var payload: TextView
    private lateinit var scan: MaterialButton
    private lateinit var torch: ImageButton
    private val worker = Executors.newSingleThreadExecutor()
    private var resolution = Resolution.CURRENT
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var camera: Camera? = null
    private var torchOn = false
    private var cameraSize: Size? = null
    @Volatile private var closed = false
    @Volatile private var streamEpoch = 0
    @Volatile private var attempt = Attempt(Mode.ML_KIT, null)

    // Owned and used exclusively by worker. Only one engine stays resident.
    private var engine: LabDecoder? = null
    private var engineMode: Mode? = null
    private val lumaBuffer = LumaBuffer()

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) bindCamera() else if (attempt.replay == null) {
            stream.setText(R.string.lab_camera_denied)
            status.setText(R.string.lab_failed_round)
            scan.isEnabled = true
        }
    }
    private val photoPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startAttempt(attempt.mode, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_qr_lab)
        preview = findViewById(R.id.preview_view)
        imageView = findViewById(R.id.replay_image)
        stream = findViewById(R.id.stream)
        status = findViewById(R.id.status)
        payload = findViewById(R.id.payload)
        scan = findViewById(R.id.scan)
        torch = findViewById(R.id.torch_button)
        val engineButton = findViewById<MaterialButton>(R.id.decoder)
        val resolutionButton = findViewById<MaterialButton>(R.id.resolution)
        engineButton.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(R.string.lab_decoder)
                .setSingleChoiceItems(Mode.entries.map { getString(it.label) }.toTypedArray(), attempt.mode.ordinal) { dialog, index ->
                    val selected = Mode.entries[index]
                    engineButton.setText(selected.label)
                    dialog.dismiss()
                    startAttempt(selected, attempt.replay)
                }.show()
        }
        resolutionButton.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(R.string.lab_resolution)
                .setSingleChoiceItems(Resolution.entries.map { getString(it.label) }.toTypedArray(), resolution.ordinal) { dialog, index ->
                    val next = Resolution.entries[index]
                    dialog.dismiss()
                    val rebind = next != resolution || attempt.replay != null
                    resolution = next
                    resolutionButton.setText(resolution.label)
                    startAttempt(attempt.mode, null)
                    if (rebind) ensureCamera()
                }.show()
        }
        findViewById<View>(R.id.replay).setOnClickListener { photoPicker.launch(arrayOf("image/*")) }
        scan.setOnClickListener {
            val selected = attempt
            if (selected.replay != null) {
                startAttempt(selected.mode, null)
                ensureCamera()
            } else if (selected.mode.single) {
                startAttempt(selected.mode, null, armSingle = true)
                if (camera == null) ensureCamera()
            } else {
                startAttempt(selected.mode, null)
                if (camera == null) ensureCamera()
            }
        }
        torch.setOnClickListener {
            torchOn = !torchOn
            camera?.cameraControl?.enableTorch(torchOn)
        }
        startAttempt(Mode.ML_KIT, null)
        ensureCamera()
    }

    private fun startAttempt(mode: Mode, replay: Uri?, armSingle: Boolean = false) {
        val next = Attempt(mode, replay)
        attempt = next
        payload.text = ""
        status.setText(R.string.lab_loading)
        scan.isEnabled = replay != null || !mode.single
        scan.setText(if (replay != null) R.string.lab_use_camera else if (mode.single) R.string.lab_scan_once else R.string.lab_scan_again)
        if (replay == null) {
            imageView.visibility = View.GONE
            imageView.setImageDrawable(null)
            showCameraSize()
            torch.visibility = if (camera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
        } else {
            camera?.cameraControl?.enableTorch(false)
            torch.visibility = View.GONE
        }
        worker.execute {
            if (closed || next !== attempt) return@execute
            try {
                val decoder = getEngine(mode)
                if (next !== attempt) return@execute
                if (replay == null) {
                    show(next) {
                        status.setText(when {
                            armSingle -> R.string.lab_single_busy
                            mode.single -> R.string.lab_single_ready
                            else -> R.string.lab_scanning
                        })
                        scan.isEnabled = !armSingle
                    }
                    next.armed.set(armSingle || !mode.single)
                } else {
                    val bitmap = readBitmap(replay)
                    if (next !== attempt) return@execute
                    show(next) {
                        stream.text = getString(R.string.lab_replay_stream, bitmap.width, bitmap.height)
                        imageView.setImageBitmap(bitmap)
                        imageView.visibility = View.VISIBLE
                    }
                    LabFrame(bitmap, lumaBuffer).use { decode(next, decoder, it, alwaysReport = true) }
                }
            } catch (failure: Exception) {
                showFailure(next, failure)
            } catch (failure: LinkageError) {
                showFailure(next, failure)
            } catch (failure: OutOfMemoryError) {
                showFailure(next, failure)
            }
        }
    }

    private fun readBitmap(uri: Uri): Bitmap {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) error(getString(R.string.lab_image_unreadable))
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2560) options.inSampleSize *= 2
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error(getString(R.string.lab_image_unreadable))
    }

    private fun getEngine(mode: Mode): LabDecoder {
        engine?.takeIf { engineMode == mode }?.let { return it }
        releaseEngine()
        val context = applicationContext
        val result = when (mode) {
            Mode.ML_KIT -> MlKitDecoder()
            Mode.ZXING -> ZxingDecoder()
            Mode.ZBAR -> ZbarDecoder()
            Mode.WECHAT -> WeChatDecoder(context, true)
            Mode.WECHAT_PLAIN -> WeChatDecoder(context, false)
            Mode.QREADER -> QReaderDecoder(context)
            Mode.ADNET -> AdNetDecoder(context)
            Mode.DYNAMSOFT -> DynamsoftDecoder(context, "default")
            Mode.DYNAMSOFT_RATE -> DynamsoftDecoder(context, "read_rate")
            Mode.DYNAMSOFT_DENSE -> DynamsoftDecoder(context, "dense")
        }
        engine = result
        engineMode = mode
        return result
    }

    private fun releaseEngine() {
        val old = engine
        engine = null
        engineMode = null
        old?.close()
    }

    private fun ensureCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            bindCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    @Suppress("DEPRECATION") // CURRENT must match the installed station scanner.
    private fun bindCamera() {
        val version = ++streamEpoch
        val requested = resolution
        cameraSize = null
        showCameraSize()
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (closed || version != streamEpoch) return@addListener
            try {
                val cameraProvider = future.get()
                provider = cameraProvider
                analysis?.clearAnalyzer()
                cameraProvider.unbindAll()
                camera = null
                val view = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val builder = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                if (requested == Resolution.CURRENT) {
                    builder.setTargetResolution(requested.size)
                } else {
                    builder.setResolutionSelector(ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy(requested.size,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                        .build())
                }
                var observed: Size? = null
                val useCase = builder.build().also {
                    it.setAnalyzer(worker) { image ->
                        try {
                            if (!closed && version == streamEpoch) {
                                if (observed?.width != image.width || observed?.height != image.height) {
                                    val size = Size(image.width, image.height)
                                    observed = size
                                    runOnUiThread {
                                        if (!closed && version == streamEpoch) {
                                            cameraSize = size
                                            showCameraSize()
                                        }
                                    }
                                }
                                analyze(image)
                            }
                        } finally {
                            image.close()
                        }
                    }
                }
                analysis = useCase
                camera = cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, view, useCase)
                torch.visibility = if (attempt.replay == null && camera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
                if (torchOn && attempt.replay == null) camera?.cameraControl?.enableTorch(true)
            } catch (failure: Exception) {
                camera = null
                if (attempt.replay == null) {
                    scan.isEnabled = true
                    status.setText(R.string.lab_failed_round)
                    stream.text = getString(R.string.lab_camera_error, failure.message ?: failure.javaClass.simpleName)
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showCameraSize() {
        if (attempt.replay != null) return
        val size = cameraSize
        if (size == null) stream.setText(R.string.lab_stream_pending)
        else stream.text = getString(R.string.lab_stream, size.width, size.height)
    }

    private fun analyze(image: ImageProxy) {
        val current = attempt
        if (current.replay != null || !current.armed.get()) return
        val decoder = engine?.takeIf { engineMode == current.mode } ?: return
        if (current.mode.single && !current.armed.compareAndSet(true, false)) return
        try {
            LabFrame(image, lumaBuffer).use { decode(current, decoder, it, alwaysReport = current.mode.single) }
        } catch (failure: Exception) {
            showFailure(current, failure)
        } catch (failure: LinkageError) {
            showFailure(current, failure)
        } catch (failure: OutOfMemoryError) {
            showFailure(current, failure)
        }
    }

    private fun decode(current: Attempt, decoder: LabDecoder, frame: LabFrame, alwaysReport: Boolean) {
        val start = SystemClock.elapsedRealtime()
        val value = decoder.decode(frame)?.takeIf(String::isNotBlank)
        val now = SystemClock.elapsedRealtime()
        if (value != null) current.armed.set(false)
        if (alwaysReport || value != null || !current.reportedMiss) {
            if (value == null) current.reportedMiss = true
            show(current) {
                payload.text = value.orEmpty()
                status.text = getString(if (value == null) R.string.lab_not_decoded else R.string.lab_decoded, now - start)
                scan.isEnabled = true
            }
        }
    }

    private fun showFailure(current: Attempt, failure: Throwable) {
        current.armed.set(false)
        // Drop the failed engine before a retry, particularly on low-memory devices.
        runCatching { releaseEngine() }
        show(current) {
            status.text = getString(R.string.lab_failure, failure.message ?: failure.javaClass.simpleName)
            scan.isEnabled = true
        }
    }

    private fun show(current: Attempt, action: () -> Unit) = runOnUiThread {
        if (!closed && attempt === current) action()
    }

    override fun onDestroy() {
        closed = true
        analysis?.clearAnalyzer()
        provider?.unbindAll()
        worker.execute { releaseEngine() }
        worker.shutdown()
        super.onDestroy()
    }
}
