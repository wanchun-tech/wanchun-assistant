package dev.mygo

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentResolver
import android.content.ContentUris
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
        if (method != "saveWorkbook" && method != "pickSavedWorkbook") {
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
        if (method == "pickSavedWorkbook") {
            if (Build.VERSION.SDK_INT < 29) {
                reply.failure(PluginFailure("Unsupported", "此 Android 版本请使用「导入 Excel」"))
            } else {
                pickSavedWorkbook(activity, source, args.optLong("limit"), reply)
            }
            return
        }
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

    @androidx.annotation.RequiresApi(29)
    private fun pickSavedWorkbook(activity: Activity, target: File, limit: Long, reply: PluginReply) {
        val resolver = activity.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val id = MediaStore.Downloads._ID
        val name = MediaStore.Downloads.DISPLAY_NAME
        Thread {
            val files = try {
                val filter = "${MediaStore.Downloads.OWNER_PACKAGE_NAME}=? AND ${MediaStore.Downloads.MIME_TYPE}=?"
                resolver.query(collection, arrayOf(id, name), filter, arrayOf(activity.packageName, XLSX), "$id DESC")
                    ?.use { rows ->
                        buildList {
                            while (rows.moveToNext()) add(ContentUris.withAppendedId(collection, rows.getLong(0)) to rows.getString(1))
                        }
                    }.orEmpty()
            } catch (error: Exception) {
                Log.w("WanchunDocuments", "Could not list saved documents", error)
                reply.failure(PluginFailure("ListFailed", "无法读取下载目录中的导出表格"))
                return@Thread
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    reply.success(JSONObject())
                } else if (files.isEmpty()) {
                    reply.failure(PluginFailure("NoExports", "下载目录中没有本应用保存的 XLSX"))
                } else {
                    AlertDialog.Builder(activity)
                        .setTitle("选择本应用保存的 XLSX")
                        .setItems(files.map { it.second }.toTypedArray()) { _, index ->
                            val (uri, fileName) = files[index]
                            Thread {
                                try {
                                    val input = resolver.openInputStream(uri) ?: throw IOException("no Downloads stream")
                                    input.use { stream ->
                                        target.outputStream().buffered().use { output ->
                                            val buffer = ByteArray(8192)
                                            var total = 0L
                                            while (true) {
                                                val count = stream.read(buffer)
                                                if (count < 0) break
                                                total += count
                                                if (total > limit) throw IOException("workbook too large")
                                                output.write(buffer, 0, count)
                                            }
                                        }
                                    }
                                    reply.success(JSONObject().put("name", fileName))
                                } catch (error: Exception) {
                                    Log.w("WanchunDocuments", "Could not read saved document", error)
                                    reply.failure(PluginFailure("ReadFailed", "无法读取导出表格，或表格超过大小限制"))
                                }
                            }.start()
                        }
                        .setNegativeButton("取消") { _, _ -> reply.success(JSONObject()) }
                        .setOnCancelListener { reply.success(JSONObject()) }
                        .show()
                }
            }
        }.start()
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
