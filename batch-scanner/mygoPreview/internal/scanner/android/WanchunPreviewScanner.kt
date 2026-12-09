package dev.mygo

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.provider.MediaStore
import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.RGBLuminanceSource
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import org.json.JSONObject
import java.util.concurrent.Executors

private const val EXTRA_TEXT = "qrText"
private const val REPLY_TEXT = "text"
private const val FAILURE = "scanFailure"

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
        val resolver = PluginHost.activity?.contentResolver
        if (resolver == null) {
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
                            val codes = imageCodes(resolver, uri)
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

    private fun imageCodes(resolver: android.content.ContentResolver, uri: Uri): Set<String> {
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
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            return readCodes(QRCodeMultiReader(), BinaryBitmap(HybridBinarizer(source)))
        } finally {
            bitmap.recycle()
        }
    }

}

class WanchunPreviewScanActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var analysis: ImageAnalysis? = null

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
        val camera = ProcessCameraProvider.getInstance(this)
        camera.addListener({
            if (!isFinishing && !isDestroyed) {
                try {
                    val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                    val reader = QRCodeMultiReader()
                    val analyzer = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis = analyzer
                    analyzer.setAnalyzer(executor) { frame ->
                        val codes = frame.use { decode(reader, it) }
                        if (codes.isNotEmpty()) runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                if (codes.size == 1) {
                                    setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, codes.single()))
                                    finish()
                                } else {
                                    status.text = "识别到多个二维码，请只保留一个"
                                }
                            }
                        }
                    }
                    camera.get().bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analyzer)
                } catch (error: Exception) {
                    setResult(RESULT_CANCELED, Intent().putExtra(FAILURE, "无法启动后置相机"))
                    finish()
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun decode(reader: QRCodeMultiReader, frame: ImageProxy): Set<String> {
        val y = frame.planes[0]
        if (y.pixelStride != 1) return emptySet()
        val crop = frame.cropRect
        val width = crop.width()
        val height = crop.height()
        if (width <= 0 || height <= 0) return emptySet()
        val buffer = y.buffer
        val start = buffer.position() + crop.top * y.rowStride + crop.left
        if (start + (height - 1) * y.rowStride + width > buffer.limit()) return emptySet()
        val pixels = ByteArray(width * height)
        for (row in 0 until height) {
            buffer.position(start + row * y.rowStride)
            buffer.get(pixels, row * width, width)
        }
        val source = PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
        return readCodes(reader, BinaryBitmap(HybridBinarizer(source)))
    }

    override fun onDestroy() {
        analysis?.clearAnalyzer()
        executor.shutdown()
        super.onDestroy()
    }
}

private fun readCodes(reader: QRCodeMultiReader, bitmap: BinaryBitmap): Set<String> = try {
    reader.decodeMultiple(bitmap).mapNotNull { it.text?.takeIf(String::isNotBlank) }.toSet()
} catch (_: ReaderException) {
    emptySet()
} finally {
    reader.reset()
}
