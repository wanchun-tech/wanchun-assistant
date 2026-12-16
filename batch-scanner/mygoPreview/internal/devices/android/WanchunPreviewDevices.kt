package dev.mygo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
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
        val progress = linkedMapOf<String, JSONObject>()
        var paused=false
        var job: Job? = null
        var lifecycle: LifecycleEventObserver? = null
        var locationRequest: ActivityResultLauncher<Array<String>>? = null
    }

    private var active: Operation? = null
    private var discovered = emptyMap<String, String>()
    private var cancelledThrough = 0L

    private var voice: android.speech.tts.TextToSpeech?=null
    private var workspace: Workspace? = null
    override fun call(method: String, args: JSONObject, reply: PluginReply) {
        if(method=="feedback"){
            val app=PluginHost.activity?.applicationContext
            if(app!=null){
                if(args.optBoolean("sound")) runCatching {
                    val tone=android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC,60)
                    tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP,100)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({tone.release()},250)
                }
                if(args.optBoolean("voice")){
                    fun speak(){voice?.speak(args.optString("speech"),android.speech.tts.TextToSpeech.QUEUE_FLUSH,null,"next")}
                    if(voice==null) voice=android.speech.tts.TextToSpeech(app){if(it==0)speak()} else speak()
                }
            }
            reply.success(null)
            return
        }
        if (method == "workspace") {
            val host = PluginHost.activity as? ComponentActivity
            if (host == null) { reply.failure(PluginFailure("NoActivity","页面不可用")); return }
            host.runOnUiThread {
                if (args.has("assets")) {
                    workspace = Workspace(host,{active?.let(::cancel)},{active?.paused=it}).also { it.open(args,reply) }
                } else if (args.has("progress")) {
                    workspace?.send(args.getJSONObject("progress"))
                    reply.success(null)
                } else workspace?.resume(args,reply) ?: reply.failure(PluginFailure("Closed","页面已关闭"))
            }
            return
        }
        if (method == "filesDirectory") {
            val directory = PluginHost.activity?.filesDir
            if (directory == null) {
                reply.failure(PluginFailure("NoActivity", "应用存储不可用"))
            } else {
                reply.success(JSONObject().put("path", directory.absolutePath))
            }
            return
        }
        if (method == "provisionData" || method == "clearHistory" || method == "preferences") {
            val activity = PluginHost.activity
            if (activity == null) {
                reply.failure(PluginFailure("NoActivity", "配网记录不可用"))
            } else {
                try {
                    val store = ProvisionStore(activity,args.optString("Site","legacy"))
                    if (method == "clearHistory") {
                        check(active == null)
                        store.clearHistory()
                        reply.success(null)
                        return
                    }
                    val settings = store.settings()
                    if (method == "preferences") {
                        check(active==null)
                        store.saveSettings(settings.optString("ssid"),settings.optString("password"),
                            args.getInt("concurrency").coerceIn(1,5),args.getBoolean("retryOnce"))
                        reply.success(null)
                        return
                    }
                    reply.success(JSONObject().put("concurrency", settings.optInt("concurrency", 3))
                        .put("networks",JSONArray(store.networks().keys().asSequence().toList())).put("ssid",settings.optString("ssid")).put("retryOnce", settings.optBoolean("retryOnce", true)).put("history", store.history()).put("latest", store.snapshot()))
                } catch (_: Exception) {
                    reply.failure(PluginFailure("ReadFailed", "无法读取配网设置或历史"))
                }
            }
            return
        }
        val id = args.optString("id").toLongOrNull()
        if (id == null || id <= 0) {
            reply.failure(PluginFailure("InvalidOperation", "设备操作标识无效"))
            return
        }
        if (method == "progress") {
            val progress = active?.takeIf { it.id == id.toString() }?.progress
            reply.success(JSONObject().put("progress", JSONArray(progress?.values.orEmpty())))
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
        if (method != "scan" && method != "provision" && method != "wifi") {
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
                discovered = emptyMap()
                cancel(operation)
            }
        }
        operation.lifecycle = observer
        (activity as? LifecycleOwner)?.lifecycle?.addObserver(observer)
        if (method == "scan") {
            discovered = emptyMap()
            requestScanPermissions(operation)
            return
        }

        if (method == "wifi") {
            try {
                wifi(operation, args)
            } catch (_: Exception) {
                fail(operation, "WifiFailed", "无法更新网络设置")
            }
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
                    startBatch(operation, args)
                } catch (_: Exception) {
                    fail(operation, "Unavailable", "无法启动配网")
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
        requestPreciseLocation(operation, "scan", { fineGranted, coarseGranted ->
            when {
                fineGranted -> run(operation) { scan(operation) }
                coarseGranted -> fail(operation, "ApproximateOnly", "当前仅允许大致定位。请在系统设置中启用精确定位后重新扫描")
                else -> fail(operation, "LocationDenied", "未允许定位权限，请在系统设置中允许使用期间的精确定位后重新扫描")
            }
        }, { fail(operation, "Unavailable", "无法申请扫描所需的定位权限") })
    }

    private fun requestPreciseLocation(
        operation: Operation, purpose: String,
        complete: (fineGranted: Boolean, coarseGranted: Boolean) -> Unit,
        unavailable: () -> Unit,
    ) {
        if (operation.locationRequest != null) return
        val activity = operation.activity as? ComponentActivity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            unavailable()
            return
        }
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        if (activity.checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED) {
            complete(true, true)
            return
        }
        try {
            // 宿主的权限帮助函数会滤掉已授予的大致定位。申请升级时仍须把两项一起交给系统。
            val launcher = activity.activityResultRegistry.register(
                "wanchun-preview-$purpose-location-${operation.id}",
                ActivityResultContracts.RequestMultiplePermissions(),
            ) {
                if (active !== operation) return@register
                operation.locationRequest?.unregister()
                operation.locationRequest = null
                complete(activity.checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED,
                    activity.checkSelfPermission(coarse) == PackageManager.PERMISSION_GRANTED)
            }
            operation.locationRequest = launcher
            launcher.launch(arrayOf(fine, coarse))
        } catch (_: RuntimeException) {
            operation.locationRequest?.unregister()
            operation.locationRequest = null
            unavailable()
        }
    }

    private suspend fun scan(operation: Operation): JSONObject {
        val nearby = discoverDevices(operation.activity)
        discovered = nearby.associate { it.address to it.name }
        return JSONObject().put("devices", JSONArray().apply {
            nearby.forEach { device ->
                put(JSONObject().put("address", device.address).put("name", device.name).put("rssi", device.rssi))
            }
        })
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun wifi(op: Operation, args: JSONObject) {
        val mode = args.getString("mode")
        val activity = op.activity
        if (mode == "current" || mode == "nearby") {
            requestPreciseLocation(op, "wifi", { fine, _ ->
                try {
                    require(fine)
                    val names = if (mode == "current") listOfNotNull(currentSSID(activity))
                    else activity.applicationContext.getSystemService(WifiManager::class.java)
                        ?.scanResults.orEmpty().filter { it.frequency in 2400..2500 }
                        .sortedByDescending { it.level }.map { it.SSID }.filter { it.isNotBlank() }.distinct()
                    if (release(op)) op.reply.success(JSONObject().put("names", JSONArray(names)))
                } catch (_: Exception) {
                    fail(op, "PermissionDenied", "请打开定位并允许精确位置权限")
                }
            }, { fail(op, "Unavailable", "无法申请定位权限") })
            return
        }
        val store = ProvisionStore(activity, args.getString("Site"))
        val name = args.getString("name")
        require(name.isNotBlank() && name.toByteArray().size <= 32)
        val settings = store.settings()
        if (mode == "forget") store.forget(name) else {
            val secret = when (mode) {
                "reuse" -> if (store.networks().has(name)) store.networks().getString(name) else {
                    require(settings.optString("ssid") == name)
                    settings.getString("password")
                }
                "open" -> ""
                "save" -> args.getString("password").also { require(it.isNotEmpty()) }
                else -> error("mode")
            }
            store.saveSettings(name, secret, settings.optInt("concurrency", 3), settings.optBoolean("retryOnce", true))
        }
        if (release(op)) op.reply.success(JSONObject())
    }

    private fun startBatch(operation: Operation, args: JSONObject) {
        val array = args.optJSONArray("addresses") ?: JSONArray()
        val addresses = (0 until array.length()).map { array.optString(it) }.distinct()
        if (addresses.isEmpty() || addresses.any { it !in discovered || !BluetoothAdapter.checkBluetoothAddress(it) }) {
            fail(operation, "NotFound", "只允许给本次扫描到的设备配网，请重新扫描")
            return
        }
        val store = ProvisionStore(operation.activity, args.optString("Site", "legacy"))
        store.history()
        val settings = store.settings()
        val network = settings.optString("ssid")
        require(network.isNotBlank())
        val secret = settings.optString("password")
        val retry = args.optBoolean("retryOnce")
        val concurrency = args.optInt("concurrency", 1).coerceIn(1, 5)
        val labels = args.optJSONObject("labels") ?: JSONObject()
        val tableCodes = args.optJSONObject("tableCodes") ?: JSONObject()
        run(operation) { provision(operation, addresses, network, secret, retry, concurrency, labels, tableCodes, store) }
    }

    @Suppress("DEPRECATION")
    private fun currentSSID(context: Context): String? = try {
        context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
            ?.removeSurrounding("\"")?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
    } catch (_: SecurityException) {
        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun provision(
        operation: Operation,
        addresses: List<String>,
        ssid: String,
        password: String,
        retryOnce: Boolean,
        concurrency: Int,
        labels: JSONObject,
        tableCodes: JSONObject,
        store: ProvisionStore,
    ): JSONObject {
        val adapter = operation.activity.getSystemService(BluetoothManager::class.java)?.adapter
            ?: error("蓝牙不可用")
        fun update(address: String, message: String) {
            operation.progress[address] = JSONObject().put("address", address).put("message", message)
        }
        addresses.forEach { update(it, "等待") }
        val results = runBatch(addresses, concurrency, retryOnce,
            attempt = { address, attempt ->
                while(operation.paused) kotlinx.coroutines.delay(200)
                update(address, if (attempt == 1) "正在配网" else "正在重试")
                store.checkpoint(JSONObject().put("code", tableCodes.optString(address, discovered[address].orEmpty())).put("label",labels.optString(address))
                    .put("ssid",ssid).put("t",System.currentTimeMillis()).put("ok",false)
                    .put("message","待复查：任务中断或未收到结果"))
                val device = adapter.getRemoteDevice(address)
                BlufiSession(operation.activity.applicationContext, device, ssid, password, onLog={ line ->
                    val phase = when {
                        line.startsWith("连接中") -> "连接"
                        line.startsWith("安全协商完成") -> "下发 WiFi"
                        line.startsWith("安全协商") -> "安全协商"
                        line.startsWith("已下发") -> "等待联网"
                        else -> null
                    }
                    if(phase!=null) update(address,phase)
                }).run()
            },
            completed = { address, attempts, result ->
                val record = JSONObject().put("t", System.currentTimeMillis())
                    .put("code", tableCodes.optString(address, discovered[address].orEmpty())).put("label", labels.optString(address, discovered[address].orEmpty()))
                    .put("ssid", ssid).put("ok", result.success).put("attempts", attempts)
                    .put("message", result.message)
                try {
                    store.addRecord(record)
                } catch (_: Exception) {
                    throw IllegalStateException("设备已返回结果，但保存配网历史失败")
                }
                update(address, (if (result.success) "成功：" else "失败：") + result.message)
                record.put("address", address)
            },
        )
        return JSONObject().put("results", JSONArray(results))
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
        return true
    }
}
