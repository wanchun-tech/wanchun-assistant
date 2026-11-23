package com.piliang.batch.shared

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val extractionKeys = listOf("deviceId", "device_id", "deviceid", "id", "sn", "SN")

fun extractDeviceId(raw: String): String {
    val value = raw.trim()
    if (value.isBlank()) return ""

    try {
        val element = Json.parseToJsonElement(value)
        if (element is JsonObject) {
            extractionKeys.forEach { key ->
                val item = element[key]
                if (item is JsonPrimitive) {
                    val text = item.content.trim()
                    if (text.isNotEmpty()) return text
                }
            }
        }
    } catch (_: Exception) {
        // Plain text and URI QR codes are handled below.
    }

    val queryStart = value.indexOf('?')
    if (queryStart >= 0) {
        value.substring(queryStart + 1).split('&').forEach { pair ->
            val equals = pair.indexOf('=')
            if (equals > 0) {
                val name = pair.substring(0, equals)
                if (name in extractionKeys) {
                    val result = percentDecode(pair.substring(equals + 1)).trim()
                    if (result.isNotEmpty()) return result
                }
            }
        }
    }
    return value
}

private fun percentDecode(value: String): String {
    if ('%' !in value) return value.replace('+', ' ')
    val bytes = ArrayList<Byte>(value.length)
    var index = 0
    while (index < value.length) {
        val char = value[index]
        if (char == '%' && index + 2 < value.length) {
            val code = value.substring(index + 1, index + 3).toIntOrNull(16)
            if (code != null) {
                bytes.add(code.toByte())
                index += 3
                continue
            }
        }
        if (char == '+') bytes.add(' '.code.toByte())
        else bytes.addAll(char.toString().encodeToByteArray().toList())
        index++
    }
    return bytes.toByteArray().decodeToString()
}
