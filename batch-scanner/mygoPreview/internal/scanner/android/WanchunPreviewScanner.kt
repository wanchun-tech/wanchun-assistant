package dev.mygo

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONObject
import java.util.concurrent.Executors

private const val EXTRA_TEXT = "qrText"
private const val REPLY_TEXT = "text"
private const val FAILURE = "scanFailure"

// The analysis stream's size. CameraX's default is about 640x480, in which a
// label's QR code is a few dozen pixels across; ask for 720p and take what
// the device has nearest to it.
private val ANALYSIS_SIZE = Size(1280, 720)

private fun qrScanner(): BarcodeScanner = BarcodeScanning.getClient(
    BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
)

/** The non-blank texts of the codes ML Kit found in [image], or null when it could not read it. */
private fun mlKitCodes(scanner: BarcodeScanner, image: InputImage): Set<String>? = try {
    Tasks.await(scanner.process(image))
        .mapNotNull { it.rawValue?.trim()?.takeIf(String::isNotEmpty) }
        .toSet()
} catch (_: Exception) {
    null
}

class WanchunPreviewScanner : MyGoPlugin {
    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        if (method == "scanImage") {
            pickImage(reply)
            return
        }
        if (method != "scan") {
            reply.failure(PluginFailure("NoMethod", method))
            return
        }
        PluginHost.requestPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
            val activity = PluginHost.activity
            if (!granted || activity == null) {
                reply.failure(PluginFailure("CameraUnavailable", "请在系统设置中允许使用相机"))
                return@requestPermissions
            }
            try {
                PluginHost.startForResult(Intent(activity, WanchunPreviewScanActivity::class.java)) { code, data ->
                    val failure = data?.getStringExtra(FAILURE)
                    when {
                        failure != null -> reply.failure(PluginFailure("ScanFailed", failure))
                        code == Activity.RESULT_OK -> reply.success(JSONObject().put(REPLY_TEXT, data?.getStringExtra(EXTRA_TEXT)))
                        else -> reply.success(null)
                    }
                }
            } catch (error: RuntimeException) {
                reply.failure(PluginFailure("StartFailed", "无法打开扫码界面"))
            }
        }
    }
    private fun pickImage(reply: PluginReply) {
        val activity = PluginHost.activity
        val resolver = activity?.contentResolver
        if (activity == null || resolver == null) {
            reply.failure(PluginFailure("NoActivity", "无法打开图片选择器"))
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        try {
            val selected: (Int, Intent?) -> Unit = { code, data ->
                val uri = data?.data
                if (code != Activity.RESULT_OK || uri == null) {
                    reply.success(null)
                } else {
                    Thread {
                        try {
                            val codes = imageCodes(activity, resolver, uri)
                            when (codes.size) {
                                1 -> reply.success(JSONObject().put(REPLY_TEXT, codes.single()))
                                0 -> reply.failure(PluginFailure("NoCode", "图片中未识别到二维码"))
                                else -> reply.failure(PluginFailure("MultipleCodes", "图片中有多个二维码，请只保留一个"))
                            }
                        } catch (_: Exception) {
                            reply.failure(PluginFailure("ImageReadFailed", "无法读取所选图片"))
                        }
                    }.start()
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    PluginHost.startForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), selected)
                    return
                } catch (_: ActivityNotFoundException) {
                    // Android variants without a photo picker use DocumentsUI.
                }
            }
            PluginHost.startForResult(intent, selected)
        } catch (_: RuntimeException) {
            reply.failure(PluginFailure("StartFailed", "无法打开图片选择器"))
        }
    }

    private fun imageCodes(activity: Activity, resolver: android.content.ContentResolver, uri: Uri): Set<String> {
        val scanner = qrScanner()
        try {
            // ML Kit reads the file as it is, with whatever orientation it has.
            val image = try {
                InputImage.fromFilePath(activity, uri)
            } catch (_: Exception) {
                null
            }
            if (image != null) {
                val codes = mlKitCodes(scanner, image)
                if (codes != null && codes.isNotEmpty()) return codes
            }
        } finally {
            scanner.close()
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 4096) {
            options.inSampleSize *= 2
        }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("图片不可读")
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return QrFrameDecoder.decodeRgb(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }

}

class WanchunPreviewScanActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var analysis: ImageAnalysis? = null
    private var provider: ProcessCameraProvider? = null
    private var scanner: BarcodeScanner? = null
    private var statusView: TextView? = null
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previewView = PreviewView(this)
        val status = TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(android.graphics.Color.BLACK)
            setPadding(20, 16, 20, 16)
            text = "请对准单个设备二维码"
        }
        val layout = FrameLayout(this).apply {
            addView(previewView, FrameLayout.LayoutParams(-1, -1))
            addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(Button(context).apply {
                text = "取消"
                setOnClickListener { finish() }
            }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        ViewCompat.setOnApplyWindowInsetsListener(layout) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(layout)
        statusView = status
        scanner = qrScanner()
        val camera = ProcessCameraProvider.getInstance(this)
        camera.addListener({
            if (isFinishing || isDestroyed) return@addListener
            try {
                val cameraProvider = camera.get()
                if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    fail("这台设备没有可用的后置相机")
                    return@addListener
                }
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                            )
                            .build()
                    )
                    .build()
                analysis = analyzer
                analyzer.setAnalyzer(executor) { frame -> analyze(frame) }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analyzer)
                provider = cameraProvider
            } catch (error: Exception) {
                fail("无法启动后置相机")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(frame: ImageProxy) {
        val codes = try {
            readFrame(frame)
        } catch (_: Exception) {
            emptySet()
        } finally {
            frame.close()
        }
        if (codes.isEmpty() || finished) return
        runOnUiThread {
            if (finished || isFinishing || isDestroyed) return@runOnUiThread
            if (codes.size == 1) {
                finished = true
                setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, codes.single()))
                finish()
            } else {
                statusView?.text = "识别到多个二维码，请只保留一个"
            }
        }
    }

    /** ML Kit first, as the versions before the MyGo port did; ZXing on the Y plane when it finds nothing. */
    private fun readFrame(frame: ImageProxy): Set<String> {
        val rotation = frame.imageInfo.rotationDegrees
        val region = lumaRegion(frame)
        val media = frame.image
        val detector = scanner
        if (media != null && detector != null) {
            val codes = mlKitCodes(detector, InputImage.fromMediaImage(media, rotation))
            if (codes != null && codes.isNotEmpty()) return codes
        }
        return region?.let { QrFrameDecoder.decode(it, rotation) } ?: emptySet()
    }

    /** The Y plane of [frame] as it comes, rows padded to the row stride, with the frame's crop rectangle. */
    private fun lumaRegion(frame: ImageProxy): LumaRegion? {
        val plane = frame.planes[0]
        val crop = frame.cropRect
        if (plane.pixelStride != 1 || crop.width() <= 0 || crop.height() <= 0) return null
        val buffer = plane.buffer
        val pixels = ByteArray(buffer.remaining())
        buffer.get(pixels)
        return LumaRegion(pixels, plane.rowStride, crop.left, crop.top, crop.width(), crop.height())
    }

    private fun fail(message: String) {
        if (finished) return
        finished = true
        setResult(RESULT_CANCELED, Intent().putExtra(FAILURE, message))
        finish()
    }

    override fun onDestroy() {
        finished = true
        analysis?.clearAnalyzer()
        provider?.unbindAll()
        scanner?.close()
        executor.shutdown()
        super.onDestroy()
    }
}
