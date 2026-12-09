package dev.mygo

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal class ProvisionStore(private val context: Context) {
    private val root = File(context.filesDir, "provision")
    private val preferences = context.getSharedPreferences("provision_settings", Context.MODE_PRIVATE)

    fun settings(): JSONObject {
        val path = File(root, "settings.json")
        if (path.exists()) return JSONObject(AtomicFile(path).readFully().decodeToString())
        return JSONObject()
            .put("ssid", preferences.getString("ssid", "").orEmpty())
            .put("password", preferences.getString("password", "").orEmpty())
            .put("concurrency", preferences.getInt("concurrency", 5).coerceIn(1, 5))
            .put("retryOnce", preferences.getBoolean("retry_once", true))
    }

    fun saveSettings(ssid: String, password: String, concurrency: Int, retryOnce: Boolean) {
        write("settings.json", JSONObject().put("ssid", ssid).put("password", password)
            .put("concurrency", concurrency).put("retryOnce", retryOnce).toString())
    }

    fun history(): JSONArray {
        val path = File(root, "history.json")
        if (path.exists()) return JSONArray(AtomicFile(path).readFully().decodeToString())
        val previous = context.getSharedPreferences("provision_history", Context.MODE_PRIVATE)
            .getString("provision_history_v1", "[]")
        val legacy = JSONArray(previous)
        return JSONArray().apply {
            for (i in 0 until minOf(legacy.length(), 1000)) {
                val record = legacy.getJSONObject(i)
                put(JSONObject().put("t", record.getLong("t"))
                    .put("code", record.getString("c")).put("label", record.getString("l"))
                    .put("ok", record.getBoolean("ok")).put("message", record.getString("m"))
                    .put("ssid", record.optString("s")).put("attempts", record.optInt("a", 1)))
            }
        }
    }

    fun clearHistory() {
        // Persist an empty list so old SharedPreferences cannot repopulate cleared history.
        write("history.json", "[]")
    }

    fun addRecord(record: JSONObject) {
        val previous = history()
        val updated = JSONArray().put(record)
        for (i in 0 until minOf(previous.length(), 999)) updated.put(previous.getJSONObject(i))
        write("history.json", updated.toString())
    }

    private fun write(name: String, content: String) {
        val target = AtomicFile(File(root, name))
        val stream = target.startWrite()
        try {
            stream.write(content.toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
    }
}
