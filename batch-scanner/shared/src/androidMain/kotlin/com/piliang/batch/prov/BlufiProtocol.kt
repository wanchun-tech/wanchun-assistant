package com.piliang.batch.prov

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * BluFi 协议常量与编解码（希卡立 X1 / L4P 使用 ESP-Blufi 蓝牙配网）。
 *
 * 口径与万椿小程序 `mini/pages/add-device/utils/blufi.js` 完全一致，也与
 * wanchun-ble-prov/lib/blufi/blufi_protocol.dart 逐字节一致：
 * 帧头 4 字节 [type, frameCtrl, seq, len]，len 只算载荷（不含 2 字节 CRC）；
 * 加密为 AES-OFB，密钥 = MD5(DH 共享密钥)，IV = [seq, 0, 0, …]。
 */
object Blufi {
    /** 数据帧 / 控制帧 */
    const val PACKAGE_VALUE = 0x01
    const val PACKAGE_CONTROL = 0x00

    const val SUBTYPE_NEG = 0x00
    const val SUBTYPE_WIFI_MODE = 0x02
    const val SUBTYPE_END = 0x03
    const val SUBTYPE_SET_SSID = 0x02
    const val SUBTYPE_SET_PWD = 0x03
    const val SUBTYPE_WIFI_STATUS = 0x0f
    const val SUBTYPE_ERROR_REPORT = 0x12
    const val SUBTYPE_CUSTOM_DATA = 0x13

    const val CTRL_ENCRYPTED = 1
    const val CTRL_CHECKSUM = 1 shl 1
    const val CTRL_DIRECTION_INPUT = 1 shl 2
    const val CTRL_REQUIRE_ACK = 1 shl 3
    const val CTRL_FRAG = 1 shl 4

    /** 单帧最大载荷（超过就分片），与小程序实现一致 */
    const val FRAGMENT_SIZE = 12

    const val DH_G = 2
    const val DH_P_HEX =
        "cf5cf5c38419a724957ff5dd323b9c45c3cdd261eb740f69aa94b8bb1a5c9640" +
            "9153bd76b24222d03274e4725a5406092e9e82e9135c643cae98132b0d95f7d6" +
            "5347c68afc1e677da90e51bbab5f5cf429c291b4ba39c6b2dc5e8c7231e46aa77" +
            "28e87664532cdf547be20c9a3fa8342be6e34371a27c06f7dc0edddd2f86373"

    val DH_P: BigInteger by lazy { BigInteger(DH_P_HEX, 16) }
}

/** CRC16-CCITT（表驱动，与小程序 CRC_TB 同一张表）。 */
object Crc16 {
    private val table = IntArray(256) { index ->
        var crc = index shl 8
        repeat(8) {
            crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xffff else (crc shl 1) and 0xffff
        }
        crc
    }

    fun compute(initial: Int, bytes: ByteArray): Int {
        var crc = initial.inv() and 0xffff
        for (byte in bytes) {
            crc = table[((crc ushr 8) xor (byte.toInt() and 0xff)) and 0xff] xor ((crc shl 8) and 0xffff)
        }
        return crc.inv() and 0xffff
    }
}

/** AES-OFB（加解密同一操作），IV 首字节为帧序号。 */
fun aesOfb(key: ByteArray, sequence: Int, data: ByteArray): ByteArray {
    if (data.isEmpty()) return ByteArray(0)
    val iv = ByteArray(16).also { it[0] = (sequence and 0xff).toByte() }
    val cipher = Cipher.getInstance("AES/OFB/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return cipher.doFinal(data)
}

fun md5Bytes(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

fun bytesToBigInt(bytes: ByteArray): BigInteger = BigInteger(1, bytes)

fun bigIntToBytes(value: BigInteger, length: Int): ByteArray {
    val raw = value.toByteArray()
    val digits = if (raw.size > length) raw.copyOfRange(raw.size - length, raw.size) else raw
    val out = ByteArray(length)
    System.arraycopy(digits, 0, out, length - digits.size, digits.size)
    return out
}

/** DH 客户端密钥对（1024 位，与小程序同一组 p/g）。 */
class DhKeyPair private constructor(
    val privateKey: BigInteger,
    val publicKeyBytes: ByteArray,
) {
    /** 由设备公钥算共享密钥 → MD5 得 BluFi 会话密钥。 */
    fun deriveMd5Key(devicePublicKey: ByteArray): ByteArray {
        val secret = bytesToBigInt(devicePublicKey).modPow(privateKey, Blufi.DH_P)
        return md5Bytes(bigIntToBytes(secret, 128))
    }

    companion object {
        fun generate(random: SecureRandom = SecureRandom()): DhKeyPair {
            val p = Blufi.DH_P
            val raw = ByteArray(128).also { random.nextBytes(it) }
            var priv = bytesToBigInt(raw).mod(p.subtract(BigInteger.TWO))
            if (priv < BigInteger.TWO) priv = BigInteger.TWO
            val pub = BigInteger.valueOf(Blufi.DH_G.toLong()).modPow(priv, p)
            return DhKeyPair(priv, bigIntToBytes(pub, 128))
        }

        /** 用固定私钥构造，便于逐字节比对参考帧。 */
        fun of(privateKey: BigInteger): DhKeyPair {
            val pub = BigInteger.valueOf(Blufi.DH_G.toLong()).modPow(privateKey, Blufi.DH_P)
            return DhKeyPair(privateKey, bigIntToBytes(pub, 128))
        }
    }
}

class BlufiFrame(val bytes: ByteArray, val seq: Int, val encrypted: Boolean)

class ParsedFrame(
    val type: Int,
    val subType: Int,
    val payload: ByteArray,
    val fragmented: Boolean,
    val encrypted: Boolean,
)

/** 帧构造：序号随每帧递增，与小程序/参考实现一致。 */
class BlufiCodec {
    private var sequence = 0

    val seq: Int get() = sequence

    /** 协商长度帧（seq 不递增，写的是当前 seq，通常是 0）。 */
    fun buildNegTotalLen(totalLength: Int): BlufiFrame {
        val data = byteArrayOf(Blufi.SUBTYPE_NEG.toByte(), (totalLength shr 8 and 0xff).toByte(), (totalLength and 0xff).toByte())
        return BlufiFrame(frame(Blufi.PACKAGE_VALUE, Blufi.SUBTYPE_NEG, 0, sequence, data), sequence, false)
    }

    /** 协商数据帧（分片，明文 + CRC）。 */
    fun buildNegPayload(payload: ByteArray): List<BlufiFrame> {
        val frames = mutableListOf<BlufiFrame>()
        var rest = payload
        while (rest.isNotEmpty()) {
            sequence++
            val isFrag = rest.size > 16
            val body: ByteArray
            if (isFrag) {
                val total = rest.size
                body = byteArrayOf((total and 0xff).toByte(), (total shr 8 and 0xff).toByte()) + rest.copyOfRange(0, Blufi.FRAGMENT_SIZE)
                rest = rest.copyOfRange(Blufi.FRAGMENT_SIZE, rest.size)
            } else {
                body = rest
                rest = ByteArray(0)
            }
            val length = body.size
            val crc = Crc16.compute(0, byteArrayOf(sequence.toByte(), length.toByte()) + body)
            val control = Blufi.CTRL_CHECKSUM or (if (isFrag) Blufi.CTRL_FRAG else 0)
            frames += BlufiFrame(
                byteArrayOf(typeByte(Blufi.PACKAGE_VALUE, Blufi.SUBTYPE_NEG), control.toByte(), sequence.toByte(), length.toByte()) +
                    body + byteArrayOf((crc and 0xff).toByte(), (crc shr 8 and 0xff).toByte()),
                sequence,
                false,
            )
        }
        return frames
    }

    /** 加密数据帧（可自动分片）。 */
    fun buildEncryptedDataFrame(subType: Int, payload: ByteArray, key: ByteArray): List<BlufiFrame> =
        buildEncrypted(Blufi.PACKAGE_VALUE, subType, payload, key)

    /** 加密控制帧。 */
    fun buildEncryptedControlFrame(subType: Int, payload: ByteArray, key: ByteArray): List<BlufiFrame> =
        buildEncrypted(Blufi.PACKAGE_CONTROL, subType, payload, key)

    /** 结束帧（控制帧，无载荷，带加密位，不带校验）。 */
    fun buildEnd(): BlufiFrame {
        sequence++
        return BlufiFrame(
            byteArrayOf(typeByte(Blufi.PACKAGE_CONTROL, Blufi.SUBTYPE_END), Blufi.CTRL_ENCRYPTED.toByte(), sequence.toByte(), 0),
            sequence,
            true,
        )
    }

    private fun buildEncrypted(packageType: Int, subType: Int, payload: ByteArray, key: ByteArray): List<BlufiFrame> {
        val frames = mutableListOf<BlufiFrame>()
        var rest = payload
        do {
            sequence++
            val isFrag = rest.size > 16
            val body: ByteArray
            if (isFrag) {
                val total = rest.size
                body = byteArrayOf((total and 0xff).toByte(), (total shr 8 and 0xff).toByte()) + rest.copyOfRange(0, Blufi.FRAGMENT_SIZE)
                rest = rest.copyOfRange(Blufi.FRAGMENT_SIZE, rest.size)
            } else {
                body = rest
                rest = ByteArray(0)
            }
            val length = body.size
            val crc = Crc16.compute(0, byteArrayOf(sequence.toByte(), length.toByte()) + body)
            val encrypted = aesOfb(key, sequence, body)
            val control = Blufi.CTRL_ENCRYPTED or Blufi.CTRL_CHECKSUM or (if (isFrag) Blufi.CTRL_FRAG else 0)
            frames += BlufiFrame(
                byteArrayOf(typeByte(packageType, subType), control.toByte(), sequence.toByte(), length.toByte()) +
                    encrypted + byteArrayOf((crc and 0xff).toByte(), (crc shr 8 and 0xff).toByte()),
                sequence,
                true,
            )
        } while (rest.isNotEmpty())
        return frames
    }

    private fun typeByte(packageType: Int, subType: Int): Byte = ((subType shl 2) or packageType).toByte()

    private fun frame(packageType: Int, subType: Int, control: Int, seq: Int, data: ByteArray): ByteArray =
        byteArrayOf(typeByte(packageType, subType), control.toByte(), seq.toByte(), data.size.toByte()) + data
}

/** 设备公钥一律按 128 字节（1024 位）处理：带长度前缀的取后 128，不够的左边补零。 */
fun normalizeDevicePub(raw: ByteArray): ByteArray {
    if (raw.size == 128) return raw
    if (raw.size > 128) return raw.copyOfRange(raw.size - 128, raw.size)
    return ByteArray(128 - raw.size) + raw
}

/** 解析设备上报的一帧（不做重组）。 */
fun parseFrame(raw: ByteArray, key: ByteArray?): ParsedFrame? {
    if (raw.size < 4) return null
    val typeByte = raw[0].toInt() and 0xff
    val control = raw[1].toInt() and 0xff
    val seq = raw[2].toInt() and 0xff
    val length = raw[3].toInt() and 0xff
    if (raw.size < 4 + length) return null
    val type = typeByte and 0x03
    val subType = typeByte shr 2
    val encrypted = control and Blufi.CTRL_ENCRYPTED != 0
    val frag = control and Blufi.CTRL_FRAG != 0
    var body = raw.copyOfRange(4, 4 + length)
    if (encrypted) {
        if (key == null) return null
        body = aesOfb(key, seq, body)
    }
    return ParsedFrame(type, subType, body, frag, encrypted)
}

fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

fun hexToBytes(hex: String): ByteArray {
    val out = ByteArray(hex.length / 2)
    for (i in out.indices) {
        out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
    return out
}
