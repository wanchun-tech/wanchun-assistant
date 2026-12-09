package dev.mygo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothDevice.PHY_LE_1M_MASK
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** 单台设备的配网结果。 */
data class ProvisionOutcome(val success: Boolean, val message: String) {
    companion object {
        fun ok(message: String = "已联网") = ProvisionOutcome(true, message)
        fun fail(message: String) = ProvisionOutcome(false, message)
    }

    val text: String get() = if (success) "成功：$message" else "失败：$message"
}

/**
 * 单台设备的 BluFi 配网会话（ESP-Blufi / 希卡立 X1、L4P）。
 *
 * 流程与小程序、wanchun-ble-prov 的实现一致：连接 → 找配网服务/特征 → 订阅通知 →
 * DH 协商 → 下发 opmode → 下发 SSID → 下发密码 → 结束帧 → 等设备回报 WiFi 连接状态。
 */
@SuppressLint("MissingPermission")
class BlufiSession(
    private val context: Context,
    private val device: BluetoothDevice,
    private val ssid: String,
    private val password: String,
    private val onLog: (String) -> Unit = {},
) {
    private val codec = BlufiCodec()
    private val dh = DhKeyPair.generate()

    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var sessionKey: ByteArray? = null
    private var connectionFailure: IllegalStateException? = null

    /** 按子类型分开攒分片，避免把别的帧拼进公钥。 */
    private val reassembly = mutableMapOf<Int, MutableList<Byte>>()

    private var connected: CompletableDeferred<Unit>? = null
    private var servicesReady: CompletableDeferred<Unit>? = null
    private var notifyReady: CompletableDeferred<Int>? = null
    private var writeDone: CompletableDeferred<Int>? = null
    private var negotiated: CompletableDeferred<ByteArray>? = null
    private var wifiResult: CompletableDeferred<ProvisionOutcome>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (this@BlufiSession.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                val error = IllegalStateException("蓝牙连接断开（GATT $status）")
                connectionFailure = error
                connected?.completeExceptionally(error)
                servicesReady?.completeExceptionally(error)
                notifyReady?.completeExceptionally(error)
                writeDone?.completeExceptionally(error)
                negotiated?.completeExceptionally(error)
                wifiResult?.completeExceptionally(error)
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) connected?.complete(Unit)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (this@BlufiSession.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                servicesReady?.completeExceptionally(IllegalStateException("服务发现失败（status $status）"))
                return
            }
            if (pickCharacteristics(gatt)) {
                servicesReady?.complete(Unit)
            } else {
                servicesReady?.completeExceptionally(IllegalStateException("没找到配网服务/特征（FF01/FF02），确认设备处于配网模式"))
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (this@BlufiSession.gatt !== gatt || characteristic != writeCharacteristic) return
            writeDone?.complete(status)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (this@BlufiSession.gatt !== gatt || descriptor.characteristic != notifyCharacteristic) return
            notifyReady?.complete(status)
        }

        @Deprecated("Android 13 起由三参数版本回调")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (this@BlufiSession.gatt !== gatt || characteristic != notifyCharacteristic) return
            onRawValue(characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (this@BlufiSession.gatt !== gatt || characteristic != notifyCharacteristic) return
            onRawValue(value)
        }
    }

    suspend fun run(): ProvisionOutcome {
        reset()
        return try {
            provision()
        } catch (error: TimeoutCancellationException) {
            ProvisionOutcome.fail("超时")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ProvisionOutcome.fail(friendly(error))
        } finally {
            cleanup()
        }
    }

    private fun reset() {
        connected = CompletableDeferred()
        servicesReady = CompletableDeferred()
        negotiated = CompletableDeferred()
        wifiResult = CompletableDeferred()
        writeDone = null
        notifyReady = null
        sessionKey = null
        connectionFailure = null
        reassembly.clear()
        writeCharacteristic = null
        notifyCharacteristic = null
    }

    private suspend fun provision(): ProvisionOutcome {
        onLog("连接中…")
        gatt = device.connectGatt(
            context, false, callback, BluetoothDevice.TRANSPORT_LE,
            PHY_LE_1M_MASK, Handler(Looper.getMainLooper()),
        )
            ?: return ProvisionOutcome.fail("无法建立蓝牙连接，请确认手机蓝牙已开启")

        val isConnected = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected!!.await() }
        if (isConnected == null) {
            return ProvisionOutcome.fail("连接超时：设备不在附近或信号太弱（也可能被别的手机连着）。靠近到 1 米内再试")
        }

        onLog("已连接，发现服务…")
        connectionFailure?.let { throw it }
        if (!gatt!!.discoverServices()) return ProvisionOutcome.fail("无法开始读取蓝牙服务")
        val services = withTimeoutOrNull(10_000) { servicesReady!!.await() }
        if (services == null) {
            return ProvisionOutcome.fail("连上了但读不到配网服务：确认设备在配网模式（长按配网键 3 秒）")
        }

        onLog("订阅通知…")
        if (!enableNotify()) {
            return ProvisionOutcome.fail("连上了但订阅通知失败：关掉手机蓝牙再打开，然后重试")
        }

        // 1. 协商长度帧（与小程序一致：这里写 263，实际载荷 264 字节）
        write(codec.buildNegTotalLen(128 + 1 + 128 + 6).bytes)
        delay(40)

        // 2. 协商载荷（分片）
        val payload = byteArrayOf(0x01) +
            byteArrayOf(0x00, 0x80.toByte()) + hexToBytes(Blufi.DH_P_HEX) +
            byteArrayOf(0x00, 0x01, Blufi.DH_G.toByte()) +
            byteArrayOf(0x00, 0x80.toByte()) + dh.publicKeyBytes
        val frames = codec.buildNegPayload(payload)
        onLog("安全协商（${frames.size} 片）…")
        for (frame in frames) {
            write(frame.bytes)
            delay(30)
        }

        // 3. 等设备回协商应答
        val devicePublicKey = withTimeoutOrNull(NEGOTIATE_TIMEOUT_MS) { negotiated!!.await() }
            ?: return ProvisionOutcome.fail("设备未回安全协商应答")
        sessionKey = dh.deriveMd5Key(normalizeDevicePub(devicePublicKey))
        onLog("安全协商完成")

        // 4. 下发 opmode（STA 模式）
        send(codec.buildEncryptedControlFrame(Blufi.SUBTYPE_WIFI_MODE, byteArrayOf(0x01), sessionKey!!))
        // 5. SSID
        send(codec.buildEncryptedDataFrame(Blufi.SUBTYPE_SET_SSID, ssid.toByteArray(), sessionKey!!))
        // 6. 密码
        send(codec.buildEncryptedDataFrame(Blufi.SUBTYPE_SET_PWD, password.toByteArray(), sessionKey!!))
        // 7. 结束帧
        write(codec.buildEnd().bytes)
        onLog("已下发 WiFi 信息，等待设备联网…")

        return withTimeoutOrNull(WIFI_TIMEOUT_MS) { wifiResult!!.await() }
            ?: ProvisionOutcome.fail("设备未回报联网结果（超时）")
    }

    private suspend fun send(frames: List<BlufiFrame>) {
        for (frame in frames) {
            write(frame.bytes)
            delay(20)
        }
    }

    /** 写入一帧；收不到回调或状态非 0 时重试一次，仍失败就抛错。 */
    private suspend fun write(bytes: ByteArray) {
        for (attempt in 1..2) {
            connectionFailure?.let { throw it }
            val done = CompletableDeferred<Int>()
            writeDone = done
            val characteristic = writeCharacteristic ?: error("配网特征未就绪")
            val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt!!.writeCharacteristic(characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                if (gatt!!.writeCharacteristic(characteristic)) BluetoothGatt.GATT_SUCCESS else -1
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                delay(300)
                continue
            }
            val result = withTimeoutOrNull(4_000) { done.await() } ?: -1
            if (result == BluetoothGatt.GATT_SUCCESS) return
            delay(300)
        }
        error("蓝牙写入失败，请靠近设备后重试")
    }

    /** 订阅通知：CCCD 写入偶尔返回 201/133（GATT 忙），等一会儿重试。 */
    private suspend fun enableNotify(): Boolean {
        val characteristic = notifyCharacteristic ?: return false
        val gatt = gatt ?: return false
        for (attempt in 1..4) {
            connectionFailure?.let { throw it }
            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                delay(250L * attempt)
                continue
            }
            val descriptor = characteristic.getDescriptor(CCCD_UUID)
                ?: return true // 没有 CCCD 说明该特征本身就是通知式，直接算成功
            val done = CompletableDeferred<Int>()
            notifyReady = done
            val value = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(descriptor)
            }
            if (started) {
                val status = withTimeoutOrNull(3_000) { done.await() } ?: -1
                if (status == BluetoothGatt.GATT_SUCCESS) return true
            }
            onLog("蓝牙通道还占着（第 $attempt 次），等一下重来…")
            delay(250L * attempt)
        }
        return false
    }

    private fun pickCharacteristics(gatt: BluetoothGatt): Boolean {
        for (service in gatt.services) {
            var write: BluetoothGattCharacteristic? = null
            var notify: BluetoothGattCharacteristic? = null
            for (characteristic in service.characteristics) {
                val uuid = characteristic.uuid.toString().uppercase()
                if (uuid.contains("FF01")) write = characteristic
                if (uuid.contains("FF02")) notify = characteristic
            }
            if (write != null && notify != null) {
                writeCharacteristic = write
                notifyCharacteristic = notify
                onLog("配网服务 ${service.uuid}")
                return true
            }
        }
        return false
    }

    private fun onRawValue(raw: ByteArray) {
        val frame = parseFrame(raw, sessionKey) ?: return
        val buffer = reassembly.getOrPut(frame.subType) { mutableListOf() }
        if (frame.fragmented) {
            // 设备的分片帧每片载荷前 2 字节都是内容长度，逐片都要剥
            if (frame.payload.size > 2) {
                frame.payload.copyOfRange(2, frame.payload.size).forEach { buffer.add(it) }
            }
            return
        }
        if (buffer.isEmpty()) {
            dispatch(frame.type, frame.subType, frame.payload)
            return
        }
        frame.payload.forEach { buffer.add(it) }
        val data = buffer.toByteArray()
        buffer.clear()
        dispatch(frame.type, frame.subType, data)
    }

    private fun dispatch(type: Int, subType: Int, payload: ByteArray) {
        when (subType) {
            Blufi.SUBTYPE_NEG -> {
                val key = normalizeDevicePub(payload)
                onLog("协商应答 ${payload.size} 字节 → 取 ${key.size} 字节")
                if (payload.size != 128 && payload.size != 130) {
                    onLog("⚠ 协商应答长度异常，正常应为 128（或带 2 字节长度前缀的 130）")
                }
                negotiated?.complete(payload)
            }

            Blufi.SUBTYPE_WIFI_STATUS -> {
                val outcome = if (payload.size == 3) {
                    ProvisionOutcome.fail("设备连不上这个 WiFi（密码或频段不对）")
                } else {
                    ProvisionOutcome.ok()
                }
                wifiResult?.complete(outcome)
            }

            Blufi.SUBTYPE_ERROR_REPORT -> {
                val code = if (payload.isEmpty()) -1 else payload[0].toInt() and 0xff
                wifiResult?.complete(
                    ProvisionOutcome.fail("设备报告异常：${errorName(code)}（码 $code，${payload.size} 字节）"),
                )
            }
        }
    }

    private fun errorName(code: Int): String = when (code) {
        0x00 -> "序号错位 sequence error"
        0x01 -> "数据校验不过 checksum error（多半是会话密钥算错了）"
        0x02 -> "解密失败 decrypt error"
        0x03 -> "加密失败 encrypt error"
        0x04 -> "初始化加密失败 init security error"
        0x05 -> "DH 内存分配失败"
        0x06 -> "DH 参数错"
        0x07 -> "读参数失败"
        0x08 -> "生成公钥失败"
        0x09 -> "数据格式不对 data format error"
        0x0a -> "MD5 计算失败"
        0x0b -> "WiFi 扫描失败"
        else -> "未知错误码"
    }

    private fun friendly(error: Throwable): String {
        val text = error.message.orEmpty()
        return when {
            text.contains("GATT 133") || text.contains("133") -> "蓝牙链路卡住（GATT 133）：关掉手机蓝牙再打开，然后重试"
            text.contains("断开") -> "连接中途断开：信号太弱，或设备刚被别的手机连上。靠近后重试"
            text.isBlank() -> "蓝牙异常，请靠近设备后重试"
            else -> text
        }
    }

    private suspend fun cleanup() {
        val current = gatt ?: return
        gatt = null
        // 不再写一次关闭通知：那笔 CCCD 写会在断开后悬着，下次连接就报 GATT 忙
        withContext(NonCancellable) {
            delay(120)
            runCatching { current.disconnect() }
            runCatching { current.close() }
        }
    }

    private companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CONNECT_TIMEOUT_MS = 30_000L
        const val NEGOTIATE_TIMEOUT_MS = 15_000L
        const val WIFI_TIMEOUT_MS = 50_000L
    }
}
