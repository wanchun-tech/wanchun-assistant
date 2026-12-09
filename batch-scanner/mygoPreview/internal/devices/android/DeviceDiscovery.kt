package dev.mygo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal data class NearbyDevice(val address: String, val name: String, val rssi: Int)

private const val SCAN_DURATION_MS = 10_000L

internal fun isProvisioningDevice(name: String): Boolean {
    val compact = name.uppercase(Locale.ROOT).filterNot { it == '-' || it == '_' || it == ' ' }
    return listOf("X1", "X2", "L4P").any { compact.startsWith(it) && !compact.startsWith(it + "LTE") }
}

@SuppressLint("MissingPermission")
internal suspend fun discoverDevices(context: Context): List<NearbyDevice> {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    val scanner = adapter?.bluetoothLeScanner ?: error("蓝牙不可用，请确认手机蓝牙已开启")
    val devices = linkedMapOf<String, NearbyDevice>()
    val failed = CompletableDeferred<Int>()
    val main = Handler(Looper.getMainLooper())
    var scanning = true
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            main.post {
                if (!scanning) return@post
                val name = result.scanRecord?.deviceName?.trim().orEmpty().ifEmpty {
                    runCatching { result.device.name.orEmpty().trim() }.getOrDefault("")
                }
                if (!isProvisioningDevice(name)) return@post
                val address = result.device.address.uppercase(Locale.ROOT)
                devices[address] = NearbyDevice(address, name, result.rssi)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            failed.complete(errorCode)
        }
    }

    scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    try {
        val errorCode = withTimeoutOrNull(SCAN_DURATION_MS) { failed.await() }
        if (errorCode != null) error("扫描失败（错误码 $errorCode）")
        return devices.values.sortedWith(compareBy({ it.name.uppercase(Locale.ROOT) }, { it.address }))
    } finally {
        scanning = false
        runCatching { scanner.stopScan(callback) }
    }
}
