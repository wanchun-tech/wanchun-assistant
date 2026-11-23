package com.piliang.batch

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import com.piliang.batch.shared.OfflineTable
import java.io.File
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class OfflineTableStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val root = File(context.filesDir, "offline_tables").apply { mkdirs() }
    private val sourceDir = File(root, "sources").apply { mkdirs() }
    private val indexFile = AtomicFile(File(root, "index.json"))

    fun load(): List<OfflineTable> {
        if (!indexFile.baseFile.exists()) return emptyList()
        return try {
            json.decodeFromString(indexFile.readFully().toString(Charsets.UTF_8))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(tables: List<OfflineTable>) {
        val output = indexFile.startWrite()
        try {
            output.write(json.encodeToString(tables).toByteArray(Charsets.UTF_8))
            indexFile.finishWrite(output)
        } catch (error: Exception) {
            indexFile.failWrite(output)
            throw error
        }
    }

    fun import(uri: Uri): OfflineTable = addSource(displayName(uri)) { source ->
        context.contentResolver.openInputStream(uri)?.use { input ->
            source.outputStream().use { output -> input.copyTo(output) }
        } ?: error("无法读取所选文件")
    }

    internal fun create(draft: TableDraft): OfflineTable {
        val layout = draft.prepare()
        return addSource(layout.name) { source -> XlsxWorkbook.create(source, layout) }
    }

    private fun addSource(displayName: String, write: (File) -> Unit): OfflineTable {
        val importedAt = System.currentTimeMillis()
        val id = "$importedAt-${UUID.randomUUID()}"
        val source = File(sourceDir, "$id.xlsx")
        return try {
            write(source)
            XlsxWorkbook.parse(source, id, displayName, importedAt)
        } catch (error: Exception) {
            source.delete()
            throw error
        }
    }

    fun source(table: OfflineTable): File = File(sourceDir, "${table.id}.xlsx")

    fun export(table: OfflineTable, uri: Uri) {
        context.contentResolver.openOutputStream(uri)?.use { output ->
            XlsxWorkbook.export(source(table), table, output)
        } ?: error("无法创建导出文件")
    }

    /** 导出到缓存目录，供系统分享面板直接发送。 */
    fun exportToCache(table: OfflineTable): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - EXPORT_CACHE_DAYS * 24L * 60 * 60 * 1000
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        val file = File(dir, exportFileName(table))
        file.outputStream().use { output -> XlsxWorkbook.export(source(table), table, output) }
        return file
    }

    fun delete(table: OfflineTable) {
        source(table).delete()
    }

    private fun displayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val value = cursor.getString(index)
                    if (!value.isNullOrBlank()) return value
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "批量入库.xlsx"
    }

    private companion object {
        const val EXPORT_CACHE_DAYS = 7L
    }
}
