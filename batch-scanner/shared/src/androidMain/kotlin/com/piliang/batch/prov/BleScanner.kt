package com.piliang.batch.prov

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.delay

/** 扫到的一台设备（广播名 / 信号 / 原始 BluetoothDevice）。 */
data class ScanHit(val name: String, val rssi: Int, val device: BluetoothDevice)

/** BLE 扫描：只负责扫，是否属于希卡立由调用方用 [isHicarayDevice] 判断。 */
class BleScanner(private val context: Context) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    val adapter: BluetoothAdapter? get() = manager?.adapter

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    suspend fun scan(durationMs: Long, onHit: (ScanHit) -> Unit) {
        val scanner = adapter?.bluetoothLeScanner ?: error("蓝牙不可用，请确认手机蓝牙已开启")
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        var failure: String? = null
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = nameOf(result)
                if (name.isBlank()) return
                onHit(ScanHit(name, result.rssi, result.device))
            }

            override fun onScanFailed(errorCode: Int) {
                failure = "扫描失败（错误码 $errorCode），请关掉蓝牙再打开后重试"
            }
        }
        scanner.startScan(null, settings, callback)
        try {
            delay(durationMs)
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
        failure?.let { error(it) }
    }

    @SuppressLint("MissingPermission")
    private fun nameOf(result: ScanResult): String {
        val advertised = result.scanRecord?.deviceName
        if (!advertised.isNullOrBlank()) return advertised.trim()
        return runCatching { result.device.name.orEmpty().trim() }.getOrDefault("")
    }
}
