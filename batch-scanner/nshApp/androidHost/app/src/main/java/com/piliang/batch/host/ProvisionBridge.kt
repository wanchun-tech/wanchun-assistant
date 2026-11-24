package com.piliang.batch.host

import com.piliang.batch.prov.BleScanner
import com.piliang.batch.prov.BlufiSession
import com.piliang.batch.prov.DeviceLocation
import com.piliang.batch.prov.FloorDevices
import com.piliang.batch.prov.HicarayKind
import com.piliang.batch.prov.ProvisionHistoryStore
import com.piliang.batch.prov.ProvisionOutcome
import com.piliang.batch.prov.ProvisionPrefs
import com.piliang.batch.prov.ProvisionRecord
import com.piliang.batch.prov.WifiScanner
import com.piliang.batch.prov.isHicarayDevice
import com.piliang.batch.prov.kFloorDevices
import com.piliang.batch.prov.lookupDevice
import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

/** 内置清单的扁平结构，给 TSX 直接渲染楼层 / 房间 / 床位。 */
@Serializable
data class CatalogBed(val code: String, val bed: String)

@Serializable
data class CatalogRoom(val room: String, val x1: List<CatalogBed>, val l4p: List<CatalogBed>)

@Serializable
data class CatalogFloor(
    val name: String,
    val rooms: List<CatalogRoom>,
    val x1Count: Int,
    val l4pCount: Int,
    val codeCount: Int,
)

@Serializable
data class CatalogLocation(
    val code: String,
    val floor: String,
    val room: String,
    val kind: String,
    val kindLabel: String,
    val bed: String,
    val floorIndex: Int,
    val roomIndex: Int,
    val spotLabel: String,
    val fullLabel: String,
    val shortLabel: String,
    val taskLabel: String,
    val sortKey: String,
)

@Serializable
data class Catalog(val floors: List<CatalogFloor>, val locations: List<CatalogLocation>)

/**
 * 蓝牙扫描 / 逐台配网 / WiFi 列表 / 内置清单 / 配网设置与记录。
 *
 * 协议与 GATT 会话在 shared 的 prov 包里，这里只做线程、事件和持久化。
 */
class ProvisionBridge(private val host: Bridges) {
    private val scanner = BleScanner(host.activity)
    private val wifiScanner = WifiScanner(host.activity)
    private val prefs = ProvisionPrefs(host.activity)
    private val history = ProvisionHistoryStore(host.activity)

    private val devices = ConcurrentHashMap<String, BluetoothDevice>()
    private var scanJob: Job? = null

    fun register() {
        host.handle("ble.status") { _, reply ->
            reply.resolve(mapOf("enabled" to scanner.isBluetoothEnabled()))
        }

        host.handle("ble.scan.start") { data, reply ->
            if (scanJob != null) {
                reply.reject("正在扫描，请等本轮结束")
                return@handle
            }
            if (!scanner.isBluetoothEnabled()) {
                reply.reject("手机蓝牙没开，先打开蓝牙再扫描")
                return@handle
            }
            val duration = ((data as? Map<*, *>)?.get("durationMs") as? Number)?.toLong() ?: 20_000L
            scanJob = host.scope.launch {
                try {
                    scanner.scan(duration) { hit ->
                        val location = lookupDevice(hit.name)
                        devices[hit.name] = hit.device
                        host.emit(
                            "ble.scan",
                            mapOf(
                                "data" to JsonCoding.encode(
                                    ScanHitPayload(
                                        name = hit.name,
                                        rssi = hit.rssi,
                                        known = location != null,
                                        location = location?.let { locationPayload(it, hit.name) },
                                    ),
                                ),
                            ),
                        )
                    }
                    host.emit("ble.scan.end", mapOf("data" to JsonCoding.encode(ScanEndPayload(devices.size, null))))
                } catch (error: Exception) {
                    host.emit(
                        "ble.scan.end",
                        mapOf("data" to JsonCoding.encode(ScanEndPayload(devices.size, error.message ?: "扫描失败"))),
                    )
                } finally {
                    scanJob = null
                }
            }
            reply.resolve(true)
        }

        host.handle("ble.scan.stop") { _, reply ->
            scanJob?.cancel()
            scanJob = null
            reply.resolve(true)
        }

        host.handle("ble.provision") { data, reply ->
            val map = data as? Map<*, *>
            val name = (map?.get("name") as? String)?.trim().orEmpty()
            val ssid = (map?.get("ssid") as? String)?.trim().orEmpty()
            val password = (map?.get("password") as? String).orEmpty()
            val retry = (map?.get("retry") as? Boolean) ?: true
            if (!isHicarayDevice(name)) {
                reply.reject("不是希卡立设备：$name")
                return@handle
            }
            if (ssid.isBlank()) {
                reply.reject("请先填写 WiFi 名称")
                return@handle
            }
            val device = devices[name] ?: scanner.adapter?.getRemoteDevice(name)
            if (device == null) {
                reply.reject("设备不在本次扫描列表里，重新扫描后再试")
                return@handle
            }
            host.scope.launch {
                var attempts = 0
                var outcome = provisionOnce(device, name, ssid, password)
                attempts = 1
                if (!outcome.success && retry) {
                    host.emit("ble.progress", mapOf("data" to JsonCoding.encode(ProgressPayload(name, "第 1 次失败，重试一次"))))
                    delay(1200)
                    outcome = provisionOnce(device, name, ssid, password)
                    attempts = 2
                }
                val record = ProvisionRecord(
                    t = System.currentTimeMillis(),
                    c = name,
                    l = lookupDevice(name)?.taskLabel ?: name,
                    ok = outcome.success,
                    m = outcome.message,
                    s = ssid,
                    a = attempts,
                )
                history.add(record)
                host.emit(
                    "ble.result",
                    mapOf(
                        "data" to JsonCoding.encode(
                            ProvisionResultPayload(
                                name = name,
                                ok = outcome.success,
                                message = outcome.message,
                                attempts = attempts,
                                requestId = (map?.get("requestId") as? String).orEmpty(),
                            ),
                        ),
                    ),
                )
            }
            reply.resolve(true)
        }

        host.handle("wifi.scan") { _, reply ->
            host.scope.launch {
                try {
                    reply.resolve(JsonCoding.encode(wifiScanner.scan()))
                } catch (error: Exception) {
                    reply.reject(error.message ?: "搜索 WiFi 失败")
                }
            }
        }

        host.handle("catalog.get") { _, reply ->
            reply.resolve(JsonCoding.encode(catalog()))
        }

        host.handle("prov.prefs.get") { _, reply ->
            reply.resolve(
                JsonCoding.encode(
                    ProvisionPrefsPayload(
                        ssid = prefs.ssid,
                        password = prefs.password,
                        concurrency = prefs.concurrency,
                        retryOnce = prefs.retryOnce,
                    ),
                ),
            )
        }

        host.handle("prov.prefs.set") { data, reply ->
            val map = (data as? Map<*, *>)?.get("prefs") as? Map<*, *> ?: emptyMap<Any, Any>()
            (map["ssid"] as? String)?.let { prefs.ssid = it }
            (map["password"] as? String)?.let { prefs.password = it }
            (map["concurrency"] as? Number)?.let { prefs.concurrency = it.toInt() }
            (map["retryOnce"] as? Boolean)?.let { prefs.retryOnce = it }
            if (map["clearWifi"] == true) prefs.clearWifi()
            reply.resolve(
                JsonCoding.encode(
                    ProvisionPrefsPayload(
                        ssid = prefs.ssid,
                        password = prefs.password,
                        concurrency = prefs.concurrency,
                        retryOnce = prefs.retryOnce,
                    ),
                ),
            )
        }

        host.handle("prov.history.load") { _, reply ->
            reply.resolve(JsonCoding.encode(history.load()))
        }

        host.handle("prov.history.add") { data, reply ->
            val text = (data as? Map<*, *>)?.get("record") as? String
            if (text.isNullOrBlank()) {
                reply.reject("缺少记录内容")
                return@handle
            }
            reply.resolve(JsonCoding.encode(history.add(JsonCoding.decode<ProvisionRecord>(text))))
        }

        host.handle("prov.history.clear") { _, reply ->
            history.clear()
            reply.resolve(true)
        }
    }

    private suspend fun provisionOnce(
        device: BluetoothDevice,
        name: String,
        ssid: String,
        password: String,
    ): ProvisionOutcome {
        return BlufiSession(
            context = host.activity.applicationContext,
            device = device,
            ssid = ssid,
            password = password,
            onLog = { line ->
                host.emit("ble.progress", mapOf("data" to JsonCoding.encode(ProgressPayload(name, line))))
            },
        ).run()
    }

    private fun catalog(): Catalog {
        val floors = kFloorDevices.map { floor: FloorDevices ->
            CatalogFloor(
                name = floor.name,
                rooms = floor.rooms.map { room ->
                    CatalogRoom(
                        room = room.room,
                        x1 = room.x1.map { CatalogBed(it.code, it.bed) },
                        l4p = room.l4p.map { CatalogBed(it.code, it.bed) },
                    )
                },
                x1Count = floor.x1Count,
                l4pCount = floor.l4pCount,
                codeCount = floor.codes.size,
            )
        }
        val locations = kFloorDevices.flatMapIndexed { floorIndex, floor ->
            floor.rooms.flatMapIndexed { roomIndex, room ->
                val x1 = room.x1.map { bed ->
                    locationPayload(
                        DeviceLocation(floor.name, room.room, HicarayKind.X1, floorIndex, roomIndex, bed.bed),
                        bed.code,
                    )
                }
                val l4p = room.l4p.map { bed ->
                    locationPayload(
                        DeviceLocation(floor.name, room.room, HicarayKind.L4P, floorIndex, roomIndex),
                        bed.code,
                    )
                }
                x1 + l4p
            }
        }
        return Catalog(floors = floors, locations = locations)
    }

    private fun locationPayload(location: DeviceLocation, code: String): CatalogLocation = CatalogLocation(
        code = code,
        floor = location.floor,
        room = location.room,
        kind = location.kind.name,
        kindLabel = location.kind.label,
        bed = location.bed,
        floorIndex = location.floorIndex,
        roomIndex = location.roomIndex,
        spotLabel = location.spotLabel,
        fullLabel = location.fullLabel,
        shortLabel = location.shortLabel,
        taskLabel = location.taskLabel,
        sortKey = location.sortKey,
    )

    fun destroy() {
        scanJob?.cancel()
        scanJob = null
    }
}

@Serializable
private data class ScanHitPayload(
    val name: String,
    val rssi: Int,
    val known: Boolean,
    val location: CatalogLocation?,
)

@Serializable
private data class ScanEndPayload(val count: Int, val error: String?)

@Serializable
private data class ProgressPayload(val name: String, val line: String)

@Serializable
private data class ProvisionResultPayload(
    val name: String,
    val ok: Boolean,
    val message: String,
    val attempts: Int,
    val requestId: String,
)

@Serializable
private data class ProvisionPrefsPayload(
    val ssid: String,
    val password: String,
    val concurrency: Int,
    val retryOnce: Boolean,
)
