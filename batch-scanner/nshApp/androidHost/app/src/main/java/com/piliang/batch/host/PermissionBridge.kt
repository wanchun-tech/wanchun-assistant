package com.piliang.batch.host

import android.Manifest
import android.os.Build

/** 运行时权限：按用途申请，结果回传 TSX；系统已经拒绝过的不再重复弹。 */
class PermissionBridge(private val host: Bridges) {
    private val pending = mutableMapOf<Int, (Boolean) -> Unit>()
    private var nextCode = 9000

    fun register() {
        host.handle("perm.request") { data, reply ->
            val kinds = ((data as? Map<*, *>)?.get("kinds") as? List<*>)
                ?.mapNotNull { it as? String } ?: emptyList()
            val needed = kinds.flatMap { permissionsFor(it) }
                .distinct()
                .filterNot { host.hasPermission(it) }
            if (needed.isEmpty()) {
                reply.resolve(mapOf("granted" to true, "missing" to ""))
                return@handle
            }
            val code = nextCode++
            pending[code] = { granted ->
                pending.remove(code)
                reply.resolve(
                    mapOf(
                        "granted" to granted,
                        "missing" to needed.joinToString(","),
                    ),
                )
            }
            host.activity.requestPermissions(needed.toTypedArray(), code)
        }
    }

    fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        val callback = pending[requestCode] ?: return
        val allGranted = grantResults.isNotEmpty() && grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
        callback(allGranted)
    }

    private fun permissionsFor(kind: String): List<String> = when (kind) {
        "ble" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        "wifi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        "camera" -> listOf(Manifest.permission.CAMERA)
        else -> emptyList()
    }
}
