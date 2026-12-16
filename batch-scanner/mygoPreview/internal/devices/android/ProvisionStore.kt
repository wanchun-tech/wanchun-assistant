package dev.mygo

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal class ProvisionStore(private val context: Context,private val site: String) {
    init { require(site=="legacy" || site.matches(Regex("[a-f0-9]{32}"))) }
    private val root = File(context.filesDir,if(site=="legacy") "provision" else "sites/$site/provision")
    fun networks(): JSONObject {
        val path=File(root,"wifi.json")
        return if(path.exists()) JSONObject(AtomicFile(path).readFully().decodeToString()) else JSONObject()
    }
    fun forget(name:String) {
        val saved=networks()
        saved.remove(name)
        write("wifi.json",saved.toString())
        val old=settings()
        if(old.optString("ssid")==name) write("settings.json",old.put("ssid","").put("password","").toString())
    }
    private val preferences = context.getSharedPreferences("provision_settings", Context.MODE_PRIVATE)

    fun settings(): JSONObject {
        val path = File(root, "settings.json")
        if (path.exists()) return JSONObject(AtomicFile(path).readFully().decodeToString())
        if(site!="legacy") return JSONObject()
        return JSONObject()
            .put("ssid", preferences.getString("ssid", "").orEmpty())
            .put("password", preferences.getString("password", "").orEmpty())
            .put("concurrency", preferences.getInt("concurrency", 3).coerceIn(1, 5))
            .put("retryOnce", preferences.getBoolean("retry_once", true))
    }

    fun saveSettings(ssid: String, password: String, concurrency: Int, retryOnce: Boolean) {
        if(ssid.isNotBlank()) write("wifi.json",networks().put(ssid,password).toString())
        write("settings.json", JSONObject().put("ssid", ssid).put("password", password)
            .put("concurrency", concurrency).put("retryOnce", retryOnce).toString())
    }

    fun snapshot(): JSONArray {
        val list=history()
        val latest=mutableMapOf<String,JSONObject>()
        val path=File(root,"latest.json")
        if(path.exists()){
            val saved=JSONObject(AtomicFile(path).readFully().decodeToString())
            saved.keys().forEach { key-> latest[key]=saved.getJSONObject(key) }
        }
        val records=mutableListOf<JSONObject>()
        for(i in 0 until list.length()){
            val r=list.getJSONObject(i)
            records.add(r)
            val key=r.optString("code")
            if((latest[key]?.optLong("t") ?: 0L)<=r.optLong("t")) latest.remove(key)
        }
        return JSONArray((records+latest.values).sortedByDescending { it.optLong("t") })
    }
    @Synchronized fun checkpoint(record:JSONObject){
        val path=File(root,"latest.json")
        val saved=if(path.exists()) JSONObject(AtomicFile(path).readFully().decodeToString()) else JSONObject()
        saved.put(record.getString("code"),record)
        write("latest.json",saved.toString())
    }
    fun history(): JSONArray {
        val path = File(root, "history.json")
        if (path.exists()) return JSONArray(AtomicFile(path).readFully().decodeToString())
        if(site!="legacy") return JSONArray()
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
        val all = snapshot()
        val saved = JSONObject()
        for (i in 0 until all.length()) {
            val row = all.getJSONObject(i)
            val code = row.getString("code")
            if (!saved.has(code)) saved.put(code, row)
        }
        write("latest.json", saved.toString())
        write("history.json", "[]")
    }

    @Synchronized fun addRecord(record: JSONObject) {
        checkpoint(record)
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
