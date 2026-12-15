package dev.mygo

internal sealed interface BlufiReport {
    class Negotiated(val payload: ByteArray) : BlufiReport
    class Wifi(val outcome: ProvisionOutcome) : BlufiReport
}

internal class BlufiReports {
    private val fragments = mutableMapOf<Int, MutableList<Byte>>()

    fun clear() = fragments.clear()

    fun accept(raw: ByteArray, key: ByteArray?): BlufiReport? {
        val frame = parseFrame(raw, key) ?: return null
        if (frame.fragmented) {
            val buffer = fragments.getOrPut(frame.subType) { mutableListOf() }
            frame.payload.drop(2).forEach(buffer::add)
            return null
        }
        val previous = fragments.remove(frame.subType)
        val payload = if (previous == null) frame.payload else previous.toByteArray() + frame.payload
        return when (frame.subType) {
            Blufi.SUBTYPE_NEG -> BlufiReport.Negotiated(payload)
            Blufi.SUBTYPE_WIFI_STATUS -> BlufiReport.Wifi(when {
                payload.size < 3 -> ProvisionOutcome.fail("待复查：状态回报不完整")
                payload[1].toInt()==1 -> ProvisionOutcome.fail("设备未连接 WiFi，请核对网络与密码")
                payload.size>=4 && payload[1].toInt()==0 -> ProvisionOutcome.ok()
                else -> ProvisionOutcome.fail("待复查：未确认联网状态")
            })
            Blufi.SUBTYPE_ERROR_REPORT -> {
                val code = payload.firstOrNull()?.toInt()?.and(0xff) ?: 0xff
                BlufiReport.Wifi(ProvisionOutcome.fail("设备报告异常：${errorName(code)}（码 $code，${payload.size} 字节）"))
            }
            else -> null
        }
    }
}

internal suspend fun retryNotification(
    pause: suspend (Long) -> Unit,
    subscribe: suspend (Int) -> Boolean,
): Boolean {
    for (attempt in 1..4) {
        if (subscribe(attempt)) return true
        if (attempt < 4) pause(250L * attempt)
    }
    return false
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
