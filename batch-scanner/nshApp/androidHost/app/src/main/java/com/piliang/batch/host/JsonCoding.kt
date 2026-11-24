package com.piliang.batch.host

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 宿主与 TSX 之间只传 JSON 文本：缺字段容错，版本升级不炸。 */
object JsonCoding {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    inline fun <reified T> decode(text: String): T = json.decodeFromString(text)
}
