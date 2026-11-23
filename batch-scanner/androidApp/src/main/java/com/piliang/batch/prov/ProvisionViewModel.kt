package com.piliang.batch.prov

import android.app.Application
import android.bluetooth.BluetoothDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class TaskStatus(val text: String) {
    WAITING("等待"),
    NOT_FOUND("未扫到"),
    RUNNING("配网中"),
    SUCCESS("成功"),
    FAILED("失败"),
}

data class ProvisionTask(
    val code: String,
    val location: DeviceLocation?,
    val status: TaskStatus = TaskStatus.WAITING,
    val message: String = "",
    val attempts: Int = 0,
    val device: BluetoothDevice? = null,
) {
    val label: String get() = location?.taskLabel ?: code
    val statusText: String
        get() = if (status == TaskStatus.WAITING && device != null) "待配网" else status.text
}

data class ScanEntry(
    val name: String,
    val rssi: Int,
    val device: BluetoothDevice,
    val location: DeviceLocation?,
    val status: TaskStatus = TaskStatus.WAITING,
    val message: String = "",
) {
    val positionLabel: String get() = location?.fullLabel ?: "清单外设备"
    val statusText: String
        get() = when (status) {
            TaskStatus.WAITING -> "待配网"
            TaskStatus.RUNNING -> "配网中"
            TaskStatus.SUCCESS -> "成功"
            TaskStatus.FAILED -> "失败"
            TaskStatus.NOT_FOUND -> "未找到"
        }
}

data class ProvisionUiState(
    val ssid: String = "",
    val password: String = "",
    val listText: String = "",
    val tasks: List<ProvisionTask> = emptyList(),
    val scanned: List<ScanEntry> = emptyList(),
    val scanning: Boolean = false,
    val running: Boolean = false,
    val concurrency: Int = 5,
    val retryOnce: Boolean = true,
    val kindFilter: HicarayKind? = null,
    val floorFilter: String? = null,
    val roomFilter: String? = null,
    val log: List<String> = emptyList(),
    val message: String = "",
    val error: Boolean = false,
    val lastBatchFromScan: Boolean = false,
    val provisionedAt: Map<String, Long> = emptyMap(),
    val history: List<ProvisionRecord> = emptyList(),
    val pendingSingle: ScanEntry? = null,
    /** 扫描到的 WiFi 名称；非 null 时界面弹出选择框。 */
    val wifiOptions: List<String>? = null,
    val wifiScanning: Boolean = false,
) {
    /** 扫描列表：清单内的按楼层→房间→床位→型号排，清单外的放最后。 */
    val sortedScanned: List<ScanEntry>
        get() = scanned.sortedWith(
            compareBy<ScanEntry> { it.location?.sortKey ?: "zzz" }.thenBy { it.name },
        )

    val visibleEntries: List<ScanEntry>
        get() {
            val hasFilter = kindFilter != null || floorFilter != null || roomFilter != null
            if (!hasFilter) return sortedScanned
            return sortedScanned.filter { entry ->
                val location = entry.location ?: return@filter false
                (kindFilter == null || location.kind == kindFilter) &&
                    (floorFilter == null || location.floor == floorFilter) &&
                    (roomFilter == null || location.room == roomFilter)
            }
        }

    val pendingFromScan: List<ScanEntry>
        get() = visibleEntries
            .filter { it.status != TaskStatus.SUCCESS && it.status != TaskStatus.RUNNING }
            .filter { provisionedAt[it.name] == null }

    val batchButtonLabel: String
        get() {
            if (tasks.isEmpty() || lastBatchFromScan) {
                val count = pendingFromScan.take(concurrency).size
                if (count > 0) return "开始批量配网（扫描列表前 $count 台）"
            }
            return "开始批量配网"
        }

    val roomsOfFloor: List<RoomDevices>
        get() = kFloorDevices.firstOrNull { it.name == floorFilter }?.rooms.orEmpty()

    val successCount: Int get() = tasks.count { it.status == TaskStatus.SUCCESS }
    val failedCount: Int get() = tasks.count { it.status == TaskStatus.FAILED }
    val missingCount: Int get() = tasks.count { it.status == TaskStatus.NOT_FOUND }
}

class ProvisionViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = ProvisionPrefs(application)
    private val historyStore = ProvisionHistoryStore(application)
    private val scanner = BleScanner(application)
    private val wifiScanner = WifiScanner(application)

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(
        ProvisionUiState(
            ssid = prefs.ssid,
            password = prefs.password,
            concurrency = prefs.concurrency,
            retryOnce = prefs.retryOnce,
            provisionedAt = successTimes(historyStore.load()),
        ),
    )
    val state: kotlinx.coroutines.flow.StateFlow<ProvisionUiState> = _state

    private fun update(block: (ProvisionUiState) -> ProvisionUiState) {
        _state.value = block(_state.value)
    }

    private fun successTimes(records: List<ProvisionRecord>): Map<String, Long> =
        records.filter { it.ok }.associate { it.c to it.t }

    // ---------- WiFi 与清单 ----------

    fun setSsid(value: String) {
        prefs.ssid = value
        update { it.copy(ssid = value) }
    }

    fun setPassword(value: String) {
        prefs.password = value
        update { it.copy(password = value) }
    }

    fun clearWifi() {
        prefs.clearWifi()
        update { it.copy(ssid = "", password = "") }
    }

    /** 搜索周围 WiFi 名称，成功后由界面弹出列表点选。 */
    fun scanWifi() {
        if (_state.value.wifiScanning) return
        viewModelScope.launch {
            update { it.copy(wifiScanning = true, error = false) }
            try {
                val names = wifiScanner.scan()
                update { it.copy(wifiScanning = false, wifiOptions = names.takeIf { list -> list.isNotEmpty() }) }
                if (names.isEmpty()) {
                    showMessage("没搜到 WiFi：确认系统定位服务已开启、手机 WiFi 已打开；也可以手动输入名称", error = true)
                }
            } catch (error: Exception) {
                update { it.copy(wifiScanning = false) }
                showMessage(error.message ?: "搜索 WiFi 失败", error = true)
            }
        }
    }

    fun dismissWifiOptions() = update { it.copy(wifiOptions = null) }

    fun pickWifi(name: String) {
        setSsid(name)
        update { it.copy(wifiOptions = null) }
    }

    fun setListText(value: String) {
        update { it.copy(listText = value) }
    }

    fun setConcurrency(value: Int) {
        val value2 = value.coerceIn(1, 5)
        prefs.concurrency = value2
        update { it.copy(concurrency = value2) }
    }

    fun setRetryOnce(value: Boolean) {
        prefs.retryOnce = value
        update { it.copy(retryOnce = value) }
    }

    /** 把清单框里的编码载入为任务。 */
    fun loadList() {
        val codes = parseCodes(_state.value.listText)
        val tasks = codes.map { ProvisionTask(it, lookupDevice(it)) }
        val known = tasks.count { it.location != null }
        update { it.copy(tasks = tasks, lastBatchFromScan = false) }
        appendLog("清单载入 ${codes.size} 台，其中 $known 台能对上楼层/房间/床位号")
    }

    /** 载入内置清单（整层 / 单间 / 某类设备）。 */
    fun loadCodes(codes: List<String>, title: String) {
        update { it.copy(listText = codes.joinToString("\n")) }
        loadList()
        appendLog("已载入内置清单：$title（${codes.size} 台）")
    }

    fun clearFilters() {
        update { it.copy(kindFilter = null, floorFilter = null, roomFilter = null) }
    }

    fun setKindFilter(kind: HicarayKind?) = update { it.copy(kindFilter = kind) }
    fun setFloorFilter(floor: String?) = update { it.copy(floorFilter = floor, roomFilter = null) }
    fun setRoomFilter(room: String?) = update { it.copy(roomFilter = room) }

    // ---------- 扫描 ----------

    fun startScan() {
        if (_state.value.scanning) return
        if (!scanner.isBluetoothEnabled()) {
            message("手机蓝牙没开，先打开蓝牙再扫描", error = true)
            return
        }
        viewModelScope.launch { doScan() }
    }

    private suspend fun doScan() {
        update { it.copy(scanning = true, scanned = emptyList()) }
        appendLog("开始扫描（约 20 秒），未配网的设备会自动广播…")
        try {
            scanner.scan(SCAN_MS) { hit ->
                if (!isHicarayDevice(hit.name)) return@scan
                val location = lookupDevice(hit.name)
                update { current ->
                    val existing = current.scanned.firstOrNull { it.name == hit.name }
                    val entry = if (existing == null) {
                        ScanEntry(hit.name, hit.rssi, hit.device, location)
                    } else {
                        existing.copy(rssi = hit.rssi, device = hit.device, location = location ?: existing.location)
                    }
                    current.copy(
                        scanned = current.scanned.filterNot { it.name == hit.name } + entry,
                    )
                }
            }
        } catch (error: Exception) {
            message(error.message ?: "扫描失败", error = true)
        } finally {
            update { it.copy(scanning = false) }
            val count = _state.value.scanned.size
            val known = _state.value.scanned.count { it.location != null }
            appendLog("扫描结束：发现 $count 台希卡立设备，其中 $known 台在清单里，${count - known} 台清单外")
        }
    }

    // ---------- 单台 ----------

    /** 点扫描列表里的一台：已配过的先让界面确认，再进 [provisionSingle]。 */
    fun requestSingle(entry: ScanEntry) {
        if (_state.value.running) return
        if (_state.value.ssid.isBlank()) {
            appendLog("请先填写 WiFi 名称，再给单台设备配网")
            return
        }
        val lastOk = _state.value.provisionedAt[entry.name]
        if (lastOk != null) {
            update { it.copy(pendingSingle = entry.copy(message = formatTime(lastOk))) }
        } else {
            provisionSingle(entry)
        }
    }

    fun cancelSingleConfirm() = update { it.copy(pendingSingle = null) }

    fun confirmSingleAgain() {
        val entry = _state.value.pendingSingle ?: return
        update { it.copy(pendingSingle = null) }
        provisionSingle(entry)
    }

    private fun provisionSingle(entry: ScanEntry) {
        viewModelScope.launch {
            updateEntry(entry.name) { it.copy(status = TaskStatus.RUNNING, message = "") }
            update { it.copy(running = true) }
            appendLog("▶ 单台配网：${entry.location?.shortLabel ?: entry.name}（${entry.name}）")
            val run = runProvision(entry.device, entry.name)
            finishRun(entry.name, entry.location?.taskLabel ?: entry.name, run)
            update { it.copy(running = false) }
            appendLog("${if (run.first.success) "✔" else "✘"} ${entry.location?.shortLabel ?: entry.name} ${run.first.message}")
        }
    }

    // ---------- 批量 ----------

    fun runBatch() {
        val snapshot = _state.value
        if (snapshot.running || snapshot.scanning) return
        if (snapshot.ssid.isBlank()) {
            message("请先填写 WiFi 名称（2.4G 频段）", error = true)
            return
        }
        viewModelScope.launch { doBatch() }
    }

    private suspend fun doBatch() {
        // 清单为空，或上一批是从扫描列表临时挑的 → 重新准备队列
        if (_state.value.tasks.isEmpty() || _state.value.lastBatchFromScan) {
            val codes = parseCodes(_state.value.listText)
            if (codes.isNotEmpty()) {
                val tasks = codes.map { ProvisionTask(it, lookupDevice(it)) }
                update { it.copy(tasks = tasks, lastBatchFromScan = false) }
                appendLog("清单载入 ${codes.size} 台")
            } else {
                if (_state.value.scanned.isEmpty()) {
                    doScan()
                    if (_state.value.scanned.isEmpty()) {
                        appendLog("没扫到任何希卡立设备，确认设备处于配网模式（未配网会自动广播）")
                        return
                    }
                }
                val concurrency = _state.value.concurrency
                val picked = _state.value.pendingFromScan.take(concurrency)
                if (picked.isEmpty()) {
                    appendLog("扫描列表里没有待配网的设备了（都已配过或本次已成功）")
                    return
                }
                val tasks = picked.map { ProvisionTask(it.name, it.location, device = it.device) }
                update { it.copy(tasks = tasks, lastBatchFromScan = true) }
                appendLog(
                    "从扫描列表取前 ${picked.size} 台（并发 $concurrency）：" +
                        picked.joinToString("、") { it.location?.taskLabel ?: it.name },
                )
            }
        }

        // 按清单匹配已扫到的设备
        update { current ->
            current.copy(
                tasks = current.tasks.map { task ->
                    val entry = matchScanned(task.code)
                    if (entry == null) {
                        if (task.status == TaskStatus.WAITING || task.status == TaskStatus.NOT_FOUND) {
                            task.copy(status = TaskStatus.NOT_FOUND, message = "蓝牙没扫到，确认通电且在配网模式", device = null)
                        } else {
                            task.copy(device = null)
                        }
                    } else {
                        task.copy(
                            device = entry.device,
                            status = if (task.status == TaskStatus.WAITING || task.status == TaskStatus.NOT_FOUND) TaskStatus.WAITING else task.status,
                            message = if (task.status == TaskStatus.NOT_FOUND) "" else task.message,
                        )
                    }
                },
            )
        }

        val queue = _state.value.tasks.filter { it.device != null }
        if (queue.isEmpty()) {
            appendLog("清单里的设备一台都没扫到")
            return
        }

        update { it.copy(running = true) }
        val concurrency = _state.value.concurrency.coerceIn(1, 5)
        appendLog("开始批量配网：${queue.size} 台，并发 $concurrency")
        val index = AtomicInteger(0)
        coroutineScope {
            repeat(minOf(concurrency, queue.size)) {
                launch {
                    while (true) {
                        val i = index.getAndIncrement()
                        val task = queue.getOrNull(i) ?: break
                        provisionTask(task)
                    }
                }
            }
        }
        update { it.copy(running = false) }
        val current = _state.value
        appendLog("批量配网结束：成功 ${current.successCount}，失败 ${current.failedCount}，未扫到 ${current.missingCount}")
    }

    private suspend fun provisionTask(task: ProvisionTask) {
        val device = task.device ?: return
        updateTask(task.code) { it.copy(status = TaskStatus.RUNNING, message = "", attempts = it.attempts + 1) }
        appendLog("▶ ${task.label}（${task.code}）开始")
        val run = runProvision(device, task.code)
        finishRun(task.code, task.label, run)
        appendLog("${if (run.first.success) "✔" else "✘"} ${task.label} ${run.first.message}")
    }

    /** 一次会话 + 可选失败重试；返回结果与实际尝试次数。 */
    private suspend fun runProvision(device: BluetoothDevice, code: String): Pair<ProvisionOutcome, Int> {
        val ssid = _state.value.ssid.trim()
        val password = _state.value.password
        suspend fun once(): ProvisionOutcome = BlufiSession(
            context = getApplication(),
            device = device,
            ssid = ssid,
            password = password,
            onLog = { line -> appendLog("  $code: $line") },
        ).run()

        val first = once()
        if (!first.success && _state.value.retryOnce) {
            appendLog("  $code: 第 1 次失败（${first.message}），重试一次")
            delay(1200)
            return once() to 2
        }
        return first to 1
    }

    /** 收尾：更新任务/扫描列表状态、写配网记录、刷新「已配过」。 */
    private fun finishRun(code: String, label: String, run: Pair<ProvisionOutcome, Int>) {
        val (outcome, attempts) = run
        val status = if (outcome.success) TaskStatus.SUCCESS else TaskStatus.FAILED
        updateTask(code) { it.copy(status = status, message = outcome.message) }
        updateEntry(code) { it.copy(status = status, message = outcome.message) }
        val record = ProvisionRecord(
            t = System.currentTimeMillis(),
            c = code,
            l = label,
            ok = outcome.success,
            m = outcome.message,
            s = _state.value.ssid.trim(),
            a = attempts,
        )
        val history = historyStore.add(record)
        update {
            it.copy(
                history = history,
                provisionedAt = if (outcome.success) it.provisionedAt + (code to record.t) else it.provisionedAt,
            )
        }
    }

    private fun updateTask(code: String, block: (ProvisionTask) -> ProvisionTask) {
        update { current ->
            current.copy(tasks = current.tasks.map { if (it.code == code) block(it) else it })
        }
    }

    private fun updateEntry(name: String, block: (ScanEntry) -> ScanEntry) {
        update { current ->
            val exists = current.scanned.any { it.name == name }
            if (!exists) current
            else current.copy(scanned = current.scanned.map { if (it.name == name) block(it) else it })
        }
    }

    private fun matchScanned(code: String): ScanEntry? {
        val target = code.trim().uppercase()
        val flat = target.replace("_", "").replace("-", "")
        return _state.value.scanned.firstOrNull { it.name.uppercase() == target }
            ?: _state.value.scanned.firstOrNull {
                it.name.uppercase().replace("_", "").replace("-", "") == flat
            }
    }

    // ---------- 记录与报告 ----------

    fun loadHistory() = update { it.copy(history = historyStore.load()) }

    fun clearHistory() {
        historyStore.clear()
        update { it.copy(history = emptyList(), provisionedAt = emptyMap()) }
    }

    /** 复制用：编码 / 位置 / 状态 / 说明 四列，直接贴回表格。 */
    fun report(): String {
        val current = _state.value
        val builder = StringBuilder()
        builder.appendLine("希卡立批量配网结果  ${formatTime(System.currentTimeMillis())}")
        builder.appendLine("WiFi：${current.ssid.trim()}")
        for (task in current.tasks) {
            builder.append(task.code).append('\t')
                .append(task.location?.taskLabel.orEmpty()).append('\t')
                .append(task.statusText).append('\t')
                .append(task.message).append('\n')
        }
        return builder.toString()
    }

    /** 配网记录复制用：时间 / 位置 / 编码 / 结果 / 说明 / WiFi 六列。 */
    fun historyReport(): String {
        val builder = StringBuilder()
        for (record in _state.value.history) {
            builder.append(formatTime(record.t)).append('\t')
                .append(record.l).append('\t')
                .append(record.c).append('\t')
                .append(if (record.ok) "成功" else "失败").append('\t')
                .append(record.m).append('\t')
                .append(record.s).append('\n')
        }
        return builder.toString()
    }

    fun showMessage(text: String, error: Boolean = false) = message(text, error)

    private fun message(text: String, error: Boolean = false) {
        update { it.copy(message = text, error = error) }
    }

    fun clearMessage() = update { it.copy(message = "") }

    private fun appendLog(line: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        update { current ->
            val log = (current.log + "[$stamp] $line").takeLast(300)
            current.copy(log = log)
        }
    }

    private fun formatTime(millis: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(millis))

    companion object {
        const val SCAN_MS = 20_000L

        /** 从粘贴文本里提取设备编码：支持整列「房间号 TAB 编码」。 */
        fun parseCodes(text: String): List<String> {
            val out = LinkedHashSet<String>()
            for (raw in text.split(Regex("[\\r\\n,，;；]+"))) {
                var value = raw.trim()
                if (value.isEmpty()) continue
                // 允许粘贴「房间号<TAB>编码」这种两列：只取最后一段（编码）
                val parts = value.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (parts.size > 1) value = parts.last()
                if (value.isNotEmpty()) out.add(value)
            }
            return out.toList()
        }
    }
}
