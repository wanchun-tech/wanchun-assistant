package com.piliang.batch

import android.app.Application
import android.net.Uri
import android.graphics.Bitmap
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.piliang.batch.shared.OfflineSlot
import com.piliang.batch.shared.OfflineTable
import com.piliang.batch.shared.extractDeviceId
import com.piliang.batch.shared.label
import com.piliang.batch.shared.withAssignment
import com.piliang.batch.shared.withoutLastAssignment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class OfflineUiState(
    val tables: List<OfflineTable> = emptyList(),
    val currentId: String = "",
    val busy: Boolean = false,
    val cameraEnabled: Boolean = false,
    val scannedId: String = "",
    val scannedRaw: String = "",
    val message: String = "",
    val error: Boolean = false,
) {
    val current: OfflineTable? get() = tables.firstOrNull { it.id == currentId }
    val next: OfflineSlot? get() = current?.nextSlot
    val filled: Int get() = current?.filledCount ?: 0
    val total: Int get() = current?.slots?.size ?: 0
}

class OfflineViewModel(application: Application) : AndroidViewModel(application) {
    private val store = OfflineTableStore(application)
    private val prefs = application.getSharedPreferences("offline_batch", 0)
    private val _state = MutableStateFlow(OfflineUiState())
    val state: StateFlow<OfflineUiState> = _state.asStateFlow()

    /** 导出完成、待调起系统分享面板的文件。 */
    private val _shareFile = MutableSharedFlow<File>(extraBufferCapacity = 1)
    val shareFile: SharedFlow<File> = _shareFile.asSharedFlow()

    init {
        val tables = store.load()
        val savedId = prefs.getString("current_id", "").orEmpty()
        val selected = tables.firstOrNull { it.id == savedId } ?: tables.firstOrNull()
        _state.value = OfflineUiState(tables = tables, currentId = selected?.id.orEmpty())
    }

    fun importTable(uri: Uri) = addTable("导入") { store.import(uri) }

    internal fun createTable(draft: TableDraft) = addTable("创建") { store.create(draft) }

    private fun addTable(action: String, operation: () -> OfflineTable) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = false) }
        viewModelScope.launch {
            try {
                val table = withContext(Dispatchers.IO) { operation() }
                val tables = _state.value.tables + table
                withContext(Dispatchers.IO) {
                    try {
                        store.save(tables)
                    } catch (error: Exception) {
                        store.delete(table)
                        throw error
                    }
                }
                prefs.edit().putString("current_id", table.id).apply()
                _state.update {
                    it.copy(
                        tables = tables,
                        currentId = table.id,
                        busy = false,
                        cameraEnabled = false,
                        scannedId = "",
                        scannedRaw = "",
                        message = "已$action ${table.name}，共 ${table.slots.size} 个位置",
                        error = false,
                    )
                }
            } catch (error: Exception) {
                _state.update {
                    it.copy(busy = false, message = error.message ?: "${action}失败", error = true)
                }
            }
        }
    }

    fun selectTable(id: String) {
        if (_state.value.busy || id == _state.value.currentId) return
        prefs.edit().putString("current_id", id).apply()
        _state.update {
            it.copy(
                currentId = id,
                cameraEnabled = false,
                scannedId = "",
                scannedRaw = "",
                message = "已切换表格",
                error = false,
            )
        }
    }

    fun onBarcode(raw: String) {
        val current = _state.value
        val table = current.current ?: return
        if (current.busy || current.scannedId.isNotBlank()) return
        val deviceId = extractDeviceId(raw)
        if (deviceId.isBlank()) return
        val existing = table.slots.firstOrNull { it.deviceId == deviceId }
        if (existing != null) {
            _state.update {
                it.copy(message = "该设备已在当前表登记：${existing.label()}", error = true, scannedId = "", scannedRaw = "")
            }
            return
        }
        _state.update {
            it.copy(scannedId = deviceId, scannedRaw = raw, message = "已识别，请核对后确认", error = false)
        }
    }

    fun scanPhoto(bitmap: Bitmap) {
        if (_state.value.busy || _state.value.next == null) return
        _state.update { it.copy(busy = true, cameraEnabled = false, scannedId = "", scannedRaw = "") }
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
        scanner.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
            scanner.close()
            val codes = if (task.isSuccessful) task.result.mapNotNull { it.rawValue }.distinct() else emptyList()
            _state.update { it.copy(busy = false) }
            if (codes.size == 1) onBarcode(codes.single())
            else _state.update {
                val message = if (codes.isEmpty()) "未识别到二维码，请靠近重拍" else "照片中有多个二维码，请对准一台设备重拍"
                it.copy(message = message, error = true)
            }
        }
    }

    fun editScannedId(value: String) {
        _state.update { it.copy(scannedId = value) }
    }

    fun clearScan() {
        _state.update { it.copy(scannedId = "", scannedRaw = "", message = "", error = false) }
    }

    fun setCamera(enabled: Boolean) {
        _state.update { it.copy(cameraEnabled = enabled) }
    }

    fun confirm() {
        val current = _state.value
        val table = current.current ?: return
        if (current.busy) return
        val next = table.nextSlot ?: return
        val deviceId = current.scannedId.trim()
        if (deviceId.isBlank()) return
        if (deviceId.length > 2048 || deviceId.any { it.code < 32 && it !in "\t\r\n" }) {
            _state.update { it.copy(message = "设备 ID 最多 2048 字且不能含无效控制字符", error = true) }
            return
        }
        if (table.slots.any { it.deviceId == deviceId }) {
            _state.update { it.copy(message = "该设备已经在当前表中", error = true) }
            return
        }
        val updated = table.withAssignment(next.row, deviceId, current.scannedRaw.ifBlank { deviceId }, System.currentTimeMillis())
        persistCurrent(updated, message = "已填入 ${next.label()}")
    }

    fun undoLast() {
        if (_state.value.busy) return
        val table = _state.value.current ?: return
        val last = table.slots.filter { it.deviceId.isNotBlank() && it.createdAt > 0 }.maxByOrNull { it.createdAt } ?: return
        val updated = table.withoutLastAssignment()
        persistCurrent(updated, message = "已撤销 ${last.label()} 的登记")
    }

    fun exportTable(uri: Uri) {
        val table = _state.value.current ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = false) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.export(table, uri) }
                _state.update { it.copy(busy = false, message = "已导出 ${table.name}", error = false) }
            } catch (error: Exception) {
                _state.update { it.copy(busy = false, message = error.message ?: "导出失败", error = true) }
            }
        }
    }

    /** 导出到缓存后调起系统分享面板（微信、邮件、文件管理器等）。 */
    fun shareTable() {
        val table = _state.value.current ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = false, message = "") }
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { store.exportToCache(table) }
                _state.update { it.copy(busy = false, message = "已生成 ${file.name}，选择分享方式", error = false) }
                _shareFile.emit(file)
            } catch (error: Exception) {
                _state.update { it.copy(busy = false, message = error.message ?: "导出失败，请重试", error = true) }
            }
        }
    }

    fun deleteCurrentTable() {
        val table = _state.value.current ?: return
        val remaining = _state.value.tables.filterNot { it.id == table.id }
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    store.save(remaining)
                    store.delete(table)
                }
                val next = remaining.firstOrNull()
                prefs.edit().putString("current_id", next?.id.orEmpty()).apply()
                _state.update {
                    it.copy(
                        tables = remaining,
                        currentId = next?.id.orEmpty(),
                        busy = false,
                        cameraEnabled = false,
                        scannedId = "",
                        scannedRaw = "",
                        message = "已从手机删除 ${table.name}",
                        error = false,
                    )
                }
            } catch (error: Exception) {
                _state.update { it.copy(busy = false, message = "删除失败，请重试", error = true) }
            }
        }
    }

    private fun persistCurrent(updated: OfflineTable, message: String) {
        val tables = _state.value.tables.map { if (it.id == updated.id) updated else it }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.save(tables) }
                _state.update {
                    it.copy(tables = tables, busy = false, scannedId = "", scannedRaw = "", message = message, error = false)
                }
            } catch (error: Exception) {
                _state.update { it.copy(busy = false, message = "保存失败，请重试", error = true) }
            }
        }
    }
}
