package dev.mygo

import android.annotation.SuppressLint
import android.app.Activity
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.*
import org.json.JSONObject

// Only serve bundled resources. Native commands never go through a remote origin.
internal class Workspace(private val host: ComponentActivity,private val cancelOperation:()->Unit, private val pauseOperation:(Boolean)->Unit) : DefaultLifecycleObserver {
    private val frame=FrameLayout(host)
    private val prefs=host.getSharedPreferences("workspace_ui",0)
    private var darkTheme=prefs.getBoolean("dark",false)
    private var scanning=false
    @Suppress("DEPRECATION")
    private fun updateBars(){
        val light=!darkTheme && !scanning
        val color=android.graphics.Color.parseColor(if(scanning) "#101726" else if(darkTheme) "#0C121D" else "#F4F6FA")
        frame.setBackgroundColor(color)
        host.window.statusBarColor=color
        host.window.navigationBarColor=color
        val bars=androidx.core.view.WindowCompat.getInsetsController(host.window,frame)
        bars.isAppearanceLightStatusBars=light
        bars.isAppearanceLightNavigationBars=light
    }
    private val browser = WebView(host)
    private val camera = WorkspaceCamera(host) { data ->
        browser.evaluateJavascript("window.cameraEvent && window.cameraEvent("+JSONObject.quote(data.toString())+")", null)
    }
    private var pending: PluginReply? = null
    private val origin = "https://workspace.invalid/"
    private val back = object: OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            browser.evaluateJavascript("window.backPage && backPage()") {
                if (it != "true") host.moveTaskToBack(true)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun open(args: JSONObject, reply: PluginReply) {
        pending = reply
        val assets = args.getJSONObject("assets")
        browser.settings.apply {
            javaScriptEnabled = true
            setSupportZoom(false)
            builtInZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        browser.webViewClient = object: WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val path = request.url.toString().removePrefix(origin)
                val mime = when(path) {
                    "index.html" -> "text/html"
                    "styles.css" -> "text/css"
                    "app.js" -> "application/javascript"
                    else -> return WebResourceResponse("text/plain","utf-8",null)
                }
                return WebResourceResponse(mime,"utf-8",assets.getString(path).byteInputStream())
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (url == origin+"index.html") send(args.getJSONObject("data"))
            }
        }
        browser.webChromeClient = object: WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if(m.messageLevel()==ConsoleMessage.MessageLevel.ERROR) android.util.Log.e("Workspace","Script error at line "+m.lineNumber())
                return true
            }
        }
        browser.addJavascriptInterface(object {
            @JavascriptInterface fun diagnose():String {
                val bluetooth=runCatching { host.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter?.isEnabled }.getOrNull()
                val wifi=runCatching { host.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).isWifiEnabled }.getOrNull()
                val location=runCatching { android.provider.Settings.Secure.getInt(host.contentResolver,"location_mode")!=0 }.getOrNull()
                val cameraAllowed=host.checkSelfPermission(android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED
                fun state(v:Boolean?)=when(v){true->"开启";false->"关闭";else->"不可用或未授权"}
                return "蓝牙 "+state(bluetooth)+" · Wi-Fi "+state(wifi)+" · 定位 "+state(location)+" · 相机权限 "+state(cameraAllowed)
            }
            @JavascriptInterface fun bars(dark:Boolean,scan:Boolean){
                host.runOnUiThread{
                    if(!host.isDestroyed){
                        if(darkTheme!=dark)prefs.edit().putBoolean("dark",dark).apply()
                        darkTheme=dark
                        scanning=scan
                        updateBars()
                    }
                }
            }
            @JavascriptInterface fun pause(value:Boolean){host.runOnUiThread{pauseOperation(value)}}
            @JavascriptInterface fun cancel(){host.runOnUiThread{cancelOperation()}}
            @JavascriptInterface fun post(payload: String) {
                host.runOnUiThread {
                    val reply = pending ?: return@runOnUiThread
                    val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@runOnUiThread
                    pending = null
                    reply.success(obj)
                }
            }
            @JavascriptInterface fun cameraControl(id: Int, op: String, x: Double, y: Double) {
                host.runOnUiThread {
                    if (!host.isDestroyed) camera.command(id, op, x, y)
                }
            }
        },"Wanchun")
        updateBars()
        browser.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        updateBars()
        frame.addView(camera.view)
        frame.addView(browser)
        frame.setOnApplyWindowInsetsListener { v,i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)
            i
        }
        host.addContentView(frame,ViewGroup.LayoutParams(-1,-1))
        frame.requestApplyInsets()
        host.onBackPressedDispatcher.addCallback(host,back)
        host.lifecycle.addObserver(this)
        browser.loadUrl(origin+"index.html")
    }
    fun resume(args: JSONObject, reply: PluginReply) {
        pending = reply
        send(args.getJSONObject("data"))
    }
    fun send(data: JSONObject) {
        browser.evaluateJavascript("window.receiveNative("+JSONObject.quote(data.toString())+")",null)
    }
    override fun onPause(owner: LifecycleOwner) { browser.onPause() }
    override fun onResume(owner: LifecycleOwner) { browser.onResume(); updateBars() }
    override fun onDestroy(owner: LifecycleOwner) {
        pending?.success(JSONObject().put("action","closed"))
        dispose()
    }
    private fun dispose(){
        camera.destroy()
        host.lifecycle.removeObserver(this)
        back.remove()
        val frame=browser.parent as? ViewGroup
        (frame?.parent as? ViewGroup)?.removeView(frame)
        frame?.removeView(browser)
        browser.destroy()
    }
}