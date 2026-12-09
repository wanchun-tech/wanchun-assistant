package dev.mygo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class WanchunPreviewDevices : MyGoPlugin {
    private class Operation(val id: String, val activity: Activity, val reply: PluginReply) {
        var job: Job? = null
        var dialog: AlertDialog? = null
        var lifecycle: LifecycleEventObserver? = null
        var locationRequest: ActivityResultLauncher<Array<String>>? = null
    }

    private var active: Operation? = null
    private var discovered = emptySet<String>()
    private var cancelledThrough = 0L

    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        val id = args.optString("id").toLongOrNull()
        if (id == null || id <= 0) {
            reply.failure(PluginFailure("InvalidOperation", "设备操作标识无效"))
            return
        }
        if (method == "cancel") {
            cancelledThrough = maxOf(cancelledThrough, id)
            active?.takeIf { it.id == id.toString() }?.let(::cancel)
            reply.success(JSONObject())
            return
        }
        if (id <= cancelledThrough) {
            reply.failure(PluginFailure("Cancelled", "已取消"))
            return
        }
        if (method != "scan" && method != "provision") {
            reply.failure(PluginFailure("NoMethod", "不支持此设备操作"))
            return
        }
        val activity = PluginHost.activity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            reply.failure(PluginFailure("NoActivity", "设备页面不可用"))
            return
        }
        if (active != null) {
            reply.failure(PluginFailure("Busy", "上一项设备操作尚未结束"))
            return
        }
        val operation = Operation(id.toString(), activity, reply)
        active = operation
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                discovered = emptySet()
                cancel(operation)
            }
        }
        operation.lifecycle = observer
        (activity as? LifecycleOwner)?.lifecycle?.addObserver(observer)
        if (method == "scan") {
            discovered = emptySet()
            requestScanPermissions(operation)
            return
        }

        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        }
        try {
            PluginHost.requestPermissions(permissions) { granted ->
                if (active !== operation) return@requestPermissions
                if (!granted) {
                    fail(operation, "PermissionDenied", "请在系统设置中允许发现附近设备所需的权限")
                    return@requestPermissions
                }
                try {
                    prompt(operation, args)
                } catch (_: RuntimeException) {
                    fail(operation, "Unavailable", "无法打开配网确认")
                }
            }
        } catch (_: IllegalStateException) {
            fail(operation, "Unavailable", "无法申请设备发现权限")
        }
    }

    private fun requestScanPermissions(operation: Operation) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            requestScanLocation(operation)
            return
        }
        try {
            PluginHost.requestPermissions(
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT),
            ) { granted ->
                if (active !== operation) return@requestPermissions
                if (granted) {
                    requestScanLocation(operation)
                } else {
                    fail(operation, "NearbyDenied", "未允许附近设备权限，请在系统设置中允许后重新扫描")
                }
            }
        } catch (_: RuntimeException) {
            fail(operation, "Unavailable", "无法申请附近设备权限")
        }
    }

    private fun requestScanLocation(operation: Operation) {
        val activity = operation.activity as? ComponentActivity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            fail(operation, "NoActivity", "设备页面不可用")
            return
        }
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        if (activity.checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED) {
            run(operation) { scan(operation) }
            return
        }
        try {
            // 宿主的权限帮助函数会滤掉已授予的大致定位。申请升级时仍须把两项一起交给系统。
            val launcher = activity.activityResultRegistry.register(
                "wanchun-preview-scan-location-${operation.id}",
                ActivityResultContracts.RequestMultiplePermissions(),
            ) {
                if (active !== operation) return@register
                operation.locationRequest?.unregister()
                operation.locationRequest = null
                when {
                    activity.checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED ->
                        run(operation) { scan(operation) }
                    activity.checkSelfPermission(coarse) == PackageManager.PERMISSION_GRANTED ->
                        fail(operation, "ApproximateOnly", "当前仅允许大致定位。请在系统设置中启用精确定位后重新扫描")
                    else -> fail(operation, "LocationDenied", "未允许定位权限，请在系统设置中允许使用期间的精确定位后重新扫描")
                }
            }
            operation.locationRequest = launcher
            launcher.launch(arrayOf(fine, coarse))
        } catch (_: RuntimeException) {
            fail(operation, "Unavailable", "无法申请扫描所需的定位权限")
        }
    }

    private suspend fun scan(operation: Operation): JSONObject {
        val nearby = discoverDevices(operation.activity)
        discovered = nearby.map { it.address }.toSet()
        return JSONObject().put("devices", JSONArray().apply {
            nearby.forEach { device ->
                put(JSONObject().put("address", device.address).put("name", device.name).put("rssi", device.rssi))
            }
        })
    }

    private fun prompt(operation: Operation, args: JSONObject) {
        val array = args.optJSONArray("addresses") ?: JSONArray()
        val addresses = (0 until array.length()).map { array.optString(it) }.distinct()
        if (addresses.isEmpty() || addresses.any { it !in discovered || !BluetoothAdapter.checkBluetoothAddress(it) }) {
            fail(operation, "NotFound", "只允许给本次扫描到的设备配网，请重新扫描")
            return
        }
        val activity = operation.activity
        val ssid = EditText(activity).apply {
            hint = "Wi-Fi 名称"
            isSingleLine = true
        }
        val password = EditText(activity).apply {
            hint = "Wi-Fi 密码（开放网络可留空）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSingleLine = true
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(ssid)
            addView(password)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (addresses.size == 1) "单台 Wi-Fi 配网" else "给 ${addresses.size} 台设备配网")
            .setView(content)
            .setNegativeButton("取消", null)
            .setPositiveButton("开始", null)
            .create()
        operation.dialog = dialog
        dialog.setOnDismissListener {
            password.text.clear()
            operation.dialog = null
            if (operation.job == null) fail(operation, "Cancelled", "已取消")
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val network = ssid.text.toString()
            if (network.isBlank()) {
                ssid.error = "请输入 Wi-Fi 名称"
                return@setOnClickListener
            }
            val secret = password.text.toString()
            password.text.clear()
            run(operation) { provision(operation, addresses, network, secret, args.optBoolean("retryOnce")) }
            dialog.dismiss()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun CoroutineScope.provision(
        operation: Operation,
        addresses: List<String>,
        ssid: String,
        password: String,
        retryOnce: Boolean,
    ): JSONObject {
        val adapter = operation.activity.getSystemService(BluetoothManager::class.java)?.adapter
            ?: error("蓝牙不可用")
        val results = JSONArray()
        for (address in addresses) {
            ensureActive()
            val device = adapter.getRemoteDevice(address)
            var attempts = 1
            var result = BlufiSession(operation.activity.applicationContext, device, ssid, password).run()
            if (!result.success && retryOnce) {
                ensureActive()
                attempts++
                result = BlufiSession(operation.activity.applicationContext, device, ssid, password).run()
            }
            results.put(JSONObject().put("address", address).put("ok", result.success)
                .put("attempts", attempts).put("message", result.message))
        }
        return JSONObject().put("results", results)
    }

    private fun run(operation: Operation, work: suspend CoroutineScope.() -> JSONObject) {
        if (active !== operation) return
        val job = CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.LAZY) {
            try {
                val result = work()
                ensureActive()
                if (release(operation)) operation.reply.success(result)
            } catch (_: CancellationException) {
                fail(operation, "Cancelled", "已取消")
            } catch (_: SecurityException) {
                fail(operation, "PermissionDenied", "设备权限已变更，请检查系统设置")
            } catch (error: IllegalStateException) {
                fail(operation, "DeviceUnavailable", error.message ?: "设备连接不可用")
            } catch (_: RuntimeException) {
                fail(operation, "Failed", "安卓设备操作失败")
            }
        }
        operation.job = job
        job.start()
    }

    private fun cancel(operation: Operation) {
        val job = operation.job
        if (job != null) {
            job.cancel()
        } else {
            fail(operation, "Cancelled", "已取消")
        }
    }

    private fun fail(operation: Operation, code: String, message: String) {
        if (release(operation)) operation.reply.failure(PluginFailure(code, message))
    }

    private fun release(operation: Operation): Boolean {
        if (active !== operation) return false
        active = null
        operation.locationRequest?.unregister()
        operation.locationRequest = null
        operation.lifecycle?.let { (operation.activity as? LifecycleOwner)?.lifecycle?.removeObserver(it) }
        operation.dialog?.dismiss()
        return true
    }
}
