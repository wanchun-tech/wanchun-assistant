package com.piliang.batch.prov

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.piliang.batch.ErrorRed
import com.piliang.batch.Green
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * 批量配网：给电器室一整层/一整间的希卡立 X1（生命体征）、L4P（跌倒）批量写 WiFi。
 * 数据与设备端协议来自 wanchun-ble-prov（万椿），流程一致：扫描 → 点名 → 逐台 BluFi 配网。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvisionScreen(vm: ProvisionViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showPicker by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) vm.startScan()
        else vm.showMessage("没有蓝牙权限，扫不到设备。请到系统设置里允许「附近的设备」。")
    }

    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) vm.scanWifi()
        else vm.showMessage("没有读取 WiFi 列表的权限，只能手动输入名称")
    }

    fun searchWifi() {
        val needed = requiredWifiPermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) vm.scanWifi() else wifiPermissionLauncher.launch(needed.toTypedArray())
    }

    fun scanWithPermission() {
        val needed = requiredScanPermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) vm.startScan() else permissionLauncher.launch(needed.toTypedArray())
    }

    // 提示统一用 Snackbar，避免消息卡片被列表挤到屏幕外
    LaunchedEffect(state.message) {
        if (state.message.isNotBlank()) {
            snackbarHostState.showSnackbar(state.message)
            vm.clearMessage()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("批量配网", fontWeight = FontWeight.Bold)
                        Text(
                            "万椿设备调试助手 · 希卡立 X1 / L4P 蓝牙配网",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { vm.loadHistory(); showHistory = true }) { Text("记录") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                WifiCard(
                    ssid = state.ssid,
                    password = state.password,
                    passwordVisible = passwordVisible,
                    searching = state.wifiScanning,
                    onSsid = vm::setSsid,
                    onPassword = vm::setPassword,
                    onTogglePassword = { passwordVisible = !passwordVisible },
                    onSearch = ::searchWifi,
                    onClear = vm::clearWifi,
                )
            }
            item {
                ListCard(
                    state = state,
                    onText = vm::setListText,
                    onLoad = vm::loadList,
                    onBuiltIn = { showPicker = true },
                )
            }
            item {
                ScanCard(
                    state = state,
                    onScan = ::scanWithPermission,
                )
            }
            if (state.scanned.isNotEmpty()) {
                item { FilterRow(state, vm) }
                val entries = state.visibleEntries
                if (entries.isEmpty()) {
                    item { Text("这个筛选下没有设备", style = MaterialTheme.typography.bodySmall) }
                }
                items(entries, key = { it.name }) { entry ->
                    ScanRow(entry = entry, enabled = !state.running, onClick = { vm.requestSingle(entry) })
                }
            }
            item {
                BatchCard(
                    state = state,
                    onConcurrency = vm::setConcurrency,
                    onRetry = vm::setRetryOnce,
                    onRun = vm::runBatch,
                    onCopy = {
                        val text = vm.report()
                        copyToClipboard(context, text)
                        vm.showMessage("结果已复制：编码 / 位置 / 状态 / 说明 四列")
                    },
                )
            }
            if (state.log.isNotEmpty()) {
                item { LogCard(state) }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showPicker) {
        BuiltInPickerDialog(
            onDismiss = { showPicker = false },
            onPick = { codes, title ->
                showPicker = false
                vm.loadCodes(codes, title)
            },
        )
    }

    if (showHistory) {
        ProvisionHistoryDialog(
            state = state,
            onDismiss = { showHistory = false },
            onReload = vm::loadHistory,
            onClear = vm::clearHistory,
            onCopy = {
                copyToClipboard(context, vm.historyReport())
                vm.showMessage("配网记录已复制：时间 / 位置 / 编码 / 结果 / 说明 / WiFi 六列")
            },
        )
    }

    state.wifiOptions?.let { names ->
        AlertDialog(
            onDismissRequest = vm::dismissWifiOptions,
            title = { Text("选择 WiFi（${names.size} 个，必须是 2.4G）") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp),
                ) {
                    items(names, key = { it }) { name ->
                        Text(
                            name,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { vm.pickWifi(name) }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = vm::dismissWifiOptions) { Text("手动输入") }
            },
        )
    }

    state.pendingSingle?.let { entry ->
        AlertDialog(
            onDismissRequest = vm::cancelSingleConfirm,
            title = { Text("这台已经配过网") },
            text = {
                Text(
                    "${entry.location?.taskLabel ?: entry.name}\n" +
                        "本机配网记录：${entry.message} 配网成功。\n\n" +
                        "要再配一次吗？已配好的设备通常连不上，真重配请先长按它的配网键 3 秒。",
                )
            },
            confirmButton = { TextButton(onClick = vm::confirmSingleAgain) { Text("仍然配网") } },
            dismissButton = { TextButton(onClick = vm::cancelSingleConfirm) { Text("取消") } },
        )
    }
}

private fun requiredWifiPermissions(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
} else {
    listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

private fun requiredScanPermissions(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
} else {
    listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

private fun copyToClipboard(context: android.content.Context, text: String) {
    val manager = context.getSystemService(android.content.ClipboardManager::class.java)
    manager?.setPrimaryClip(android.content.ClipData.newPlainText("批量配网", text))
}

@Composable
private fun WifiCard(
    ssid: String,
    password: String,
    passwordVisible: Boolean,
    searching: Boolean,
    onSsid: (String) -> Unit,
    onPassword: (String) -> Unit,
    onTogglePassword: () -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("WiFi", fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClear) { Text("清除") }
            }
            OutlinedTextField(
                value = ssid,
                onValueChange = onSsid,
                label = { Text("WiFi 名称（必须是 2.4G 频段）") },
                singleLine = true,
                trailingIcon = {
                    if (searching) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(onClick = onSearch) { Text("搜索") }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPassword,
                label = { Text("WiFi 密码（至少 8 位）") },
                singleLine = true,
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = onTogglePassword) { Text(if (passwordVisible) "隐藏" else "显示") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "填一次就保存在本机，下次自动带出。希卡立模组不支持 5G WiFi。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ListCard(
    state: ProvisionUiState,
    onText: (String) -> Unit,
    onLoad: () -> Unit,
    onBuiltIn: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("设备清单", fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text("${state.tasks.size} 台", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                value = state.listText,
                onValueChange = onText,
                label = { Text("每行一个设备编码，也可粘贴「房间号 + 编码」两列") },
                placeholder = { Text("X1_S01B06N772\nX1_S01B06N773\nL4P_S02B03N466") },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onBuiltIn, enabled = !state.running, modifier = Modifier.weight(1f)) {
                    Text("内置清单")
                }
                Button(
                    onClick = onLoad,
                    enabled = !state.running,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
                ) { Text("载入清单") }
            }
            Text(
                "4G 机型（X1LTE / L4PLTE）不需要 WiFi，会自动跳过。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ScanCard(state: ProvisionUiState, onScan: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("扫描", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onScan,
                    enabled = !state.scanning && !state.running,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
                ) {
                    if (state.scanning) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                        Text("扫描中…")
                    } else {
                        Text("扫描设备（约 20 秒）")
                    }
                }
            }
            Text(
                if (state.scanned.isEmpty()) {
                    "未配网的设备会自动广播；扫到后点某一台可以单独配网。"
                } else {
                    "扫到 ${state.scanned.size} 台，点某一台单独配网，或在下面批量配网。"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun FilterRow(state: ProvisionUiState, vm: ProvisionViewModel) {
    var floorMenu by remember { mutableStateOf(false) }
    var roomMenu by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (state.kindFilter != null || state.floorFilter != null || state.roomFilter != null) {
                    "筛选（${state.visibleEntries.size}/${state.scanned.size}）"
                } else {
                    "扫到的设备（${state.scanned.size}）"
                },
                style = MaterialTheme.typography.labelLarge,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = state.kindFilter == null,
                    onClick = { vm.setKindFilter(null) },
                    label = { Text("全部", style = MaterialTheme.typography.labelSmall) },
                )
                HicarayKind.entries.forEach { kind ->
                    FilterChip(
                        selected = state.kindFilter == kind,
                        onClick = { vm.setKindFilter(if (state.kindFilter == kind) null else kind) },
                        label = { Text(kind.filterLabel, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    AssistChip(
                        onClick = { floorMenu = true },
                        label = { Text(state.floorFilter ?: "楼层", style = MaterialTheme.typography.labelSmall) },
                    )
                    DropdownMenu(expanded = floorMenu, onDismissRequest = { floorMenu = false }) {
                        DropdownMenuItem(text = { Text("全部楼层") }, onClick = {
                            floorMenu = false
                            vm.setFloorFilter(null)
                        })
                        kFloorDevices.forEach { floor ->
                            DropdownMenuItem(
                                text = { Text("${floor.name}（${floor.codes.size} 台）") },
                                onClick = {
                                    floorMenu = false
                                    vm.setFloorFilter(floor.name)
                                },
                            )
                        }
                    }
                }
                if (state.floorFilter != null) {
                    Box {
                        AssistChip(
                            onClick = { roomMenu = true },
                            label = { Text(state.roomFilter ?: "房间", style = MaterialTheme.typography.labelSmall) },
                        )
                        DropdownMenu(expanded = roomMenu, onDismissRequest = { roomMenu = false }) {
                            DropdownMenuItem(text = { Text("全部房间") }, onClick = {
                                roomMenu = false
                                vm.setRoomFilter(null)
                            })
                            state.roomsOfFloor.forEach { room ->
                                DropdownMenuItem(
                                    text = { Text(room.label) },
                                    onClick = {
                                        roomMenu = false
                                        vm.setRoomFilter(room.room)
                                    },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = vm::clearFilters) { Text("清除筛选") }
            }
        }
    }
}

@Composable
private fun ScanRow(entry: ScanEntry, enabled: Boolean, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = when (entry.status) {
                TaskStatus.SUCCESS -> Color(0xFFE5F3EA)
                TaskStatus.FAILED -> Color(0xFFFBECE8)
                else -> MaterialTheme.colorScheme.surface
            },
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .clickable(enabled = enabled) { onClick() }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    entry.location?.shortLabel ?: entry.name,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${entry.name} · ${entry.rssi} dBm",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.message.isNotBlank()) {
                    Text(entry.message, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                entry.statusText,
                style = MaterialTheme.typography.labelMedium,
                color = when (entry.status) {
                    TaskStatus.SUCCESS -> Green
                    TaskStatus.FAILED -> ErrorRed
                    TaskStatus.RUNNING -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

@Composable
private fun BatchCard(
    state: ProvisionUiState,
    onConcurrency: (Int) -> Unit,
    onRetry: (Boolean) -> Unit,
    onRun: () -> Unit,
    onCopy: () -> Unit,
) {
    var logOpen by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("批量配网", fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("并发", style = MaterialTheme.typography.bodySmall)
                (1..5).forEach { value ->
                    FilterChip(
                        selected = state.concurrency == value,
                        onClick = { onConcurrency(value) },
                        label = { Text("$value", style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("失败自动重试一次", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                Switch(checked = state.retryOnce, onCheckedChange = onRetry, enabled = !state.running)
            }
            Button(
                onClick = onRun,
                enabled = !state.running && !state.scanning,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
            ) {
                if (state.running) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text("配网中…")
                } else {
                    Text(state.batchButtonLabel)
                }
            }
            if (state.tasks.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "共 ${state.tasks.size} 台 · 成功 ${state.successCount} · 失败 ${state.failedCount} · 未扫到 ${state.missingCount}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCopy) { Text("复制结果") }
                }
                state.tasks.forEach { task -> TaskRow(task) }
            }
            if (state.log.isNotEmpty()) {
                TextButton(onClick = { logOpen = !logOpen }) {
                    Text(if (logOpen) "收起日志" else "查看日志（${state.log.size}）")
                }
                if (logOpen) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            state.log.takeLast(60).forEach { line ->
                                Text(line, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskRow(task: ProvisionTask) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(task.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(task.code, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                task.statusText,
                style = MaterialTheme.typography.labelMedium,
                color = when (task.status) {
                    TaskStatus.SUCCESS -> Green
                    TaskStatus.FAILED -> ErrorRed
                    TaskStatus.RUNNING -> MaterialTheme.colorScheme.primary
                    TaskStatus.NOT_FOUND -> Color(0xFFB06A1F)
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
            if (task.message.isNotBlank()) {
                Text(
                    task.message,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun LogCard(state: ProvisionUiState) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("日志", fontWeight = FontWeight.Bold)
            state.log.takeLast(12).forEach { line ->
                Text(line, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
