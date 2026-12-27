package com.zzzcam.app.camera

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ExposureState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionSessionConfig
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * CameraX 封装：自研取景器 + 拍照，画质算法调用系统相机的厂商 Extensions
 * （固定智能 AUTO 模式，不可用降级 HDR，预览所见即所得，拍照走同一条算法管线）。
 *
 *  - 通过 [ExtensionsManager] 把普通 CameraSelector 换成"扩展已启用"的 Selector，
 *    即可在自研界面上使用系统相机自带算法
 *  - 请求的模式在当前设备/镜头上不可用时自动回退普通模式，并通过 [onExtensionBound] 通知 UI
 *  - 扩展算法多依赖 OEM 实现，低端设备/前置镜头可能不支持，必须做可用性探测
 */
class CameraController(
    private val activity: ComponentActivity,
    private val previewView: PreviewView
) {

    private var selector: CameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null

    // 基础组件缓存（只加载一次）
    private var provider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var extensionsFailed = false
    private var basesLoading = false
    private var pendingOnReady: (() -> Unit)? = null

    /** 请求的扩展模式（ExtensionMode.NIGHT/HDR/FACE_RETOUCH/BOKEH），null = 普通模式 */
    private var requestedExtension: Int? = null

    /** 实际生效的扩展模式，bind 完成后通过 [onExtensionBound] 回调给 UI */
    private var activeExtension: Int? = null

    /** 扩展模式绑定完成后的回调：参数为实际生效的模式（null = 回退到普通模式） */
    var onExtensionBound: ((Int?) -> Unit)? = null

    /** 曝光补偿变化回调：ev 为当前补偿值（EV，如 0.33），null = 当前模式不支持；atLimit = 已到 ±3EV 限位 */
    var onExposureChanged: ((Float?, Boolean) -> Unit)? = null

    /** 用户设定的曝光补偿 index：跨相机重绑保持（重绑会归零，绑定完成后自动恢复） */
    private var evIndex = 0

    /** 用户设定的变焦倍率：跨相机重绑保持（重绑后自动恢复） */
    private var lastZoomRatio = 1f

    /** 当前预览流的实际分辨率（厂商算法模式下可能是超宽比例，出图裁剪时用它做视野换算） */
    var previewStreamSize: Size? = null
        private set

    /** GPU 滤镜效果（常驻绑定，切换滤镜不重绑相机）；设置后需重绑生效 */
    private var previewEffect: CameraEffect? = null

    // ---------- 相机错误自动恢复 ----------
    // 后台长时间放置后系统可能回收相机会话（厂商 Extension 会话尤其常见），
    // CameraX 不会自动恢复 ERROR 状态的相机，必须重绑。监听 CameraState 兜底。
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stateObserver: Observer<CameraState>? = null
    private var stateObservedCamera: Camera? = null

    /** 错误重绑去抖标记 */
    private var rebindScheduled = false

    /** 连续错误重绑次数上限（防死循环；相机回到 OPEN 后清零） */
    private var errorRebindCount = 0

    /** 设置 GPU 滤镜效果（下一次绑定时挂上；已在运行的会话会重绑） */
    fun setPreviewEffect(effect: CameraEffect?) {
        if (previewEffect === effect) return
        previewEffect = effect
        start()
    }

    /** 启动相机：首次会异步加载 Provider 与 ExtensionsManager，之后直接绑定 */
    fun start() = ensureBases { bind() }

    /** 切换厂商算法模式（UI 上的模式切换按钮） */
    fun setExtension(mode: Int?) {
        if (requestedExtension == mode) return
        requestedExtension = mode
        start()
    }

    /** 当前镜头是否支持某个扩展模式（用于 UI 跳过不支持的档位） */
    fun isExtensionAvailable(mode: Int): Boolean =
        extensionsManager?.isExtensionAvailable(selector, mode) == true

    // ---------- 内部：加载基础组件 ----------

    private fun ensureBases(onReady: () -> Unit) {
        if (provider != null && (extensionsManager != null || extensionsFailed)) {
            onReady()
            return
        }
        pendingOnReady = onReady
        if (basesLoading) return
        basesLoading = true

        val mainExecutor = ContextCompat.getMainExecutor(activity)
        val providerFuture = ProcessCameraProvider.getInstance(activity)
        providerFuture.addListener({
            try {
                val cameraProvider = providerFuture.get()
                provider = cameraProvider

                // 1.4+ API：getInstanceAsync 第二个参数是已解析的 CameraProvider
                val managerFuture = ExtensionsManager.getInstanceAsync(activity, cameraProvider)
                managerFuture.addListener({
                    basesLoading = false
                    extensionsManager = try {
                        managerFuture.get()
                    } catch (e: Exception) {
                        Log.w(TAG, "ExtensionsManager 加载失败，厂商算法不可用", e)
                        extensionsFailed = true
                        null
                    }
                    pendingOnReady?.invoke()
                    pendingOnReady = null
                }, mainExecutor)
            } catch (e: Exception) {
                Log.e(TAG, "CameraProvider 加载失败", e)
                basesLoading = false
                extensionsFailed = true
                pendingOnReady?.invoke()
                pendingOnReady = null
            }
        }, mainExecutor)
    }

    // ---------- 内部：绑定用例 ----------

    private fun bind() {
        val cameraProvider = provider ?: return

        // 预览与拍照共用同一套分辨率策略，保证所见即所得
        // 拍照用例：最高可用分辨率 + 16:9，快门延迟优先
        // 用超大上界 + 取更接近策略来命中设备的最高分辨率
        val resolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(10000, 10000),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                )
            )
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .build()

        val preview = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
            .build()
            .also {
                // 包装 surfaceProvider：拦截 SurfaceRequest 记录预览流实际分辨率，再转发给 PreviewView
                val viewProvider = previewView.surfaceProvider
                it.surfaceProvider = Preview.SurfaceProvider { request: SurfaceRequest ->
                    previewStreamSize = request.resolution
                    viewProvider.onSurfaceRequested(request)
                }
            }

        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(resolutionSelector)
            .setJpegQuality(JPEG_QUALITY)
            .build()
        capture.targetRotation = previewView.display?.rotation
            ?: Display.DEFAULT_DISPLAY

        // 扩展模式解析：请求的模式可用则走 ExtensionSessionConfig（系统算法管线），否则普通模式
        activeExtension = null
        val requested = requestedExtension
        val mgr = extensionsManager
        val useExtension = requested != null && mgr != null &&
            mgr.isExtensionAvailable(selector, requested)
        if (useExtension) activeExtension = requested

        cameraProvider.unbindAll()
        camera = if (activeExtension != null) {
            val builder = ExtensionSessionConfig.Builder(activeExtension!!, mgr!!)
                .addUseCase(preview)
                .addUseCase(capture)
            previewEffect?.let { builder.addEffect(it) }
            try {
                cameraProvider.bindToLifecycle(activity, selector, builder.build())
            } catch (t: Throwable) {
                // 个别机型不支持扩展+效果组合：退回扩展无效果（保厂商算法，滤镜预览降级关闭）
                Log.w(TAG, "扩展+效果绑定失败，退回扩展无效果", t)
                cameraProvider.bindToLifecycle(
                    activity, selector,
                    ExtensionSessionConfig(activeExtension!!, mgr, preview, capture)
                )
            }
        } else {
            val group = UseCaseGroup.Builder()
                .addUseCase(preview)
                .addUseCase(capture)
            previewEffect?.let { group.addEffect(it) }
            cameraProvider.bindToLifecycle(activity, selector, group.build())
        }
        imageCapture = capture
        applyEvIndex()
        applyZoom()
        onExtensionBound?.invoke(activeExtension)
        observeCameraState()
    }

    /** 监听相机状态：ERROR 时自动重绑恢复（预览黑屏但 UI 正常的根因就是没人处理 ERROR） */
    private fun observeCameraState() {
        val cam = camera ?: return
        if (stateObservedCamera === cam) return
        stateObserver?.let { stateObservedCamera?.cameraInfo?.cameraState?.removeObserver(it) }
        val obs = Observer<CameraState> { s ->
            if (s.error == null) {
                errorRebindCount = 0
            } else if (!rebindScheduled) {
                rebindScheduled = true
                Log.w(TAG, "相机错误，600ms 后自动重绑恢复", s.error.cause)
                mainHandler.postDelayed({
                    rebindScheduled = false
                    if (errorRebindCount < 3) {
                        errorRebindCount++
                        start()
                    }
                }, 600)
            }
        }
        stateObserver = obs
        stateObservedCamera = cam
        cam.cameraInfo.cameraState.observeForever(obs)
    }

    /** 变焦范围（min, max），未绑定或无 ZoomState 时返回 null */
    fun zoomRange(): Pair<Float, Float>? {
        val zs = camera?.cameraInfo?.zoomState?.value ?: return null
        return zs.minZoomRatio to zs.maxZoomRatio
    }

    /** 当前变焦倍率 */
    fun currentZoomRatio(): Float? = camera?.cameraInfo?.zoomState?.value?.zoomRatio

    /** 设置变焦倍率（内部记录，重绑后自动恢复） */
    fun setZoomRatio(ratio: Float) {
        val cam = camera ?: return
        lastZoomRatio = ratio
        cam.cameraControl.setZoomRatio(ratio)
    }

    /** 重绑后恢复用户的变焦倍率（新 Camera 实例总是回到 1x） */
    private fun applyZoom() {
        val cam = camera ?: return
        if (lastZoomRatio <= 1f) return
        val zs = cam.cameraInfo.zoomState?.value ?: return
        cam.cameraControl.setZoomRatio(lastZoomRatio.coerceIn(zs.minZoomRatio, zs.maxZoomRatio))
    }

    /** 重绑后恢复用户的曝光补偿（新 Camera 实例的补偿值总是从 0 开始） */
    private fun applyEvIndex() {
        val cam = camera ?: return
        val bounds = evBounds(cam.cameraInfo.exposureState) ?: return // 当前模式不支持补偿
        cam.cameraControl.setExposureCompensationIndex(evIndex.coerceIn(bounds.first, bounds.second))
    }

    // ---------- 对焦 / 曝光 / 拍照 ----------

    /** 前后摄像头切换（扩展模式保留，若新镜头不支持会自动回退） */
    fun switchCamera() {
        selector = if (selector == CameraSelector.DEFAULT_BACK_CAMERA) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        start()
    }

    /**
     * 点击对焦：AF/AE/AWB 三重测光，3 秒后自动恢复连续对焦。
     * 坐标是 PreviewView 内的触摸点，由 meteringPointFactory 自动转换。
     */
    fun focus(x: Float, y: Float, onDone: ((Boolean) -> Unit)? = null) {
        val cam = camera ?: run {
            onDone?.invoke(false)
            return
        }
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or
                FocusMeteringAction.FLAG_AE or
                FocusMeteringAction.FLAG_AWB
        )
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()

        val future = cam.cameraControl.startFocusAndMetering(action)
        if (onDone != null) {
            future.addListener({
                try {
                    onDone(future.get().isFocusSuccessful)
                } catch (e: Exception) {
                    // 连续对焦时上一次动作可能被新请求或自动取消（OperationCanceledException），
                    // 属正常情况，绝不能让异常逃到主线程导致闪退
                    Log.w(TAG, "对焦动作未完成", e)
                    onDone(false)
                }
            }, ContextCompat.getMainExecutor(activity))
        }
    }

    /**
     * 曝光补偿 index 可用范围：设备范围 ∩ 限位 ±3 EV。
     * 不支持补偿时返回 null。
     */
    private fun evBounds(state: ExposureState): Pair<Int, Int>? {
        val range = state.exposureCompensationRange
        val step = state.exposureCompensationStep
        // 扩展算法（夜景/HDR 等）接管 AE 时，设备可能不再开放曝光补偿（范围 0..0）
        if (step.toDouble() == 0.0 || (range.lower == 0 && range.upper == 0)) return null
        val idxPerEv = Math.round(1.0 / step.toDouble()).toInt().coerceAtLeast(1)
        return maxOf(range.lower, -EV_LIMIT * idxPerEv) to
            minOf(range.upper, EV_LIMIT * idxPerEv)
    }

    /**
     * 设备实际支持的曝光补偿范围（EV）。不支持补偿时返回 null。
     */
    fun evRange(): Pair<Float, Float>? {
        val cam = camera ?: return null
        val state = cam.cameraInfo.exposureState
        val bounds = evBounds(state) ?: return null
        val step = state.exposureCompensationStep.toFloat()
        return bounds.first * step to bounds.second * step
    }

    /**
     * 按目标 EV 值设置曝光补偿（就近取设备支持的 index，自动限位）。
     * 结果通过 [onExposureChanged] 回调 UI（null = 当前模式不支持）。
     */
    fun setExposureEv(evTarget: Float) {
        val cam = camera ?: run {
            onExposureChanged?.invoke(null, false)
            return
        }
        val state = cam.cameraInfo.exposureState
        val bounds = evBounds(state) ?: run {
            onExposureChanged?.invoke(null, false)
            return
        }
        val step = state.exposureCompensationStep.toFloat()
        val idx = Math.round(evTarget / step).toInt().coerceIn(bounds.first, bounds.second)
        evIndex = idx
        cam.cameraControl.setExposureCompensationIndex(idx)
        onExposureChanged?.invoke(idx * step, idx == bounds.first || idx == bounds.second)
    }

    /** 重置曝光补偿为 0（每次重新对焦时调用） */
    fun resetExposure() {
        evIndex = 0
        val cam = camera ?: return
        if (evBounds(cam.cameraInfo.exposureState) == null) return
        cam.cameraControl.setExposureCompensationIndex(0)
    }

    /** 拍照并写入指定文件（vivo 的 MediaProvider 不支持 CameraX 直写 MediaStore，必须走中转文件） */
    fun takePhoto(toFile: File, onResult: (Boolean) -> Unit) {
        val capture = imageCapture ?: run {
            onResult(false)
            return
        }
        val options = ImageCapture.OutputFileOptions.Builder(toFile).build()
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(activity),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                    onResult(true)
                }

                override fun onError(exc: ImageCaptureException) {
                    Log.e(TAG, "拍照失败", exc)
                    onResult(false)
                }
            }
        )
    }

    companion object {
        private const val TAG = "CameraController"
        private const val JPEG_QUALITY = 95

        /** 曝光补偿限位（EV） */
        private const val EV_LIMIT = 2
    }
}
