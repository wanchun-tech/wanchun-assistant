package dev.mygo

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

private const val REPLY_TEXT = "text"

private fun qrScanner(): BarcodeScanner = BarcodeScanning.getClient(
    BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
)

/** The non-blank texts of the codes ML Kit found in [image], or null when it could not read it. */
private fun mlKitCodes(scanner: BarcodeScanner, image: InputImage): Set<String>? = try {
    Tasks.await(scanner.process(image), 10, TimeUnit.SECONDS)
        .mapNotNull { it.rawValue?.trim()?.takeIf(String::isNotEmpty) }
        .toSet()
} catch (_: Exception) {
    null
}

class WanchunPreviewScanner : MyGoPlugin {
    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        when (method) {
            "scanImage" -> pickImage(reply)
            "scanCameraPhoto" -> scanCameraPhoto(args.optString("path"), reply)
            "requestCameraAccess" -> requestCameraAccess(reply)
            else -> reply.failure(PluginFailure("NoMethod", method))
        }
    }

    // beta.6 exposes neither permission denial nor startup errors from its
    // camera view. Preflight permission and hardware before creating it in Go.
    private fun requestCameraAccess(reply: PluginReply) {
        val activity = PluginHost.activity
        if (activity == null || !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)) {
            reply.failure(PluginFailure("CameraUnavailable", "未找到可用的后置相机"))
            return
        }
        PluginHost.requestPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
            if (granted) reply.success(null)
            else reply.failure(PluginFailure("CameraPermissionDenied", "请在系统设置中允许使用相机"))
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
                            replyCodes(imageCodes(activity, resolver, uri), reply, "图片中")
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

    private fun scanCameraPhoto(path: String, reply: PluginReply) {
        Thread {
            try {
                val context = PluginHost.context
                val file = File(path)
                // The official Android camera writes cacheDir/<nanoTime>.jpg.
                require(file.isAbsolute && file.name.matches(Regex("-?[0-9]+[.]jpg")))
                val expected = File(context.cacheDir.canonicalFile, file.name)
                require(file.canonicalFile == expected)
                val codes = try {
                    require(expected.isFile)
                    imageCodes(context, context.contentResolver, Uri.fromFile(expected))
                } finally {
                    expected.delete()
                }
                replyCodes(codes, reply, "照片中")
            } catch (_: Exception) {
                reply.failure(PluginFailure("ImageReadFailed", "无法读取相机照片"))
            }
        }.start()
    }

    private fun replyCodes(codes: Set<String>, reply: PluginReply, source: String) {
        when (codes.size) {
            1 -> reply.success(JSONObject().put(REPLY_TEXT, codes.single()))
            0 -> reply.failure(PluginFailure("NoCode", "${source}未识别到二维码"))
            else -> reply.failure(PluginFailure("MultipleCodes", "${source}有多个二维码，请只保留一个"))
        }
    }

    private fun imageCodes(context: android.content.Context, resolver: android.content.ContentResolver, uri: Uri): Set<String> {
        val scanner = qrScanner()
        try {
            // ML Kit reads the file as it is, with whatever orientation it has.
            val image = try {
                InputImage.fromFilePath(context, uri)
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
            return QrImageDecoder.decodeRgb(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }
}
