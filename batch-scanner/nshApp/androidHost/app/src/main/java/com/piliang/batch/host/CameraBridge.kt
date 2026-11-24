package com.piliang.batch.host

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.longbridge.nsh.NshHostReply
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 相机两件事：
 * - `wanchun.qr` 原生组件：页面里的实时取景框（[QrCameraComponent]）；
 * - `camera.photo`：调系统相机拍一张，再用 ML Kit 本地识别（拍照识别）。
 */
class CameraBridge(private val host: Bridges) {
    private var pendingPhoto: NshHostReply? = null
    private var photoFile: File? = null

    fun registerComponent() {
        host.nshRegisterComponent("wanchun.qr") { context -> QrCameraComponent(context) }
    }

    fun register() {
        host.handle("camera.photo") { _, reply ->
            if (pendingPhoto != null) {
                reply.reject("上一次拍照还没结束")
                return@handle
            }
            if (!host.hasPermission(Manifest.permission.CAMERA)) {
                reply.reject("没有相机权限，请允许摄像头后重试")
                return@handle
            }
            val dir = File(host.activity.cacheDir, "captures").apply { mkdirs() }
            val file = File(dir, "scan-${System.currentTimeMillis()}.jpg")
            val uri: Uri = FileProvider.getUriForFile(
                host.activity,
                "${host.activity.packageName}.fileprovider",
                file,
            )
            pendingPhoto = reply
            photoFile = file
            val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            host.activity.startActivityForResult(intent, REQUEST_PHOTO)
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_PHOTO) return
        val reply = pendingPhoto ?: return
        pendingPhoto = null
        val file = photoFile
        photoFile = null
        if (resultCode != Activity.RESULT_OK || file == null || !file.exists()) {
            file?.delete()
            reply.reject("已取消拍照")
            return
        }
        // 解码 + 识别都不在主线程，识别完回主线程答复。
        host.scope.launch {
            try {
                val values = withContext(Dispatchers.IO) { decode(file) }
                reply.resolve(JsonCoding.encode(values))
            } catch (error: Exception) {
                reply.reject(error.message ?: "识别失败，请靠近设备重拍")
            } finally {
                file.delete()
            }
        }
    }

    private fun decode(file: File): List<String> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
        val bitmap: Bitmap = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: throw IllegalStateException("照片读取失败，请重拍")

        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
        )
        val latch = java.util.concurrent.CountDownLatch(1)
        var values: List<String> = emptyList()
        var failure: Exception? = null
        scanner.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { codes ->
                values = codes.mapNotNull { it.rawValue?.trim() }.filter { it.isNotEmpty() }.distinct()
            }
            .addOnFailureListener { failure = it }
            .addOnCompleteListener {
                scanner.close()
                latch.countDown()
            }
        if (!latch.await(20, java.util.concurrent.TimeUnit.SECONDS)) {
            throw IllegalStateException("识别超时，请靠近设备重拍")
        }
        failure?.let { throw it }
        return values
    }

    fun destroy() {
        pendingPhoto = null
        photoFile?.delete()
        photoFile = null
    }

    private companion object {
        const val REQUEST_PHOTO = 7102
    }
}
