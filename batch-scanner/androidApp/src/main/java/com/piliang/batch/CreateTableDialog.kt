package com.piliang.batch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun CreateTableDialog(onDismiss: () -> Unit, onCreate: (TableDraft) -> Unit) {
    var draft by remember { mutableStateOf(TableDraft()) }
    val preview = remember(draft) { runCatching { draft.prepare() } }
    val layout = preview.getOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("创建表格") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TableField("表名", draft.name, { draft = draft.copy(name = it) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!draft.hasBeds, { draft = draft.copy(hasBeds = false) }, { Text("按房间") })
                    FilterChip(draft.hasBeds, { draft = draft.copy(hasBeds = true) }, { Text("按床位") })
                }
                TableField("房间数", draft.roomCount, { draft = draft.copy(roomCount = it) }, numeric = true)
                NumberingFields("房号", draft.roomRule, { draft = draft.copy(roomRule = it) }, showSuffix = false)
                if (draft.hasBeds) {
                    TableField("每房床数", draft.bedCount, { draft = draft.copy(bedCount = it) }, numeric = true)
                    NumberingFields("床号", draft.bedRule, { draft = draft.copy(bedRule = it) }, showSuffix = true)
                }
                Text("预览", style = MaterialTheme.typography.titleSmall)
                if (layout == null) {
                    Text(preview.exceptionOrNull()?.message ?: "请检查表格规则", color = MaterialTheme.colorScheme.error)
                } else {
                    Text("${layout.rooms.size} 间房 · ${layout.rowCount} 个登记位置")
                    val beds = layout.beds.previewLabels()
                    Text(layout.rooms.previewLabels())
                    if (layout.beds.isNotEmpty()) Text("每房床号：$beds")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = layout != null, onClick = { onCreate(draft) }) { Text("创建") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun List<String>.previewLabels(): String = take(5).joinToString("、") + if (size > 5) "…" else ""

@Composable
private fun NumberingFields(label: String, rule: NumberingRule, update: (NumberingRule) -> Unit, showSuffix: Boolean) {
    TableField("${label}前缀", rule.prefix, { update(rule.copy(prefix = it)) })
    if (showSuffix) TableField("${label}后缀", rule.suffix, { update(rule.copy(suffix = it)) })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TableField("${label}起始序号", rule.start, { update(rule.copy(start = it)) }, Modifier.weight(1f), true)
        TableField("${label}补零位数", rule.width, { update(rule.copy(width = it)) }, Modifier.weight(1f), true)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${label}跳过含 4 的序号", Modifier.weight(1f))
        Switch(checked = rule.skipFour, onCheckedChange = { update(rule.copy(skipFour = it)) })
    }
}

@Composable
private fun TableField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    numeric: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = modifier,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
    )
}
