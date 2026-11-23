package com.piliang.batch.shared

import kotlinx.serialization.Serializable

@Serializable
data class OfflineSlot(
    val sheet: String,
    val row: Int,
    val column: Int,
    val room: String,
    val bed: String = "",
    val deviceId: String = "",
    val raw: String = "",
    val createdAt: Long = 0L,
)

@Serializable
data class OfflineTable(
    val id: String,
    val name: String,
    val sheetName: String,
    val sheetPath: String,
    val hasBeds: Boolean,
    val importedAt: Long,
    val slots: List<OfflineSlot>,
) {
    val filledCount: Int get() = slots.count { it.deviceId.isNotBlank() }
    val nextSlot: OfflineSlot? get() = slots.firstOrNull { it.deviceId.isBlank() }
}

fun OfflineSlot.label(): String {
    if (room.isBlank()) return "未命名位置"
    if (bed.isBlank()) return "$room 房间"
    val bedLabel = if (bed.endsWith("床")) bed else "$bed 号床"
    return "$room 房间 · $bedLabel"
}

fun OfflineTable.withAssignment(slotRow: Int, deviceId: String, raw: String, createdAt: Long): OfflineTable {
    val updated = slots.map { slot ->
        if (slot.row == slotRow) slot.copy(deviceId = deviceId, raw = raw, createdAt = createdAt) else slot
    }
    return copy(slots = updated)
}

fun OfflineTable.withoutLastAssignment(): OfflineTable {
    val last = slots.filter { it.deviceId.isNotBlank() && it.createdAt > 0 }.maxByOrNull { it.createdAt } ?: return this
    return copy(
        slots = slots.map { slot ->
            if (slot.row == last.row) slot.copy(deviceId = "", raw = "", createdAt = 0L) else slot
        }
    )
}
