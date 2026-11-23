package com.piliang.batch.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SlotInfo(
    val room: String = "",
    val bed: String = "",
    val row: Int = 0,
    val sheet: String = "",
    val key: String = "",
    @SerialName("device_id") val deviceId: String = "",
)

@Serializable
data class Placement(
    val mode: String = "",
    @SerialName("has_beds") val hasBeds: Boolean? = null,
    val total: Int = 0,
    val filled: Int = 0,
    val remaining: Int = 0,
    val next: SlotInfo? = null,
    val message: String? = null,
)

@Serializable
data class BatchRecord(
    val device_id: String = "",
    val raw: String = "",
    val created_at: String = "",
    val note: String = "",
    val room: String? = null,
    val bed: String? = null,
)

@Serializable
data class SyncState(
    val ok: Boolean = false,
    val message: String = "",
)

@Serializable
data class StatusResponse(
    @SerialName("current_file") val currentFile: String = "",
    val tables: List<String> = emptyList(),
    val count: Int = 0,
    val records: List<BatchRecord> = emptyList(),
    val placement: Placement = Placement(),
    val sync: SyncState = SyncState(),
)

@Serializable
data class TableSelection(
    val name: String,
    @SerialName("current_file") val currentFile: String,
)

@Serializable
data class TableSelectionResponse(
    @SerialName("current_file") val currentFile: String = "",
    val message: String = "",
)

@Serializable
data class RecordRequest(
    @SerialName("device_id") val deviceId: String,
    val raw: String,
    val note: String = "",
    @SerialName("slot_key") val slotKey: String? = null,
    @SerialName("target_file") val targetFile: String,
)

@Serializable
data class RecordResponse(
    val message: String = "",
    val sync: SyncState = SyncState(),
    val assigned: SlotInfo? = null,
)

fun SlotInfo.label(): String {
    if (room.isBlank()) return "等待表格"
    return if (bed.isBlank()) "$room 房间" else "$room 房间 · $bed 号床"
}
