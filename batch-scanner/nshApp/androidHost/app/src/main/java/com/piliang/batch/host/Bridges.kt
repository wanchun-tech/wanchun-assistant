package com.piliang.batch.host

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import com.longbridge.nsh.NshHostReply
import android.util.Log
import com.longbridge.nsh.NshView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** 宿主把原生能力注册成 NSH 的 host 方法：TSX 用 host.call 调，事件用 nsh.send 回传。 */
class Bridges(val activity: Activity, private val nsh: NshView) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val tables = TableBridge(this)
    private val provision = ProvisionBridge(this)
    private val camera = CameraBridge(this)
    private val permissionBridge = PermissionBridge(this)

    fun register() {
        handle("app.info") { _, reply ->
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            reply.resolve(
                mapOf(
                    "versionName" to (info.versionName ?: ""),
                    "versionCode" to PackageInfoCompat.getLongVersionCode(info),
                    "packageName" to activity.packageName,
                ),
            )
        }
        handle("device.extract") { data, reply ->
            val raw = (data as? Map<*, *>)?.get("raw") as? String ?: ""
            reply.resolve(com.piliang.batch.shared.extractDeviceId(raw))
        }

        tables.register()
        provision.register()
        camera.registerComponent()
        camera.register()
        permissionBridge.register()
    }

    fun nshRegisterComponent(name: String, factory: (com.longbridge.nsh.NshComponentContext) -> com.longbridge.nsh.NshComponent) {
        nsh.registerComponent(name) { context -> factory(context) }
    }

    fun handle(name: String, handler: (Any?, NshHostReply) -> Unit) {
        nsh.handle(name) { data, reply ->
            try {
                handler(data, reply)
            } catch (error: Exception) {
                // 任何同步异常都要回一句中文错误，否则 TSX 的 promise 永远悬着。
                Log.w("wanchun-host", "host method $name failed", error)
                runCatching { reply.reject(error.message ?: "宿主处理失败：$name") }
            }
        }
    }

    /** 主线程把事件送给 TSX。 */
    fun emit(name: String, data: Any?) {
        activity.runOnUiThread { nsh.send(name, data) }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        tables.onActivityResult(requestCode, resultCode, data)
        camera.onActivityResult(requestCode, resultCode, data)
    }

    fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        permissionBridge.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    fun hasPermission(permission: String): Boolean =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun destroy() {
        tables.destroy()
        provision.destroy()
        camera.destroy()
        scope.cancel()
    }
}
