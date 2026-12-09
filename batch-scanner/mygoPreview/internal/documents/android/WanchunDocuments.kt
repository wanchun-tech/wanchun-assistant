package dev.mygo

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException

private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

class WanchunDocuments : MyGoPlugin {
    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        if (method != "saveWorkbook") {
            reply.failure(PluginFailure("UnknownMethod", "未知的文稿操作"))
            return
        }
        val activity = PluginHost.activity
        if (activity == null) {
            reply.failure(PluginFailure("NoActivity", "无法打开系统文件选择器"))
            return
        }
        val resolver = activity.contentResolver
        val source = File(args.optString("path"))
        val size = source.length()
        if (!source.isFile || size <= 0) {
            reply.failure(PluginFailure("NoWorkbook", "导出文件为空或不可读"))
            return
        }
        if (args.optBoolean("downloads")) {
            if (Build.VERSION.SDK_INT < 29) {
                reply.failure(PluginFailure("Unsupported", "此 Android 版本请使用「导出 XLSX」选择保存位置"))
            } else {
                Thread { saveToDownloads(resolver, source, size, reply) }.start()
            }
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(XLSX)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .putExtra(Intent.EXTRA_TITLE, source.name)
        try {
            PluginHost.startForResult(intent) { result, data ->
                if (result != Activity.RESULT_OK) {
                    reply.success(JSONObject())
                    return@startForResult
                }
                val uri = data?.data
                if (uri == null || uri.scheme != "content") {
                    reply.failure(PluginFailure("NoDestination", "系统文件选择器没有返回可写的文件"))
                    return@startForResult
                }
                // Open while handling the Activity result and pass the opened
                // descriptor to the worker. No URI grant is needed after that.
                val descriptor = try {
                    openDestination(resolver, uri, data?.flags ?: 0)
                } catch (error: Exception) {
                    Log.w("WanchunDocuments", "Could not open selected document; flags=${data?.flags}", error)
                    val message = if (Build.VERSION.SDK_INT >= 29 && error is SecurityException) {
                        "系统未允许写入所选文件。可点「保存到下载」重试，所选位置可能留有空文件"
                    } else {
                        "无法写入所选位置，请重新选择保存位置"
                    }
                    reply.failure(PluginFailure("OpenFailed", message))
                    return@startForResult
                }
                Thread {
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                            source.inputStream().use { input ->
                                if (input.copyTo(output) != size) throw IOException("copy length mismatch")
                            }
                        }
                        reply.success(JSONObject().put("uri", uri.toString()))
                    } catch (error: Exception) {
                        Log.w("WanchunDocuments", "Could not write selected document", error)
                        reply.failure(PluginFailure("WriteFailed", "写入 XLSX 失败，目标位置可能留有不完整的文件"))
                    }
                }.start()
            }
        } catch (error: RuntimeException) {
            Log.w("WanchunDocuments", "Could not open document picker", error)
            reply.failure(PluginFailure("PickerUnavailable", "无法打开系统文件选择器"))
        }
    }

    private fun openDestination(resolver: ContentResolver, uri: Uri, flags: Int): ParcelFileDescriptor {
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val persistableWrite = write or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        try {
            return resolver.openFileDescriptor(uri, "wt") ?: throw IOException("empty descriptor")
        } catch (error: SecurityException) {
            if (flags and persistableWrite != persistableWrite) throw error
        }
        val alreadyPersisted = resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        if (!alreadyPersisted) resolver.takePersistableUriPermission(uri, write)
        try {
            return resolver.openFileDescriptor(uri, "wt") ?: throw IOException("empty descriptor")
        } finally {
            if (!alreadyPersisted) runCatching { resolver.releasePersistableUriPermission(uri, write) }
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun saveToDownloads(resolver: ContentResolver, source: File, size: Long, reply: PluginReply) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, XLSX)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        try {
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("no Downloads item")
            try {
                val stream = resolver.openOutputStream(target, "wt") ?: throw IOException("no Downloads stream")
                stream.use { output ->
                    source.inputStream().use { input ->
                        if (input.copyTo(output) != size) throw IOException("copy length mismatch")
                    }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                if (resolver.update(target, values, null, null) != 1) throw IOException("could not publish Downloads item")
            } catch (error: Exception) {
                runCatching { resolver.delete(target, null, null) }
                throw error
            }
            reply.success(JSONObject().put("uri", target.toString()))
        } catch (error: Exception) {
            Log.w("WanchunDocuments", "Could not save to Downloads", error)
            reply.failure(PluginFailure("DownloadFailed", "无法保存到下载，请使用「导出 XLSX」选择其他位置"))
        }
    }
}
