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
import android.os.Process
import android.content.pm.PackageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

class WanchunDocuments : MyGoPlugin {
    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        if (method !in setOf("saveWorkbook", "pickWorkbook", "pickSavedWorkbook")) {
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
        if (method == "pickWorkbook") {
            pickWorkbook(resolver, source, args.optLong("limit"), reply)
            return
        }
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
        if (Build.VERSION.SDK_INT >= 29) {
            saveInFolder(activity, source, size, reply)
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if(source.extension=="wanchun") "application/octet-stream" else XLSX)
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
                    reply.failure(PluginFailure("OpenFailed", "无法写入所选位置，请重新选择保存位置"))
                    return@startForResult
                }
                Thread {
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                            source.inputStream().use { input ->
                                if (input.copyTo(output) != size) throw IOException("copy length mismatch")
                            }
                        }
                        verifySavedWorkbook(resolver, uri, source)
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

    private fun saveInFolder(activity: Activity, source: File, size: Long, reply: PluginReply) {
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or write or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents"))
        val resolver = activity.contentResolver
        try {
            PluginHost.startForResult(intent) { result, data ->
                if (result != Activity.RESULT_OK) {
                    reply.success(JSONObject())
                    return@startForResult
                }
                val tree = data?.data
                if (tree == null || !DocumentsContract.isTreeUri(tree)) {
                    reply.failure(PluginFailure("NoDestination", "系统没有返回可用的文件夹"))
                    return@startForResult
                }
                if (tree.authority == "com.android.providers.downloads.documents") {
                    reply.failure(PluginFailure("DownloadsLocation", "请选择应用内的「保存到下载」"))
                    return@startForResult
                }
                if (activity.checkUriPermission(tree, Process.myPid(), Process.myUid(), write) != PackageManager.PERMISSION_GRANTED) {
                    reply.failure(PluginFailure("OpenFailed", "系统没有授予所选文件夹的写入权限，请选择其他文件夹"))
                    return@startForResult
                }
                Thread {
                    try {
                        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                        val target = DocumentsContract.createDocument(resolver, folder, if (source.extension=="wanchun") "application/octet-stream" else XLSX, source.name)
                            ?: throw IOException("could not create export document")
                        try {
                            val output = resolver.openOutputStream(target, "wt") ?: throw IOException("no document stream")
                            output.use { stream ->
                                source.inputStream().use { input ->
                                    if (input.copyTo(stream) != size) throw IOException("copy length mismatch")
                                }
                            }
                            verifySavedWorkbook(resolver, target, source)
                        } catch (error: Exception) {
                            runCatching { DocumentsContract.deleteDocument(resolver, target) }
                            throw error
                        }
                        reply.success(JSONObject().put("uri", target.toString()))
                    } catch (error: Exception) {
                        Log.w("WanchunDocuments", "Could not export to selected folder", error)
                        reply.failure(PluginFailure("WriteFailed", "无法写入所选文件夹，请选择其他位置"))
                    }
                }.start()
            }
        } catch (error: RuntimeException) {
            Log.w("WanchunDocuments", "Could not open folder picker", error)
            reply.failure(PluginFailure("PickerUnavailable", "无法打开系统文件选择器"))
        }
    }

    private fun pickWorkbook(resolver: ContentResolver, target: File, limit: Long, reply: PluginReply) {
        // Some providers identify Excel files as ZIP or generic binary files.
        // The selected display name and workbook contents are checked in Go.
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        try {
            PluginHost.startForResult(intent) { result, data ->
                val uri = data?.data
                if (result != Activity.RESULT_OK) {
                    reply.success(JSONObject())
                } else if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
                    reply.failure(PluginFailure("NoWorkbook", "系统没有返回可读的表格"))
                } else {
                    readWorkbook(resolver, uri, target, limit, reply)
                }
            }
        } catch (error: RuntimeException) {
            Log.w("WanchunDocuments", "Could not open workbook picker", error)
            reply.failure(PluginFailure("PickerUnavailable", "无法打开系统文件选择器"))
        }
    }

    private fun readWorkbook(
        resolver: ContentResolver, uri: Uri, target: File, limit: Long, reply: PluginReply,
        displayName: String? = null,
    ) {
        Thread {
            try {
                val name = displayName ?: resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                if (name.isNullOrBlank() || !name.endsWith(if (target.extension == "wanchun") ".wanchun" else ".xlsx", ignoreCase = true)) {
                    reply.failure(PluginFailure("InvalidWorkbook", "所选文件类型不匹配"))
                    return@Thread
                }
                val input = resolver.openInputStream(uri) ?: throw IOException("no workbook stream")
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
                reply.success(JSONObject().put("name", name))
            } catch (error: Exception) {
                Log.w("WanchunDocuments", "Could not read workbook", error)
                reply.failure(PluginFailure("ReadFailed", "无法读取表格，或表格超过大小限制"))
            }
        }.start()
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
                            readWorkbook(resolver, uri, target, limit, reply, fileName)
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

    private fun verifySavedWorkbook(resolver: ContentResolver, uri: Uri, source: File) {
        val expectedSize = source.length()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        val expected = source.inputStream().use { input ->
            var count = input.read(buffer)
            while (count >= 0) {
                digest.update(buffer, 0, count)
                count = input.read(buffer)
            }
            digest.digest()
        }
        val stream = resolver.openInputStream(uri) ?: throw IOException("no verification stream")
        stream.use { input ->
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > expectedSize) throw IOException("export size mismatch")
                digest.update(buffer, 0, count)
            }
            if (total != expectedSize || !expected.contentEquals(digest.digest())) {
                throw IOException("export contents mismatch")
            }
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
                verifySavedWorkbook(resolver, target, source)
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
            reply.failure(PluginFailure("DownloadFailed", "无法保存到下载，请选择其他保存位置"))
        }
    }
}
