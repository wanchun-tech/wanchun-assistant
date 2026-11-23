package com.piliang.batch

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.content.FileProvider
import com.piliang.batch.prov.ProvisionScreen
import com.piliang.batch.prov.ProvisionViewModel
import com.piliang.batch.shared.OfflineSlot
import com.piliang.batch.shared.label
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val Green = Color(0xFF1F6249)
private val LightBackground = Color(0xFFF3F6F2)
internal val Ink = Color(0xFF173A2D)
internal val ErrorRed = Color(0xFFA23A2C)
private const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BatchTheme {
                WanchunApp()
            }
        }
    }
}

/**
 * 万椿设备调试助手：底部两个页签。
 * 「批量入库」= 扫码填设备编码进 Excel；「批量配网」= 希卡立 X1/L4P 蓝牙写 WiFi。
 */
@Composable
private fun WanchunApp() {
    val entryViewModel: OfflineViewModel = viewModel()
    val provisionViewModel: ProvisionViewModel = viewModel()
    var tab by remember { mutableStateOf(0) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.List, contentDescription = null) },
                    label = { Text("批量入库") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.Build, contentDescription = null) },
                    label = { Text("批量配网") },
                )
            }
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
            if (tab == 0) OfflineBatchScreen(entryViewModel) else ProvisionScreen(provisionViewModel)
        }
    }
}

@Composable
private fun BatchTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) darkColorScheme(
            primary = Color(0xFF80C9A7),
            background = Color(0xFF101A15),
            surface = Color(0xFF19261F),
        ) else lightColorScheme(
            primary = Green,
            background = LightBackground,
            surface = Color.White,
            onSurface = Ink,
        ),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflineBatchScreen(vm: OfflineViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var tableMenu by remember { mutableStateOf(false) }
    var deleteDialog by remember { mutableStateOf(false) }
    var createDialog by remember { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importTable(uri)
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(XLSX_MIME)
    ) { uri ->
        if (uri != null) vm.exportTable(uri)
    }
    val context = LocalContext.current
    LaunchedEffect(vm) {
        vm.shareFile.collect { file -> shareExport(context, file) }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("批量入库", fontWeight = FontWeight.Bold)
                        Text(
                            "万椿设备调试助手 · " + (state.current?.name ?: "离线模式"),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    TextButton(enabled = !state.busy, onClick = { createDialog = true }) { Text("创建表格") }
                    TextButton(enabled = !state.busy, onClick = { importLauncher.launch(arrayOf(XLSX_MIME, "application/octet-stream")) }) {
                        Text("导入")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StorageCard(state, onImport = { importLauncher.launch(arrayOf(XLSX_MIME, "application/octet-stream")) }) }
            if (state.current != null) {
                item {
                    TableCard(
                        state = state,
                        menuOpen = tableMenu,
                        onMenu = { tableMenu = it },
                        onSelect = vm::selectTable,
                        onImport = { importLauncher.launch(arrayOf(XLSX_MIME, "application/octet-stream")) },
                        onExport = {
                            state.current?.let { exportLauncher.launch(exportFileName(it)) }
                        },
                        onShare = vm::shareTable,
                        onDelete = { deleteDialog = true },
                    )
                }
                item { NextSlotCard(state) }
                item { CameraCard(state, vm) }
                item { ConfirmCard(state, vm) }
                if (state.message.isNotBlank()) {
                    item {
                        Surface(
                            color = if (state.error) Color(0x1AA23A2C) else Color(0x1A1F6249),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                state.message,
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                color = if (state.error) ErrorRed else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                val recent = state.current?.slots?.filter { it.deviceId.isNotBlank() }
                    ?.sortedByDescending { it.createdAt }.orEmpty()
                if (recent.isNotEmpty()) {
                    item {
                        Text("已登记记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    items(recent.take(12)) { slot -> RecordRow(slot) }
                }
            } else {
                item { EmptyState(onImport = { importLauncher.launch(arrayOf(XLSX_MIME, "application/octet-stream")) }) }
                if (state.message.isNotBlank()) {
                    item {
                        Surface(
                            color = if (state.error) Color(0x1AA23A2C) else Color(0x1A1F6249),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                state.message,
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                color = if (state.error) ErrorRed else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (createDialog) {
        CreateTableDialog(onDismiss = { createDialog = false }, onCreate = { draft ->
            createDialog = false
            vm.createTable(draft)
        })
    }

    if (deleteDialog) {
        val name = state.current?.name.orEmpty()
        AlertDialog(
            onDismissRequest = { deleteDialog = false },
            title = { Text("删除手机上的表格？") },
            text = { Text("将删除 $name 及手机内保存的扫码进度，电脑原文件不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteDialog = false
                    vm.deleteCurrentTable()
                }) { Text("删除", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { deleteDialog = false }) { Text("取消") } },
        )
    }
}

/** 调起系统分享面板，把导出的 Excel 直接发给其他应用。 */
private fun shareExport(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = XLSX_MIME
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        putExtra(Intent.EXTRA_TITLE, file.name)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(send, "分享 ${file.name}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    )
}

@Composable
private fun StorageCard(state: OfflineUiState, onImport: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).background(Color(0xFF35A276), RoundedCornerShape(50)))
                Text("离线模式", fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text("${state.tables.size} 张表", style = MaterialTheme.typography.bodySmall)
            }
            Text("表格与扫码进度保存在手机内，不依赖电脑。需要时分享或导出填好的 Excel。", style = MaterialTheme.typography.bodySmall)
            if (state.busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("处理中…", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun TableCard(
    state: OfflineUiState,
    menuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("当前表格", fontWeight = FontWeight.Bold)
            Box {
                OutlinedButton(
                    onClick = { onMenu(true) },
                    enabled = !state.busy && state.tables.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        state.current?.name ?: "选择表格",
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenu(false) }) {
                    state.tables.forEach { table ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(table.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${table.filledCount}/${table.slots.size}", style = MaterialTheme.typography.labelSmall)
                                }
                            },
                            onClick = {
                                onMenu(false)
                                onSelect(table.id)
                            },
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onImport, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                    Text("导入")
                }
                OutlinedButton(
                    onClick = onExport,
                    enabled = !state.busy && state.current != null,
                    modifier = Modifier.weight(1f),
                ) { Text("导出") }
                Button(
                    onClick = onShare,
                    enabled = !state.busy && state.current != null,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
                ) { Text("分享") }
            }
            Text(
                "分享直接发送到微信、邮件或文件管理器；导出可自选保存位置。",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "已填写 ${state.filled} / ${state.total}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onDelete, enabled = !state.busy) {
                    Text("从手机删除", color = ErrorRed)
                }
            }
        }
    }
}

@Composable
private fun NextSlotCard(state: OfflineUiState) {
    val next = state.next
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (next != null) Color(0xFFE7F1EB) else MaterialTheme.colorScheme.surface
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("下一录入位置", style = MaterialTheme.typography.labelLarge, color = if (next != null) Ink else Color.Unspecified)
            Text(
                next?.label() ?: "所有位置已填满",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = if (next != null) Green else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "剩余 ${state.total - state.filled} 个位置",
                style = MaterialTheme.typography.bodySmall,
                color = if (next != null) Ink else Color.Unspecified,
            )
        }
    }
}

@Composable
private fun CameraCard(state: OfflineUiState, vm: OfflineViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) vm.scanPhoto(bitmap)
    }
    val photoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) photoLauncher.launch(null)
    }
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0C120F))) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("扫描设备二维码", color = Color.White, fontWeight = FontWeight.Bold)
                Text("ML Kit 本地识别", color = Color(0xFFA5CBB8), style = MaterialTheme.typography.labelSmall)
            }
            when {
                state.next == null -> CameraPlaceholder("当前表格已填满", vm)
                !state.cameraEnabled -> Button(
                    onClick = { vm.setCamera(true) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
                ) { Text("打开摄像头") }
                else -> {
                    CameraPermissionGate(
                        enabled = true,
                        onPermissionDenied = { vm.setCamera(false) },
                    ) {
                        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f), contentAlignment = Alignment.Center) {
                            QrCameraPreview(
                                paused = state.busy || state.scannedId.isNotBlank(),
                                onCode = vm::onBarcode,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                Modifier.fillMaxWidth(.72f).aspectRatio(1f)
                                    .border(2.dp, Color.White.copy(alpha = .78f), RoundedCornerShape(18.dp))
                            )
                            Text(
                                if (state.scannedId.isNotBlank()) "已识别，确认后继续扫描" else "将二维码放入框内，自动识别",
                                color = Color.White,
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    TextButton(onClick = { vm.setCamera(false) }, modifier = Modifier.align(Alignment.End)) {
                        Text("关闭摄像头", color = Color(0xFFA5CBB8))
                    }
                }
            }
            if (state.next != null && !state.cameraEnabled) {
                TextButton(enabled = !state.busy, onClick = {
                    val permission = android.Manifest.permission.CAMERA
                    if (androidx.core.content.ContextCompat.checkSelfPermission(context, permission) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) photoLauncher.launch(null) else photoPermission.launch(permission)
                }) {
                    Text("拍照识别", color = Color(0xFFA5CBB8))
                }
            }
        }
    }
}

@Composable
private fun CameraPlaceholder(text: String, vm: OfflineViewModel) {
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = Color.White.copy(alpha = .72f))
        if (text == "当前表格已填满") {
            TextButton(onClick = { vm.setCamera(false) }) { Text("关闭摄像头") }
        }
    }
}

@Composable
private fun ConfirmCard(state: OfflineUiState, vm: OfflineViewModel) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("设备 ID · 核对后确认", fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = state.scannedId,
                onValueChange = vm::editScannedId,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("扫码或手动输入") },
                trailingIcon = {
                    if (state.scannedId.isNotBlank()) TextButton(onClick = vm::clearScan) { Text("清除") }
                },
            )
            Button(
                onClick = vm::confirm,
                enabled = !state.busy && state.scannedId.isNotBlank() && state.next != null,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
            ) {
                if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                else Text(state.next?.let { "确认填入 ${it.label()}" } ?: "确认录入")
            }
            val hasRecords = state.current?.slots?.any { it.createdAt > 0 && it.deviceId.isNotBlank() } == true
            if (hasRecords) {
                TextButton(enabled = !state.busy, onClick = vm::undoLast, modifier = Modifier.align(Alignment.End)) {
                    Text("撤销上一条")
                }
            }
        }
    }
}

@Composable
private fun RecordRow(slot: OfflineSlot) {
    val time = if (slot.createdAt > 0L) {
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(slot.createdAt))
    } else ""
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(slot.deviceId, fontWeight = FontWeight.SemiBold)
                Text(slot.label(), style = MaterialTheme.typography.bodySmall)
            }
            Text(time, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun EmptyState(onImport: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("还没有导入表格", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "在手机上创建表格，或导入已有的 .xlsx。扫码后可分享或导出带设备编码的 Excel。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            Button(
                onClick = onImport,
                colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.White),
            ) {
                Text("选择 Excel 表格")
            }
        }
    }
}
