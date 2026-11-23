package com.piliang.batch

import com.piliang.batch.shared.RecordRequest
import com.piliang.batch.shared.RecordResponse
import com.piliang.batch.shared.StatusResponse
import com.piliang.batch.shared.TableSelection
import com.piliang.batch.shared.TableSelectionResponse
import java.io.IOException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class BatchApi {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
    private var root = ""
    private var key = ""

    init {
        CookieHandler.setDefault(cookies)
    }

    fun configure(serverUrl: String, accessKey: String) {
        root = serverUrl.trim().trimEnd('/')
        key = accessKey.trim()
    }

    suspend fun status(): StatusResponse = withContext(Dispatchers.IO) {
        json.decodeFromString(request("/api/status"))
    }

    suspend fun selectTable(currentFile: String, name: String): TableSelectionResponse =
        withContext(Dispatchers.IO) {
            json.decodeFromString(
                request(
                    "/api/tables/select",
                    "POST",
                    json.encodeToString(TableSelection(name, currentFile)),
                )
            )
        }

    suspend fun submit(requestData: RecordRequest): RecordResponse = withContext(Dispatchers.IO) {
        json.decodeFromString(
            request(
                "/api/records",
                "POST",
                json.encodeToString(requestData),
            )
        )
    }

    private fun authenticate() {
        val encoded = URLEncoder.encode(key, Charsets.UTF_8.name())
        val connection = (URL("$root/?key=$encoded").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 10000
            instanceFollowRedirects = true
        }
        try {
            val code = connection.responseCode
            connection.inputStream?.use { it.readBytes() }
            if (code !in 200..399) throw IOException("访问密钥无效，电脑返回 HTTP $code")
        } finally {
            connection.disconnect()
        }
    }

    private fun request(path: String, method: String = "GET", body: String? = null): String {
        if (root.isBlank()) throw IOException("请先填写电脑地址")
        authenticate()
        return execute(path, method, body, allowRetry = true)
    }

    private fun execute(path: String, method: String, body: String?, allowRetry: Boolean): String {
        val connection = (URL(root + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5000
            readTimeout = 20000
            setRequestProperty("Accept", "application/json")
            if (method == "POST") {
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Scanner-Request", "1")
                doOutput = true
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code == 403 && allowRetry) {
                authenticate()
                return execute(path, method, body, allowRetry = false)
            }
            if (code !in 200..299) {
                val message = try {
                    json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.content
                } catch (_: Exception) {
                    null
                }
                throw IOException(message ?: "电脑返回 HTTP $code")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }
}
