package com.piliang.batch.prov

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.net.wifi.WifiManager
import kotlinx.coroutines.delay

/**
 * 读周围 WiFi 名称，供配网页点选 SSID。
 *
 * Android 要求：Android 13+ 需要 NEARBY_WIFI_DEVICES（或定位）权限，
 * 更低版本需要 ACCESS_FINE_LOCATION；系统「定位服务」没开时也读不到列表。
 */
class WifiScanner(private val context: Context) {
    private val manager: WifiManager? = context.getSystemService(WifiManager::class.java)

    /** 系统定位服务是否开启（Android 10+ 拿 WiFi 扫描结果的前提）。 */
    fun isLocationEnabled(): Boolean {
        val location = context.getSystemService(LocationManager::class.java) ?: return false
        return location.isLocationEnabled
    }

    @SuppressLint("MissingPermission")
    suspend fun scan(timeoutMs: Long = 8_000): List<String> {
        val wifi = manager ?: error("这台手机没有 WiFi 模块")
        if (!wifi.isWifiEnabled) error("手机 WiFi 没开：先打开 WiFi 再搜索")
        if (!isLocationEnabled()) {
            error("系统「定位服务」没开，安卓不允许读取 WiFi 列表：打开定位后重试，或手动输入名称")
        }

        runCatching { wifi.startScan() }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val results = runCatching { wifi.scanResults }.getOrElse { error ->
                if (error is SecurityException) throw error
                emptyList()
            }
            val names = sanitizeWifiNames(results.map { it.SSID })
            if (names.isNotEmpty()) return names
            delay(500)
        }
        return emptyList()
    }

    companion object {
        /** 去掉空名、系统占位名，去重并按名称排序。 */
        fun sanitizeWifiNames(raw: List<String?>): List<String> = raw
            .mapNotNull { it?.trim() }
            .filter { it.isNotEmpty() && !it.equals("<unknown ssid>", ignoreCase = true) }
            .distinct()
            .sorted()
    }
}
