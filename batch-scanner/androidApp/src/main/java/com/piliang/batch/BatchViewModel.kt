package com.piliang.batch

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.piliang.batch.shared.BatchRecord
import com.piliang.batch.shared.Placement
import com.piliang.batch.shared.RecordRequest
import com.piliang.batch.shared.StatusResponse
import com.piliang.batch.shared.extractDeviceId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class BatchUiState(
    val serverUrl: String = "http://127.0.0.1:8877",
    val accessKey: String = "",
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val currentFile: String = "",
    val tables: List<String> = emptyList(),
    val count: Int = 0,
    val placement: Placement = Placement(),
    val records: List<BatchRecord> = emptyList(),
    val scannedId: String = "",
    val scannedRaw: String = "",
    val busy: Boolean = false,
    val cameraEnabled: Boolean = false,
    val message: String = "",
    val error: Boolean = false,
    val syncMessage: String = "",
)

class BatchViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("batch_scanner", 0)
    private val api = BatchApi()
    private val _state = MutableStateFlow(
        BatchUiState(
            serverUrl = prefs.getString("server_url", "http://127.0.0.1:8877") ?: "http://127.0.0.1:8877",
            accessKey = prefs.getString("access_key", "").orEmpty(),
        )
    )
    val state: StateFlow<BatchUiState> = _state.asStateFlow()
    private var refreshJob: Job? = null

    init {
        connect(_state.value.serverUrl, _state.value.accessKey)
        viewModelScope.launch {
            while (isActive) {
                delay(5000)
                refresh(silent = true)
            }
        }
    }

    fun connect(serverUrl: String = _state.value.serverUrl, key: String = _state.value.accessKey) {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanKey = key.trim()
        prefs.edit().putString("server_url", cleanUrl).putString("access_key", cleanKey).apply()
        api.configure(cleanUrl, cleanKey)
        _state.update { it.copy(serverUrl = cleanUrl, accessKey = cleanKey, connecting = true, error = false) }
        viewModelScope.launch {
            try {
                val status = api.status()
                applyStatus(status)
                _state.update { it.copy(connected = true, connecting = false, message = "已连接电脑", error = false) }
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        message = error.message ?: "连接失败",
                        error = true,
                    )
                }
            }
        }
    }

    fun refresh(silent: Boolean = false) {
        if (!_state.value.connected) return
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            try {
                applyStatus(api.status())
            } catch (error: Exception) {
                if (!silent) showError(error.message ?: "刷新失败")
                _state.update { it.copy(connected = false) }
            }
        }
    }

    fun selectTable(name: String) {
        val current = _state.value.currentFile
        if (name == current || _state.value.busy) return
        _state.update { it.copy(busy = true, scannedId = "", scannedRaw = "", error = false) }
        viewModelScope.launch {
            try {
                val result = api.selectTable(current, name)
                applyStatus(api.status())
                _state.update { it.copy(busy = false, message = result.message, error = false) }
            } catch (error: Exception) {
                _state.update { it.copy(busy = false) }
                showError(error.message ?: "切换表格失败")
            }
        }
    }

    fun onBarcode(raw: String) {
        val current = _state.value
        if (current.busy || current.scannedId.isNotBlank()) return
        val deviceId = extractDeviceId(raw)
        if (deviceId.isBlank()) return
        _state.update { it.copy(scannedId = deviceId, scannedRaw = raw, message = "已识别，请核对后确认", error = false) }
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

    fun submit() {
        val current = _state.value
        if (current.busy || current.scannedId.isBlank()) return
        val next = current.placement.next
        if (next == null) {
            showError("当前表格已经没有空白位置")
            return
        }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val result = api.submit(
                    RecordRequest(
                        deviceId = current.scannedId.trim(),
                        raw = current.scannedRaw.ifBlank { current.scannedId.trim() },
                        slotKey = next.key,
                        targetFile = current.currentFile,
                    )
                )
                val status = api.status()
                _state.update {
                    it.copy(
                        busy = false,
                        scannedId = "",
                        scannedRaw = "",
                        message = result.message + "。" + result.sync.message,
                        error = !result.sync.ok,
                    )
                }
                applyStatus(status)
            } catch (error: Exception) {
                _state.update { it.copy(busy = false) }
                showError(error.message ?: "登记失败")
                refresh(silent = true)
            }
        }
    }

    private fun applyStatus(status: StatusResponse) {
        _state.update {
            it.copy(
                connected = true,
                currentFile = status.currentFile,
                tables = status.tables,
                count = status.count,
                placement = status.placement,
                records = status.records,
                syncMessage = status.sync.message,
            )
        }
    }

    private fun showError(message: String) {
        _state.update { it.copy(message = message, error = true) }
    }
}
