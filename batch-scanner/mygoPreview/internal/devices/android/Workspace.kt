package dev.mygo

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.*
import org.json.JSONArray
import org.json.JSONObject

// Only serve bundled resources. Native commands never go through a remote origin.
internal class Workspace(private val host: ComponentActivity,private val cancelOperation:()->Unit, private val pauseOperation:(Boolean)->Unit) : DefaultLifecycleObserver {
    private val browser = WebView(host)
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
            override fun onPermissionRequest(request: PermissionRequest) {
                if(request.origin.toString()==origin && request.resources.contentEquals(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))) {
                    PluginHost.requestPermissions(arrayOf(android.Manifest.permission.CAMERA)) { granted ->
                        if(granted) request.grant(request.resources) else request.deny()
                    }
                } else request.deny()
            }
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if(m.messageLevel()==ConsoleMessage.MessageLevel.ERROR) android.util.Log.e("Workspace","Script error at line "+m.lineNumber())
                return true
            }
        }
        browser.addJavascriptInterface(object {
            @JavascriptInterface fun pause(value:Boolean){host.runOnUiThread{pauseOperation(value)}}
            @JavascriptInterface fun cancel(){host.runOnUiThread{cancelOperation()}}
            @JavascriptInterface fun post(payload: String) {
                host.runOnUiThread {
                    val reply = pending ?: return@runOnUiThread
                    val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return@runOnUiThread
                    pending = null
                    if(obj.optString("action")=="native") dispose()
                    reply.success(obj)
                }
            }
            @JavascriptInterface fun decode(jpeg: String): String {
                if(jpeg.length>1800000) return "[]"
                return runCatching {
                    val bytes = Base64.decode(jpeg,Base64.DEFAULT)
                    val bitmap = BitmapFactory.decodeByteArray(bytes,0,bytes.size)
                    val w=bitmap.width
                    val h=bitmap.height
                    val pixels=IntArray(w*h)
                    bitmap.getPixels(pixels,0,w,0,0,w,h)
                    bitmap.recycle()
                    JSONArray(QrImageDecoder.decodeRgb(w,h,pixels).toList()).toString()
                }.getOrDefault("[]")
            }
        },"Wanchun")
        val frame=FrameLayout(host)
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
    override fun onResume(owner: LifecycleOwner) { browser.onResume() }
    override fun onDestroy(owner: LifecycleOwner) {
        pending?.success(JSONObject().put("action","closed"))
        dispose()
    }
    private fun dispose(){
        host.lifecycle.removeObserver(this)
        back.remove()
        val frame=browser.parent as? ViewGroup
        (frame?.parent as? ViewGroup)?.removeView(frame)
        frame?.removeView(browser)
        browser.destroy()
    }
}