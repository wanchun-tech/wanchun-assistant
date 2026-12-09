package dev.mygo

import android.app.Activity
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException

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
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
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
                    resolver.openFileDescriptor(uri, "wt") ?: throw IOException("empty descriptor")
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
}
