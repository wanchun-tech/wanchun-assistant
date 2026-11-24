package com.piliang.batch.host

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.longbridge.nsh.NshHostReply
import com.piliang.batch.OfflineTableStore
import com.piliang.batch.TableDraft
import com.piliang.batch.NumberingRule
import com.piliang.batch.exportFileName
import com.piliang.batch.shared.OfflineTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 表格的导入 / 创建 / 保存 / 导出 / 分享。
 *
 * 解析、写单元格、打包 xlsx 全部复用 shared 里的 [OfflineTableStore] 与 XlsxWorkbook，
 * TSX 只拿到 slots 和名字，自己管页面状态。
 */
class TableBridge(private val host: Bridges) {
    private val store = OfflineTableStore(host.activity)
    private var pendingImport: NshHostReply? = null
    private var pendingExport: Pair<NshHostReply, OfflineTable>? = null

    fun register() {
        host.handle("tables.load") { _, reply ->
            val tables = store.load()
            reply.resolve(JsonCoding.encode(tables))
        }

        host.handle("tables.import") { _, reply ->
            if (pendingImport != null) {
                reply.reject("上一次选择文件还没结束")
                return@handle
            }
            pendingImport = reply
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf(XLSX_MIME, "application/octet-stream"),
                )
            }
            host.activity.startActivityForResult(intent, REQUEST_IMPORT)
        }

        host.handle("tables.create") { data, reply ->
            val draft = parseDraft((data as? Map<*, *>)?.get("draft"))
            host.scope.launch {
                try {
                    val table = withContext(Dispatchers.IO) { store.create(draft) }
                    reply.resolve(JsonCoding.encode(table))
                } catch (error: Exception) {
                    reply.reject(error.message ?: "创建表格失败")
                }
            }
        }

        host.handle("tables.save") { data, reply ->
            val text = (data as? Map<*, *>)?.get("tables") as? String
            if (text.isNullOrBlank()) {
                reply.reject("缺少表格数据")
                return@handle
            }
            host.scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        store.save(JsonCoding.decode<List<OfflineTable>>(text))
                    }
                    reply.resolve(true)
                } catch (error: Exception) {
                    reply.reject(error.message ?: "保存失败")
                }
            }
        }

        host.handle("tables.delete") { data, reply ->
            val id = (data as? Map<*, *>)?.get("id") as? String
            host.scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val tables = store.load()
                        val table = tables.firstOrNull { it.id == id }
                        if (table != null) {
                            store.save(tables.filterNot { it.id == id })
                            store.delete(table)
                        }
                    }
                    reply.resolve(true)
                } catch (error: Exception) {
                    reply.reject(error.message ?: "删除失败")
                }
            }
        }

        host.handle("tables.export") { data, reply ->
            val id = (data as? Map<*, *>)?.get("id") as? String
            val table = store.load().firstOrNull { it.id == id }
            if (table == null) {
                reply.reject("表格不存在，重新导入后再导出")
                return@handle
            }
            if (pendingExport != null) {
                reply.reject("上一次导出还没结束")
                return@handle
            }
            pendingExport = reply to table
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = XLSX_MIME
                putExtra(Intent.EXTRA_TITLE, exportFileName(table))
            }
            host.activity.startActivityForResult(intent, REQUEST_EXPORT)
        }

        host.handle("tables.share") { data, reply ->
            val id = (data as? Map<*, *>)?.get("id") as? String
            val table = store.load().firstOrNull { it.id == id }
            if (table == null) {
                reply.reject("表格不存在，重新导入后再分享")
                return@handle
            }
            host.scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) { store.exportToCache(table) }
                    share(file)
                    reply.resolve(mapOf("fileName" to file.name))
                } catch (error: Exception) {
                    reply.reject(error.message ?: "导出失败，请重试")
                }
            }
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        when (requestCode) {
            REQUEST_IMPORT -> {
                val reply = pendingImport ?: return
                pendingImport = null
                val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
                if (uri == null) {
                    reply.reject("已取消导入")
                    return
                }
                host.scope.launch {
                    try {
                        val table = withContext(Dispatchers.IO) { store.import(uri) }
                        reply.resolve(JsonCoding.encode(table))
                    } catch (error: Exception) {
                        reply.reject(error.message ?: "导入失败")
                    }
                }
            }

            REQUEST_EXPORT -> {
                val pending = pendingExport ?: return
                pendingExport = null
                val (reply, table) = pending
                val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
                if (uri == null) {
                    reply.reject("已取消导出")
                    return
                }
                host.scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.export(table, uri) }
                        reply.resolve(mapOf("fileName" to exportFileName(table)))
                    } catch (error: Exception) {
                        reply.reject(error.message ?: "导出失败")
                    }
                }
            }
        }
    }

    private fun share(file: File) {
        val activity = host.activity
        val uri: Uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = XLSX_MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            putExtra(Intent.EXTRA_TITLE, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(
            Intent.createChooser(send, "分享 ${file.name}")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    /** TSX 传 JSON 文本，字段缺省时用旧版默认值。 */
    private fun parseDraft(raw: Any?): TableDraft {
        val text = raw as? String ?: throw IllegalArgumentException("缺少表格参数")
        val dto = JsonCoding.decode<DraftDto>(text)
        return TableDraft(
            name = dto.name,
            roomCount = dto.roomCount,
            roomRule = dto.roomRule.toRule(),
            hasBeds = dto.hasBeds,
            bedCount = dto.bedCount,
            bedRule = dto.bedRule.toRule(),
        )
    }

    @kotlinx.serialization.Serializable
    private data class RuleDto(
        val prefix: String = "",
        val start: String = "1",
        val width: String = "2",
        val suffix: String = "",
        val skipFour: Boolean = false,
    ) {
        fun toRule() = NumberingRule(prefix = prefix, start = start, width = width, suffix = suffix, skipFour = skipFour)
    }

    @kotlinx.serialization.Serializable
    private data class DraftDto(
        val name: String = "",
        val roomCount: String = "",
        val roomRule: RuleDto = RuleDto(),
        val hasBeds: Boolean = true,
        val bedCount: String = "2",
        val bedRule: RuleDto = RuleDto(suffix = "床"),
    )

    fun destroy() = Unit

    private companion object {
        const val REQUEST_IMPORT = 7001
        const val REQUEST_EXPORT = 7002
        const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    }
}
