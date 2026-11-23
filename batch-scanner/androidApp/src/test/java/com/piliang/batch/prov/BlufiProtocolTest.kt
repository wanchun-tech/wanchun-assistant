package com.piliang.batch.prov

import java.math.BigInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐字节比对 Kotlin 实现与厂家 demo（blufi.js）的参考帧。
 *
 * 参考帧由 wanchun-ble-prov/tool/ref_frames.js 生成（固定 DH 私钥 + 固定设备公钥），
 * 任何一处帧头、CRC、分片或加密不一致，这里都会失败。
 */
class BlufiProtocolTest {
    private val ref: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/blufi_ref_frames.json")!!.readBytes().decodeToString(),
    ).jsonObject

    private fun str(name: String) = ref[name]!!.jsonPrimitive.content

    @Test
    fun dhPublicKeyAndMd5KeyMatchReference() {
        val priv = BigInteger(str("privHex"), 16)
        val pair = DhKeyPair.of(priv)
        assertEquals(str("pubHex"), pair.publicKeyBytes.toHex())

        val devicePub = hexToBytes(str("devPubHex"))
        // 设备公钥可能少一个前导零（127 字节），按 128 字节左补零后计算
        assertEquals(128, normalizeDevicePub(devicePub).size)
        assertEquals(str("md5KeyHex"), pair.deriveMd5Key(normalizeDevicePub(devicePub)).toHex())
    }

    @Test
    fun framesMatchReferenceByteForByte() {
        val pair = DhKeyPair.of(BigInteger(str("privHex"), 16))
        val md5Key = pair.deriveMd5Key(hexToBytes(str("devPubHex")))
        val codec = BlufiCodec()
        val built = linkedMapOf<String, String>()

        val total = 128 + 1 + 128 + 6
        built["negTotalLen"] = codec.buildNegTotalLen(total).bytes.toHex()

        val payload =
            byteArrayOf(0x01) + byteArrayOf(0x00, 0x80.toByte()) + hexToBytes(Blufi.DH_P_HEX) +
                byteArrayOf(0x00, 0x01, Blufi.DH_G.toByte()) + byteArrayOf(0x00, 0x80.toByte()) + pair.publicKeyBytes
        codec.buildNegPayload(payload).forEachIndexed { index, frame ->
            built["neg${index + 1}"] = frame.bytes.toHex()
        }

        codec.buildEncryptedControlFrame(Blufi.SUBTYPE_WIFI_MODE, byteArrayOf(0x01), md5Key).forEach { frame ->
            built["opmode"] = frame.bytes.toHex()
        }
        codec.buildEncryptedDataFrame(Blufi.SUBTYPE_SET_SSID, str("ssid").toByteArray(), md5Key).forEach { frame ->
            built["ssid${frame.seq}"] = frame.bytes.toHex()
        }
        codec.buildEncryptedDataFrame(Blufi.SUBTYPE_SET_PWD, str("pwd").toByteArray(), md5Key).forEach { frame ->
            built["pwd${frame.seq}"] = frame.bytes.toHex()
        }
        built["end"] = codec.buildEnd().bytes.toHex()

        val frames = ref["frames"]!!.jsonArray.map { it.jsonObject }
        assertEquals(frames.size, built.size)
        for (frame in frames) {
            val name = frame["name"]!!.jsonPrimitive.content
            assertEquals("帧 $name 不一致", frame["hex"]!!.jsonPrimitive.content, built[name])
        }
    }

    @Test
    fun fragmentsSplitEveryTwelveBytesAndPrefixTotalLength() {
        val payload = ByteArray(40) { it.toByte() }
        val frames = BlufiCodec().buildNegPayload(payload)
        // 40 = 12 + 12 + 16：最后一片不超过 16 字节就不再分片（与小程序一致）
        assertEquals(3, frames.size)
        assertEquals(14, frames[0].bytes.size - 6)
        assertTrue(frames[0].bytes[1].toInt() and Blufi.CTRL_FRAG != 0)
        // 每片前缀都是本次剩余总长度（低字节在前）
        assertEquals(40, (frames[0].bytes[4].toInt() and 0xff) or ((frames[0].bytes[5].toInt() and 0xff) shl 8))
        assertEquals(28, (frames[1].bytes[4].toInt() and 0xff) or ((frames[1].bytes[5].toInt() and 0xff) shl 8))
        // 最后一片不再带分片标记
        assertEquals(0, frames[2].bytes[1].toInt() and Blufi.CTRL_FRAG)
    }

    @Test
    fun parseFrameRoundTripsEncryptedPayload() {
        val key = ByteArray(16) { (it * 7).toByte() }
        val codec = BlufiCodec()
        codec.buildEncryptedControlFrame(Blufi.SUBTYPE_WIFI_MODE, byteArrayOf(0x01), key)
        val frame = codec.buildEncryptedDataFrame(Blufi.SUBTYPE_CUSTOM_DATA, "Hi".toByteArray(), key).first()

        val parsed = parseFrame(frame.bytes, key)
        assertNotNull(parsed)
        assertEquals(Blufi.SUBTYPE_CUSTOM_DATA, parsed!!.subType)
        assertEquals("Hi", parsed.payload.decodeToString())
        assertTrue(parsed.encrypted)
    }

    @Test
    fun payloadLengthMatchesReference() {
        assertEquals(ref["payloadLen"]!!.jsonPrimitive.int, 128 + 1 + 128 + 6 + 1)
    }
}
