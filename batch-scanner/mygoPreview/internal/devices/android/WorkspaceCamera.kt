package dev.mygo

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Size
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal class WorkspaceCamera(private val host: ComponentActivity, private val emit: (JSONObject) -> Unit) {
    val view = PreviewView(host).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        visibility = View.GONE
    }
    private val main = ContextCompat.getMainExecutor(host)
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var session = 0
    private var focusId = 0
    private var pendingTap: Pair<Float,Float>? = null
    private var lastFrame = 0L
    private val scanner = lazy { labelScanner() }
    private val reader by scanner

    private fun send(key: String, value: Any) {
        if (session != 0) emit(JSONObject().put("session", session).put(key, value))
    }

    fun stop() {
        session = 0
        focusId++
        pendingTap = null
        analysis?.clearAnalyzer()
        camera?.cameraControl?.enableTorch(false)
        if (preview != null) provider?.unbind(*listOfNotNull(preview, analysis).toTypedArray())
        camera = null
        preview = null
        analysis = null
        view.visibility = View.GONE
    }

    fun destroy() {
        stop()
        if (scanner.isInitialized()) reader.close()
    }

    fun command(id: Int, op: String, x: Double, y: Double) {
        if (op == "open") {
            stop()
            session = id
            val height = (view.parent as FrameLayout).let { it.height - it.paddingTop - it.paddingBottom }
            view.layoutParams = FrameLayout.LayoutParams(-1, (height * x.coerceIn(0.1, 1.0)).toInt())
            view.visibility = View.VISIBLE
            if (ContextCompat.checkSelfPermission(host, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                start(id)
            } else PluginHost.requestPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
                if (id == session) {
                    if (granted) start(id) else send("error", true)
                }
            }
            return
        }
        if (id != session) return
        if (op == "stop") { stop(); return }
        val cam = camera
        if (cam == null) {
            if (op == "focus") pendingTap = x.toFloat() to y.toFloat()
            return
        }
        when (op) {
            "focus" -> focus(cam, x.toFloat(), y.toFloat())
            "zoom" -> cam.cameraControl.setZoomRatio(x.toFloat().coerceIn(1f, cam.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f))
            "torch" -> {
                if (!cam.cameraInfo.hasFlashUnit()) { send("noFlash", true); return }
                val result = cam.cameraControl.enableTorch(x > 0)
                result.addListener({
                    if (cam === camera) runCatching { result.get(); send("torch", x > 0) }.onFailure { send("noFlash", true) }
                }, main)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun start(id: Int) {
        if (session != id) return
        if (view.isLayoutRequested || view.width == 0 || view.height == 0) {
            view.postOnAnimation { start(id) }
            return
        }
        val future = ProcessCameraProvider.getInstance(host)
        future.addListener({
            if (session != id) return@addListener
            runCatching {
                val p = future.get()
                provider = p
                val live = Preview.Builder().build()
                preview = live
                live.surfaceProvider = view.surfaceProvider
                val frames = ImageAnalysis.Builder().setTargetResolution(Size(1920,1080))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis = frames
                frames.setAnalyzer(main) { analyze(it, id) }
                val group = UseCaseGroup.Builder().addUseCase(live).addUseCase(frames)
                view.viewPort?.let { group.setViewPort(it) }
                val cam = p.bindToLifecycle(host, CameraSelector.DEFAULT_BACK_CAMERA, group.build())
                camera = cam
                send("maxZoom", cam.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f)
                pendingTap?.let { (x,y) -> focus(cam,x,y) }
                pendingTap = null
                // Keep CameraX continuous AF active until the user requests a point.
            }.onFailure { send("error", true) }
        }, main)
    }

    private fun focus(cam: Camera, x: Float, y: Float) {
        val token = ++focusId
        val started = SystemClock.elapsedRealtime()
        fun current() = camera === cam && token == focusId
        fun finish(status: String) {
            if (!current()) return
            focusId++
            send("focus", status)
        }
        fun attempt(retry: Boolean) {
            if (!current()) return
            val elapsed = SystemClock.elapsedRealtime() - started
            if (view.previewStreamState.value != PreviewView.StreamState.STREAMING && elapsed < 1500) {
                view.postDelayed({ attempt(retry) }, 80)
                return
            }
            val point = view.meteringPointFactory.createPoint(
                view.width * x.coerceIn(.01f,.99f), view.height * y.coerceIn(.01f,.99f),
                if (retry) .22f else .12f)
            val af = FocusMeteringAction.FLAG_AF
            val afOnly = FocusMeteringAction.Builder(point, af).build()
            if (!cam.cameraInfo.isFocusMeteringSupported(afOnly)) {
                finish("unsupported")
                return
            }
            val flags = if (retry) af else af or FocusMeteringAction.FLAG_AE
            val action = FocusMeteringAction.Builder(point, flags)
                .setAutoCancelDuration(4, TimeUnit.SECONDS).build()
            val future = cam.cameraControl.startFocusAndMetering(action)
            future.addListener({
                if (current()) {
                    if (runCatching { future.get().isFocusSuccessful }.getOrDefault(false)) {
                        finish("ok")
                    } else if (!retry) {
                        cam.cameraControl.cancelFocusAndMetering()
                        view.postDelayed({ attempt(true) }, 160)
                    } else finish("retry")
                }
            }, main)
        }
        cam.cameraControl.cancelFocusAndMetering()
        view.postDelayed({ attempt(false) }, 90)
        view.postDelayed({
            if (current()) {
                finish("retry")
                cam.cameraControl.cancelFocusAndMetering()
            }
        }, 6000)
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyze(frame: ImageProxy, id: Int) {
        val image = frame.image
        val now = SystemClock.elapsedRealtime()
        if (image == null || session != id || now-lastFrame < 200) { frame.close(); return }
        lastFrame = now
        try {
            val input = InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees)
            reader.process(input).addOnCompleteListener(main) { task ->
                try {
                    if (session == id && task.isSuccessful) {
                        val rotated = input.rotationDegrees % 180 != 0
                        val cx = (if (rotated) input.height else input.width) / 2.0
                        val cy = (if (rotated) input.width else input.height) / 2.0
                        val texts = task.result.sortedBy { code ->
                            val box = code.boundingBox
                            if (box == null) Double.MAX_VALUE else kotlin.math.hypot(box.exactCenterX() - cx, box.exactCenterY() - cy)
                        }.mapNotNull { it.rawValue?.trim()?.takeIf(String::isNotEmpty) }.distinct()
                        send("codes", JSONArray(texts))
                    }
                } finally { frame.close() }
            }
        } catch (_: Exception) { frame.close(); send("error", true) }
    }
}
