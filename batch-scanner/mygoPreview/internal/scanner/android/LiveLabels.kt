package dev.mygo

import android.os.SystemClock
import android.view.MotionEvent
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

internal class LiveLabels {
    private val sessions = mutableMapOf<Long, Session>()
    private val main get() = ContextCompat.getMainExecutor(PluginHost.context)

    init {
        PluginHost.registerView("field-labels") { context, id, _ ->
            val view = PreviewView(context)
            view.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            val session = Session(id, view)
            sessions[id] = session
            session.start()
            view
        }
    }

    private inner class Session(val id: Long, val view: PreviewView) {
        val capture = ImageCapture.Builder().build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val preview = Preview.Builder().build()
        val reader = labelScanner()
        var provider: ProcessCameraProvider? = null
        var camera: Camera? = null
        private var last = ""
        private var lastTime = 0L
        private var candidate = ""
        private var stableSince=0L
        private var lastGroup=0L
        private var warning = ""

        fun emit(text: String = "", hint: String = "") {
            if (sessions[id] !== this || (hint.isNotEmpty() && warning == hint)) return
            warning = hint
            PluginHost.emit("wanchun_preview_qr","label",JSONObject()
                .put("id",id).put("text",text).put("hint",hint))
        }

        fun start() {
            val future = ProcessCameraProvider.getInstance(view.context)
            future.addListener({
                if (sessions[id] !== this) return@addListener
                runCatching {
                    val owner = PluginHost.activity as LifecycleOwner
                    val p = future.get()
                    provider = p
                    preview.surfaceProvider = view.surfaceProvider
                    analysis.setAnalyzer(main) { analyze(it) }
                    camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
                    view.setOnTouchListener { v, event ->
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            focus(event.x,event.y)
                            v.performClick()
                        }
                        true
                    }
                }.onFailure { emit(hint="无法启动相机，请关闭后重试或从图片识码") }
            }, main)
        }

        @androidx.annotation.OptIn(ExperimentalGetImage::class)
        fun analyze(frame: ImageProxy) {
            val image = frame.image
            if (image == null || sessions[id] !== this) {
                frame.close()
                return
            }
            try {
                val input = InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees)
                reader.process(input).addOnCompleteListener(main) { task ->
                    try {
                        if (!task.isSuccessful) {
                            candidate = ""
                            emit(hint="实时识别暂不可用，可尝试拍照识码")
                        } else {
                            val rotated=input.rotationDegrees%180!=0
                            val values=choices(task.result,if(rotated) input.height else input.width,
                                if(rotated) input.width else input.height)
                            val value=values.singleOrNull()?.text.orEmpty()
                            val now=SystemClock.elapsedRealtime()
                            if(values.size>1 && now-lastGroup>900 && sessions[id]===this){
                                lastGroup=now
                                PluginHost.emit("wanchun_preview_qr","label",JSONObject().put("id",id)
                                    .put("choices",org.json.JSONArray(values.map{it.json()})))
                            }
                            if(candidate!=value) stableSince=now
                            if(value.isNotEmpty() && candidate==value && now-stableSince>=200 && now-lastGroup>900){
                                if(value!=last || now-lastTime>1000) emit(text=value)
                                last=value
                                lastTime=now
                            }
                            candidate=value
                        }
                    } finally { frame.close() }
                }
            } catch (_: Exception) {
                frame.close()
                emit(hint="无法读取画面，请尝试拍照识码")
            }
        }

        fun focus(x: Float,y: Float) = runCatching {
            val point = view.meteringPointFactory.createPoint(x,y)
            val action = FocusMeteringAction.Builder(point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(3,TimeUnit.SECONDS).build()
            camera?.cameraControl?.startFocusAndMetering(action)
        }.getOrNull()

        fun stop() {
            analysis.clearAnalyzer()
            camera?.cameraControl?.enableTorch(false)
            provider?.unbind(preview,analysis,capture)
            reader.close()
            view.setOnTouchListener(null)
        }
    }

    fun call(method: String, args: JSONObject, reply: PluginReply) {
        val id = args.optLong("id")
        val s = sessions[id]
        fun message(text: String) = reply.success(JSONObject().put("message",text))
        if (method == "dispose") {
            sessions.remove(id)?.stop()
            reply.success(null)
            return
        }
        val camera = s?.camera
        if (s == null || camera == null) {
            reply.failure(PluginFailure("NoCamera","请等待相机启动"))
            return
        }
        val info = camera.cameraInfo
        val control = camera.cameraControl
        when (method) {
            "focus" -> {
                val result = s.focus(s.view.width/2f,s.view.height/2f)
                if (result == null) message("此设备不支持手动对焦")
                else result.addListener({
                    message(if (runCatching { result.get().isFocusSuccessful }.getOrDefault(false))
                        "已对焦" else "未能锁定焦点，请调整距离")
                }, main)
            }
            "torch" -> {
                if (!info.hasFlashUnit()) { message("此镜头不支持手电"); return }
                val enable = info.torchState.value != TorchState.ON
                val result = control.enableTorch(enable)
                result.addListener({
                    message(if (runCatching { result.get() }.isFailure) "手电不可用"
                        else if (enable) "手电已打开" else "手电已关闭")
                },main)
            }
            "zoom" -> {
                val zoom = info.zoomState.value
                if (zoom == null) { message("请等待相机启动"); return }
                val ratio = args.optInt("value",1).toFloat().coerceIn(zoom.minZoomRatio,zoom.maxZoomRatio)
                val result = control.setZoomRatio(ratio)
                result.addListener({
                    message(if (runCatching { result.get() }.isSuccess) "当前倍率 ${ratio}×" else "此倍率不可用")
                },main)
            }
            "takePhoto" -> {
                val file = File(PluginHost.context.cacheDir,"${System.nanoTime()}.jpg")
                s.capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),main,
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(output: ImageCapture.OutputFileResults) =
                            reply.success(JSONObject().put("path",file.absolutePath))
                        override fun onError(error: ImageCaptureException) {
                            file.delete()
                            reply.failure(PluginFailure("CaptureFailed","拍照失败"))
                        }
                    })
            }
            else -> reply.failure(PluginFailure("NoMethod",method))
        }
    }
}
