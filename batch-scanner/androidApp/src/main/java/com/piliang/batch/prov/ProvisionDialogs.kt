package com.piliang.batch.prov

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.piliang.batch.ErrorRed
import com.piliang.batch.Green

private fun RoomDevices.codesOf(kind: HicarayKind?): List<String> = when (kind) {
    null -> codes
    HicarayKind.X1 -> x1.map { it.code }
    HicarayKind.L4P -> l4p.map { it.code }
}

private fun FloorDevices.codesOf(kind: HicarayKind?): List<String> = when (kind) {
    null -> codes
    HicarayKind.X1 -> rooms.flatMap { it.x1.map { device -> device.code } }
    HicarayKind.L4P -> rooms.flatMap { it.l4p.map { device -> device.code } }
}

/** 内置清单：楼层 → 房间，可按类型筛选，整层或单间载入。 */
@Composable
fun BuiltInPickerDialog(onDismiss: () -> Unit, onPick: (List<String>, String) -> Unit) {
    var kind by remember { mutableStateOf<HicarayKind?>(null) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    val suffix = when (kind) {
        null -> ""
        HicarayKind.X1 -> "（仅生命体征）"
        HicarayKind.L4P -> "（仅跌倒）"
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 620.dp).padding(16.dp)) {
                Text("内置设备清单", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "岱岳颐养服务中心 · 2楼 / 3楼 / 3A楼 / 5楼，只含希卡立 X1 与 L4P",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = kind == null,
                        onClick = { kind = null },
                        label = { Text("全部", style = MaterialTheme.typography.labelSmall) },
                    )
                    HicarayKind.entries.forEach { item ->
                        FilterChip(
                            selected = kind == item,
                            onClick = { kind = if (kind == item) null else item },
                            label = { Text(item.filterLabel, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    kFloorDevices.forEach { floor ->
                        item(key = "floor-${floor.name}") {
                            val open = floor.name in expanded
                            val codes = floor.codesOf(kind)
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { expanded = if (open) expanded - floor.name else expanded + floor.name }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        floor.name,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "${floor.rooms.size} 间房 · ${codes.size} 台（X1 ${floor.x1Count} / L4P ${floor.l4pCount}）",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(onClick = {
                                    if (codes.isNotEmpty()) onPick(codes, "${floor.name}整层$suffix")
                                }) { Text("整层 ${codes.size} 台") }
                            }
                            HorizontalDivider()
                        }
                        if (floor.name in expanded) {
                            items(floor.rooms, key = { "${floor.name}-${it.room}" }) { room ->
                                val codes = room.codesOf(kind)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${floor.name} · ${room.room}", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            roomSummary(room),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    TextButton(onClick = {
                                        if (codes.isNotEmpty()) onPick(codes, "${floor.name}-${room.room}$suffix")
                                    }) { Text("载入 ${codes.size} 台") }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

private fun roomSummary(room: RoomDevices): String {
    val beds = room.x1.map { it.bed }.filter { it.isNotEmpty() }.joinToString(" ") { "${it}床" }
    val x1 = if (room.x1.isEmpty()) "无生命体征" else "生命体征 ${room.x1.size} 台" + if (beds.isEmpty()) "" else "（$beds）"
    val l4p = if (room.l4p.isEmpty()) "无跌倒" else "跌倒 ${room.l4p.size} 台"
    return "$x1 · $l4p"
}

/** 配网记录：全部 / 成功 / 失败，可复制、清空。 */
@Composable
fun ProvisionHistoryDialog(
    state: ProvisionUiState,
    onDismiss: () -> Unit,
    onReload: () -> Unit,
    onClear: () -> Unit,
    onCopy: () -> Unit,
) {
    var filter by remember { mutableStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { onReload() }

    val records = state.history.filter {
        when (filter) {
            1 -> it.ok
            2 -> !it.ok
            else -> true
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 620.dp).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("配网记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onCopy, enabled = state.history.isNotEmpty()) { Text("复制") }
                    TextButton(onClick = { confirmClear = true }, enabled = state.history.isNotEmpty()) {
                        Text("清空", color = ErrorRed)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("全部", "成功", "失败").forEachIndexed { index, label ->
                        FilterChip(
                            selected = filter == index,
                            onClick = { filter = index },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                Text(
                    "共 ${state.history.size} 条　成功 ${state.history.count { it.ok }}　失败 ${state.history.count { !it.ok }}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                HorizontalDivider()
                if (records.isEmpty()) {
                    Text("还没有记录。每配完一台会自动记一条。", Modifier.padding(vertical = 16.dp))
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(records, key = { "${it.t}-${it.c}" }) { record ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    formatRecordTime(record.t),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    if (record.ok) "成功" else "失败",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (record.ok) Green else ErrorRed,
                                )
                            }
                            Text(
                                record.l.ifBlank { record.c },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(record.c, style = MaterialTheme.typography.labelSmall)
                            if (record.m.isNotBlank()) {
                                Text(
                                    "${record.m}${if (record.a > 1) " · 试了 ${record.a} 次" else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空配网记录？") },
            text = { Text("会删掉本机保存的全部配网记录，不能恢复。设备上的配网状态不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClear()
                }) { Text("清空", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

private fun formatRecordTime(millis: Long): String =
    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(millis))
