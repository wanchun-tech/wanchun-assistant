package com.piliang.batch.host

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.longbridge.nsh.NshComponent
import com.longbridge.nsh.NshComponentContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * TSX 里的实时取景框：`<QrCamera paused={…} onCode={…} />`。
 *
 * Kotlin 只负责 CameraX 预览和 ML Kit 识别，识别到的原文整条发回 TSX；
 * 停不停、要不要继续扫都由 TSX 决定。
 */
class QrCameraComponent(private val nsh: NshComponentContext) : NshComponent {
    private val context = nsh.context
    private val root = FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        setBackgroundColor(0xFF0C120F.toInt())
    }
    private val preview = PreviewView(context).apply {
        scaleType = PreviewView.ScaleType.FILL_CENTER
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
    }

    private val lifecycleOwner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val scanner: BarcodeScanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )
    private val lastCode = AtomicReference("")
    private val lastTime = AtomicLong(0)

    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var paused = false
    private var destroyed = false
    private var started = false
    private var attachListener: View.OnAttachStateChangeListener? = null

    init {
        root.addView(preview)
        lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
                start()
            }

            override fun onViewDetachedFromWindow(view: View) {
                lifecycleOwner.registry.currentState = Lifecycle.State.DESTROYED
                stopCamera()
            }
        }
        root.addOnAttachStateChangeListener(attachListener)
        // TSX 在相机卡片可见时挂载组件；直接启动，挂上窗口后再绑一次。
        root.post { start() }
    }

    override fun view(): View = root

    override fun setProp(name: String, value: Any?) {
        when (name) {
            "paused" -> {
                paused = value == true
                if (!paused) lastCode.set("")
            }
        }
    }

    @Synchronized
    private fun start() {
        if (started || destroyed || provider != null) return
        started = true
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (destroyed) return@addListener
            try {
                val cameraProvider = future.get()
                // 没有可用相机（模拟器常见）就别绑了，直接回一句可读的失败。
                if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    nsh.emit("error", mapOf("message" to "这台设备没有可用的后置相机，改用手动输入或拍照识别"))
                    return@addListener
                }
                provider = cameraProvider
                val usePreview = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis = imageAnalysis
                imageAnalysis.setAnalyzer(executor) { proxy -> analyze(proxy) }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    usePreview,
                    imageAnalysis,
                )
                nsh.emit("ready", mapOf("ok" to true))
            } catch (error: Exception) {
                nsh.emit("error", mapOf("message" to (error.message ?: "相机打不开，可以改用手动输入")))
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (paused || destroyed || media == null) {
            proxy.close()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastTime.get() < 650) {
            proxy.close()
            return
        }
        val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        scanner.process(image)
            .addOnSuccessListener { codes ->
                if (paused || destroyed) return@addOnSuccessListener
                val raw = codes.firstOrNull()?.rawValue?.trim().orEmpty()
                if (raw.isNotBlank() && (raw != lastCode.get() || System.currentTimeMillis() - lastTime.get() > 1800)) {
                    lastCode.set(raw)
                    lastTime.set(System.currentTimeMillis())
                    nsh.emit("code", mapOf("raw" to raw))
                }
            }
            .addOnCompleteListener { proxy.close() }
    }

    @Synchronized
    private fun stopCamera() {
        analysis?.clearAnalyzer()
        analysis = null
        provider?.unbindAll()
        provider = null
        started = false
    }

    override fun destroy() {
        destroyed = true
        attachListener?.let { root.removeOnAttachStateChangeListener(it) }
        stopCamera()
        scanner.close()
        executor.shutdown()
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
