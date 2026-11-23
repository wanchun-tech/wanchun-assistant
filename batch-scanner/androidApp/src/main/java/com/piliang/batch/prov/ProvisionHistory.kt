package com.piliang.batch.prov

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一条配网记录：每配完一台（批量或单台）写一条，只存在本机。 */
@Serializable
data class ProvisionRecord(
    val t: Long,
    val c: String,
    val l: String,
    val ok: Boolean,
    val m: String,
    val s: String = "",
    val a: Int = 1,
)

/** 配网记录读写：新的在前，最多留 1000 条。 */
class ProvisionHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("provision_history", 0)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<ProvisionRecord> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<ProvisionRecord>>(raw) }.getOrDefault(emptyList())
    }

    fun add(record: ProvisionRecord): List<ProvisionRecord> {
        val updated = (listOf(record) + load()).take(MAX_RECORDS)
        prefs.edit().putString(KEY, json.encodeToString(updated)).apply()
        return updated
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        const val KEY = "provision_history_v1"
        const val MAX_RECORDS = 1000
    }
}

/** WiFi 名称/密码、并发数等本机设置。 */
class ProvisionPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("provision_settings", 0)

    var ssid: String
        get() = prefs.getString("ssid", "").orEmpty()
        set(value) = prefs.edit().putString("ssid", value).apply()

    var password: String
        get() = prefs.getString("password", "").orEmpty()
        set(value) = prefs.edit().putString("password", value).apply()

    var concurrency: Int
        get() = prefs.getInt("concurrency", 5).coerceIn(1, 5)
        set(value) = prefs.edit().putInt("concurrency", value.coerceIn(1, 5)).apply()

    var retryOnce: Boolean
        get() = prefs.getBoolean("retry_once", true)
        set(value) = prefs.edit().putBoolean("retry_once", value).apply()

    fun clearWifi() {
        prefs.edit().remove("ssid").remove("password").apply()
    }
}
