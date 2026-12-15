package dev.mygo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.content.Context
import android.net.wifi.WifiManager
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
        val progress = linkedMapOf<String, JSONObject>()
        var paused=false
        var job: Job? = null
        var dialog: AlertDialog? = null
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
                        .put("networks",JSONArray(store.networks().keys().asSequence().toList())).put("ssid",settings.optString("ssid")).put("retryOnce", settings.optBoolean("retryOnce", true)).put("history", store.snapshot()))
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
        if (method != "scan" && method != "provision" && method != "saveSettings") {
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

        if (method == "saveSettings") {
            try {
                prompt(operation, args, saveOnly = true)
            } catch (_: RuntimeException) {
                fail(operation, "SettingsUnavailable", "无法打开配网设置")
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
                    prompt(operation, args)
                } catch (_: Exception) {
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

    private fun prompt(operation: Operation, args: JSONObject, saveOnly: Boolean = false) {
        val array = args.optJSONArray("addresses") ?: JSONArray()
        val addresses = (0 until array.length()).map { array.optString(it) }.distinct()
        if (!saveOnly && (addresses.isEmpty() || addresses.any { it !in discovered || !BluetoothAdapter.checkBluetoothAddress(it) })) {
            fail(operation, "NotFound", "只允许给本次扫描到的设备配网，请重新扫描")
            return
        }
        val activity = operation.activity
        val store = ProvisionStore(activity,args.optString("Site","legacy"))
        val settings = store.settings()
        if (!saveOnly) store.history() // Surface damaged history before starting connections.
        val chosen = args.optString("network")
        val ssid = EditText(activity).apply {
            hint = "Wi-Fi 名称"
            isSingleLine = true
            setText(chosen.ifBlank { settings.optString("ssid") })
        }
        val password = EditText(activity).apply {
            hint = "Wi-Fi 密码（开放网络可留空）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSingleLine = true
            setText(if(chosen.isBlank()) settings.optString("password") else store.networks().optString(chosen))
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(ssid)
            addView(password)
            addView(android.widget.Button(activity).apply {
                text="附近的 2.4 GHz 网络"
                setOnClickListener {
                    requestPreciseLocation(operation,"wifi",{ fine,_ ->
                        val names=if(fine) runCatching {
                            @Suppress("DEPRECATION")
                            activity.applicationContext.getSystemService(WifiManager::class.java).scanResults
                                .filter { it.frequency in 2400..2500 }.map { it.SSID }.filter { it.isNotBlank() }.distinct().sorted()
                        }.getOrDefault(emptyList()) else emptyList()
                        if(names.isEmpty()) ssid.error="系统暂无附近网络，请开启定位或手动填写"
                        else AlertDialog.Builder(activity).setItems(names.toTypedArray()) { _, i ->
                            ssid.setText(names[i]);password.setText(store.networks().optString(names[i]))
                        }.show()
                    },{ssid.error="无法申请定位权限"})
                }
            })
            val networks=store.networks()
            val options=networks.keys().asSequence().toList().sorted().toTypedArray()
            addView(android.widget.Button(activity).apply {
                text="选择已存网络（保存后设为默认）"
                setOnClickListener {
                    AlertDialog.Builder(activity).setItems(options) { _, i ->
                        ssid.setText(options[i])
                        password.setText(networks.optString(options[i]))
                    }.show()
                }
            })
            if(saveOnly) addView(android.widget.Button(activity).apply {
                text="移除已存网络"
                setOnClickListener {
                    AlertDialog.Builder(activity).setTitle("选择要移除的网络").setItems(options) { _, i ->
                        runCatching { store.forget(options[i]) }.onSuccess {
                            if(release(operation)) operation.reply.success(null)
                        }.onFailure { ssid.error="未能删除网络" }
                    }.show()
                }
            })
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (saveOnly) "Wi-Fi 设置" else if (addresses.size == 1) "单台 Wi-Fi 配网" else "给 ${addresses.size} 台设备配网")
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setNegativeButton("取消", null)
            .setNeutralButton("读取当前 Wi-Fi", null)
            .setPositiveButton(if (saveOnly) "保存设置" else "开始", null)
            .create()
        operation.dialog = dialog
        dialog.setOnDismissListener {
            password.text.clear()
            operation.dialog = null
            if (operation.job == null) fail(operation, "Cancelled", "已取消")
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            requestPreciseLocation(operation, "wifi", { fineGranted, _ ->
                val connected = if (fineGranted) currentSSID(activity) else null
                when {
                    !fineGranted -> ssid.error = "读取 Wi-Fi 名称需要精确定位，也可手动输入"
                    connected == null -> ssid.error = "无法读取当前 Wi-Fi，请确认 Wi-Fi 已连接且系统定位已开启，也可手动输入"
                    connected != ssid.text.toString() -> {
                        ssid.setText(connected)
                        password.text.clear()
                    }
                }
            }, { ssid.error = "无法申请定位权限，请手动输入 Wi-Fi 名称" })
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val network = ssid.text.toString()
            if (!saveOnly && network.isBlank()) {
                ssid.error = "请输入 Wi-Fi 名称"
                return@setOnClickListener
            }
            val secret = password.text.toString()
            val concurrency = args.optInt("concurrency", 1).coerceIn(1, 5)
            val retry = args.optBoolean("retryOnce")
            val saveBatchOptions = saveOnly || args.optBoolean("batch")
            try {
                val previousConcurrency = settings.optInt("concurrency", 5)
                val previousRetry = settings.optBoolean("retryOnce", true)
                store.saveSettings(network, secret, if (saveBatchOptions) concurrency else previousConcurrency,
                    if (saveBatchOptions) retry else previousRetry)
            } catch (_: Exception) {
                ssid.error = "无法保存配网设置"
                return@setOnClickListener
            }
            password.text.clear()
            if (saveOnly) {
                if (release(operation)) operation.reply.success(null)
                return@setOnClickListener
            }
            val labels = args.optJSONObject("labels") ?: JSONObject()
            run(operation) { provision(operation, addresses, network, secret, retry, concurrency, labels, store) }
            dialog.dismiss()
        }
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
                store.checkpoint(JSONObject().put("code",discovered[address]).put("label",labels.optString(address))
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
                    .put("code", discovered[address]).put("label", labels.optString(address, discovered[address].orEmpty()))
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
        operation.dialog?.dismiss()
        return true
    }
}
