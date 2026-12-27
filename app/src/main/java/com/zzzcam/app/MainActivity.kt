package com.zzzcam.app

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.extensions.ExtensionMode
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.zzzcam.app.camera.CameraController
import com.zzzcam.app.camera.LutEffect
import com.zzzcam.app.databinding.ActivityMainBinding
import com.zzzcam.app.frame.Frame
import com.zzzcam.app.filter.Filter
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt
import java.io.File

/**
 * 相机主页：自研取景器 + 厂商算法（固定 AUTO 智能模式，场景判断交给厂商）。
 *
 * 自动算法策略：
 *  - 固定请求厂商 AUTO 智能模式；不支持时降级 HDR，再不行就普通模式（不自动切夜景）
 * 交互：单击对焦（对焦环动效），对焦后按住上下拖动——对焦框跟随手指并同步调曝光。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var camera: CameraController
    private lateinit var gestureDetector: GestureDetector
    private lateinit var lutEffect: LutEffect

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 曝光补偿手势节流 */
    private var lastExposureTime = 0L

    /** "当前模式不支持曝光调节"提示节流 */
    private var lastUnsupportedToastTime = 0L

    /** 变焦范围缓存（相机绑定后取到） */
    private var zoomMin = 1f
    private var zoomMax = 1f

    /** 对焦会话是否进行中（对焦框显示期间才允许拖动调曝光） */
    private var focusActive = false

    /** 对焦环基准位置与可移动半径（px），环位置线性映射到设备 EV 范围 */
    private var ringBaseY = 0f
    private var ringRangePx = 0f

    /** 本次对焦会话的 EV 范围（对焦时从设备读取，环位置线性映射到此范围） */
    private var evMin = -2f
    private var evMax = 2f

    // ---------- 自动算法状态 ----------
    private var requestedMode: Int? = null
    private var lastToastedMode: Int? = null

    /** 纯净模式：隐藏除 btnReserve2 外的所有控件 */
    private var cleanMode = false

    /** 创意菜单是否展开 */
    private var menuOpen = false

    /** 创意面板当前分类：滤镜 / 边框 / 贴纸 */
    private var currentCategory = CATEGORY_FILTER

    /** 选中的滤镜（卡片缩略图为近似预览，出图时烙印） */
    private var selectedFilter: Filter = Filter.NONE

    /** 取景器实时预览选中的边框 */
    private var selectedFrame: Frame = Frame.NONE

    /** 边框素材缓存（1920×1080，避免每次选择重复解码） */
    private var frameArt: Bitmap? = null
    private var frameArtRes = 0

    /** 叠加层布局监听是否已挂（避免重复挂监听） */
    private var frameMatrixHooked = false

    /** 边框素材当前映射到取景器的矩形（View 坐标），供压暗层与出图裁剪使用 */
    private var frameViewRect: RectF? = null

    /** 对焦框淡出（淡出后对焦会话结束，EV 拖动失效） */
    private val hideFocusMarkerRunnable = Runnable {
        focusActive = false
        listOf(binding.focusRing, binding.focusDot).forEach { v ->
            v.animate()
                .alpha(0f)
                .setDuration(250)
                .withEndAction { v.visibility = View.INVISIBLE }
                .start()
        }
    }

    /** EV 指示器淡出 */
    private val hideEvIndicatorRunnable = Runnable {
        binding.evIndicator.animate()
            .alpha(0f)
            .setDuration(300)
            .withEndAction { binding.evIndicator.visibility = View.INVISIBLE }
            .start()
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants[Manifest.permission.CAMERA] == true) {
                camera.start()
                // 老 Android 没有存储权限时照片无法入库
                if (Build.VERSION.SDK_INT <= 28 &&
                    grants[Manifest.permission.WRITE_EXTERNAL_STORAGE] != true
                ) {
                    Toast.makeText(this, "未授予存储权限，照片将无法保存到相册", Toast.LENGTH_LONG).show()
                }
            } else {
                binding.hintPermission.visibility = View.VISIBLE
                Toast.makeText(this, "需要相机权限才能拍摄", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enterImmersiveMode()

        camera = CameraController(this, binding.previewView)
        camera.onExposureChanged = { ev, atLimit -> showEvIndicator(ev, atLimit) }
        // GPU 滤镜效果：常驻注入 Preview 管线，默认直通，选中滤镜后着色器生效
        lutEffect = LutEffect(applicationContext)
        camera.setPreviewEffect(lutEffect.effect)
        setupGestures()

        binding.btnShutter.setOnClickListener { takePhoto() }
        // 快门按压反馈：ripple 高亮（背景层）+ 缩放动画
        binding.btnShutter.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
            }
            false
        }
        binding.btnFlip.setOnClickListener { camera.switchCamera() }

        // 右上角创意胶囊：呼出底部创意面板（滤镜/边框/贴纸）；菜单开着时点击收起
        binding.btnCreative.setOnClickListener {
            if (menuOpen) closeCreativeMenu() else openCreativeMenu()
        }
        binding.menuScrim.setOnClickListener { closeCreativeMenu() }
        // 贴纸编辑态：点击选中框以外任意区域退出，回到正常拍照模式。
        // 编辑中的贴纸会消费自己的触摸，落到本层的就是选中框以外的区域。
        binding.stickerLayer.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && editingSticker != null) {
                exitEditMode()
                return@setOnTouchListener true // 退出编辑的这次点击就地消费，不落到预览层触发对焦
            }
            editingSticker != null
        }
        binding.btnCatFilter.setOnClickListener { selectCategory(CATEGORY_FILTER) }
        binding.btnCatFrame.setOnClickListener { selectCategory(CATEGORY_FRAME) }
        binding.btnCatSticker.setOnClickListener { selectCategory(CATEGORY_STICKER) }

        // 右下角第二键：一键清除已套用的全部效果（滤镜 + 边框 + 贴纸）
        binding.btnReserve1.setOnClickListener {
            if (selectedFrame == Frame.NONE && selectedFilter == Filter.NONE && stickerViews.isEmpty()) {
                Toast.makeText(this, "当前没有可清除的效果", Toast.LENGTH_SHORT).show()
            } else {
                selectedFrame = Frame.NONE
                applyFrameOverlay() // 同时清掉叠加层与压暗层
                selectedFilter = Filter.NONE
                lutEffect.setFilter(Filter.NONE)
                clearStickers()
                Toast.makeText(this, "已清除全部效果", Toast.LENGTH_SHORT).show()
            }
        }

        // 右下角第三键：纯净模式开关——淡出隐藏除自身外的所有控件，再次点击淡入还原
        binding.btnReserve2.setOnClickListener {
            cleanMode = !cleanMode
            val views = listOf(
                binding.btnCreative,   // 右上角计数胶囊（含滤镜/贴纸/边框入口）
                binding.btnShutter,    // 快门
                binding.btnFlip,       // 翻转
                binding.btnReserve1,   // 第二个预留键
                binding.btnZoomOut,    // 变焦 −
                binding.zoomSlider,    // 变焦拨杆
                binding.btnZoomIn,     // 变焦 +
            )
            if (cleanMode) {
                views.forEach { v ->
                    v.animate().alpha(0f).setDuration(200).withEndAction {
                        v.visibility = View.GONE
                    }
                }
            } else {
                views.forEach { v ->
                    v.visibility = View.VISIBLE
                    v.alpha = 0f
                    v.animate().alpha(1f).setDuration(200)
                }
            }
        }

        setupZoom()

        // 绑定后固定走厂商 AUTO 智能模式（场景判断交给厂商算法）；实际生效模式变化时提示
        camera.onExtensionBound = { effective ->
            applyAutoMode()
            if (effective != null && effective != lastToastedMode) {
                lastToastedMode = effective
                Toast.makeText(
                    this, "已自动开启${modeName(effective)}模式", Toast.LENGTH_SHORT
                ).show()
            }
        }

        // 相机必选；API ≤28 还需存储权限才能把照片写进公共相册
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= 28) {
            perms += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        if (perms.all {
                ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
            }
        ) {
            camera.start()
        } else {
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    // ---------- 沉浸式全屏 ----------

    /** 隐藏状态栏与导航栏（从屏幕边缘上滑可临时呼出），失去焦点后自动恢复全屏 */
    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    // ---------- 内置自动算法 ----------

    /** 固定请求厂商 AUTO 智能模式；不可用时降级 HDR，再不行就普通模式（不再自动切夜景） */
    private fun applyAutoMode() {
        val mode = pickAvailable(ExtensionMode.AUTO)
        if (mode != requestedMode) {
            requestedMode = mode
            camera.setExtension(mode)
        }
    }

    /** 降级链：AUTO → HDR → 普通模式 */
    private fun pickAvailable(preferred: Int): Int? = when {
        camera.isExtensionAvailable(preferred) -> preferred
        camera.isExtensionAvailable(ExtensionMode.HDR) -> ExtensionMode.HDR
        else -> null
    }

    private fun modeName(mode: Int?): String = when (mode) {
        ExtensionMode.NIGHT -> "夜景"
        ExtensionMode.HDR -> "HDR"
        ExtensionMode.FACE_RETOUCH -> "美颜"
        ExtensionMode.BOKEH -> "虚化"
        ExtensionMode.AUTO -> "智能"
        else -> "普通"
    }

    // ---------- 预览区手势 ----------

    private fun setupGestures() {
        gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    showFocusMarker(e.x, e.y)
                    camera.resetExposure() // 每次对焦重置曝光补偿为 0
                    // 读取本次会话的设备 EV 范围（环位置线性映射到它）
                    camera.evRange()?.let { (min, max) ->
                        evMin = min
                        evMax = max
                    }
                    camera.focus(e.x, e.y) { ok -> onFocusResult(ok) }
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    // 曝光调整集成在对焦上：只有对焦框存在时，上下拖动才调曝光
                    if (!focusActive) return true
                    // 仅对焦环跟随手指纵向移动（限制在 ±RING_MOVE_RANGE_DP 内），
                    // 中心点留在实际对焦位置
                    binding.focusRing.translationY =
                        (binding.focusRing.translationY - distanceY)
                            .coerceIn(ringBaseY - ringRangePx, ringBaseY + ringRangePx)
                    // 环位置线性映射到 EV：环中心 = EV 0，环顶 = evMax，环底 = evMin
                    // offset ∈ [-range, range]；环顶(offset=-range)→frac=1→evMax，环底→frac=0→evMin
                    val offset = binding.focusRing.translationY - ringBaseY
                    val frac = 1f - (offset / ringRangePx + 1f) / 2f
                    val evTarget = evMin + (evMax - evMin) * frac
                    val now = System.currentTimeMillis()
                    if (now - lastExposureTime >= EXPOSURE_THROTTLE_MS) {
                        lastExposureTime = now
                        camera.setExposureEv(evTarget)
                    }
                    // 拖动期间保持对焦框显示
                    mainHandler.removeCallbacks(hideFocusMarkerRunnable)
                    mainHandler.postDelayed(hideFocusMarkerRunnable, MARKER_VISIBLE_MS)
                    return true
                }
            }
        )
        binding.previewView.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            v.performClick()
            true
        }
    }

    // ---------- 对焦动效 ----------

    /** 在点击位置显示对焦环与中心点：环放大 -> 收缩弹出 */
    private fun showFocusMarker(x: Float, y: Float) {
        focusActive = true
        val ring = binding.focusRing
        val dot = binding.focusDot
        val density = resources.displayMetrics.density
        val ringHalf = if (ring.width > 0) ring.width / 2f else 36 * density
        val dotHalf = if (dot.width > 0) dot.width / 2f else 4 * density
        // 环与点都定位在点击处（点固定在此，后续只拖环）
        ring.translationX = x - ringHalf
        ring.translationY = y - ringHalf
        ringBaseY = ring.translationY
        ringRangePx = RING_MOVE_RANGE_DP * resources.displayMetrics.density
        dot.translationX = x - dotHalf
        dot.translationY = y - dotHalf
        val tint = ColorStateList.valueOf(
            ContextCompat.getColor(this, R.color.text_primary)
        )
        ring.backgroundTintList = tint
        dot.backgroundTintList = tint
        ring.visibility = View.VISIBLE
        ring.alpha = 1f
        dot.visibility = View.VISIBLE
        dot.alpha = 1f
        ring.scaleX = 1.4f
        ring.scaleY = 1.4f
        ring.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
        mainHandler.removeCallbacks(hideFocusMarkerRunnable)
        mainHandler.postDelayed(hideFocusMarkerRunnable, MARKER_VISIBLE_MS)
    }

    /** 对焦结果反馈：环与点同步变色（成功金色，失败红色） */
    private fun onFocusResult(success: Boolean) {
        val colorRes = if (success) R.color.accent else android.R.color.holo_red_light
        val tint = ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
        binding.focusRing.backgroundTintList = tint
        binding.focusDot.backgroundTintList = tint
    }

    // ---------- EV 指示器 ----------

    /** 显示曝光补偿值（贴在对焦环右侧）；ev 为 null 表示当前模式不支持（节流提示） */
    private fun showEvIndicator(ev: Float?, atLimit: Boolean) {
        if (ev == null) {
            val now = System.currentTimeMillis()
            if (now - lastUnsupportedToastTime > UNSUPPORTED_TOAST_THROTTLE_MS) {
                lastUnsupportedToastTime = now
                Toast.makeText(this, "当前模式不支持曝光调节", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val pill = binding.evIndicator
        pill.text = String.format("EV %+.1f", ev)
        // 贴在对焦环右侧垂直居中（环未布局完时兜底）
        val ring = binding.focusRing
        val gap = 12 * resources.displayMetrics.density
        pill.translationX = ring.translationX + ring.width + gap
        pill.translationY = ring.translationY +
            (ring.height - pill.height) / 2f
        pill.visibility = View.VISIBLE
        pill.alpha = 1f
        pill.animate().cancel()
        mainHandler.removeCallbacks(hideEvIndicatorRunnable)
        mainHandler.postDelayed(hideEvIndicatorRunnable, 800)
    }

    // ---------- 变焦拨杆 ----------

    private fun setupZoom() {
        binding.zoomSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val (min, max) = zoomBounds() ?: return
                val ratio = min + (max - min) * progress / ZOOM_SLIDER_STEPS
                camera.setZoomRatio(ratio)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = refreshZoomBounds()
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
        binding.btnZoomOut.setOnClickListener { zoomStep(zoomIn = false) }
        binding.btnZoomIn.setOnClickListener { zoomStep(zoomIn = true) }
    }

    private fun zoomBounds(): Pair<Float, Float> {
        camera.zoomRange()?.let {
            zoomMin = it.first
            zoomMax = it.second
        }
        return zoomMin to zoomMax
    }

    private fun refreshZoomBounds() {
        camera.zoomRange()?.let {
            zoomMin = it.first
            zoomMax = it.second
        }
    }

    /** − / + 步进变焦：每次 ×/÷1.25，滑动拨杆时同步位置 */
    private fun zoomStep(zoomIn: Boolean) {
        val (min, max) = zoomBounds()
        val cur = camera.currentZoomRatio() ?: min
        val target = (if (zoomIn) cur * 1.25f else cur / 1.25f).coerceIn(min, max)
        camera.setZoomRatio(target)
        syncZoomSlider(target)
    }

    private fun syncZoomSlider(ratio: Float) {
        val (min, max) = zoomBounds()
        val span = (max - min).coerceAtLeast(0.01f)
        binding.zoomSlider.progress =
            ((ratio - min) / span * ZOOM_SLIDER_STEPS).toInt().coerceIn(0, ZOOM_SLIDER_STEPS)
    }

    // ---------- 创意菜单（底部抬起面板） ----------

    /**
     * 呼出创意面板：淡出隐藏除胶囊外的所有控件（胶囊由面板左上角的分类胶囊接管），
     * 面板从屏幕底部抬起；点面板以外任意位置关闭并还原控件。
     */
    private fun openCreativeMenu() {
        if (menuOpen) return
        menuOpen = true
        menuControls(false)
        selectCategory(currentCategory)
        binding.menuScrim.visibility = View.VISIBLE
        // 菜单呼出后贴纸才可交互：点击贴纸进入编辑态（正常拍照模式下不响应）
        stickerViews.forEach { it.isEnabled = true }
        val menu = binding.creativeMenu
        val slide = 100f * resources.displayMetrics.density
        menu.alpha = 0f
        menu.translationY = slide
        menu.visibility = View.VISIBLE
        menu.animate().translationY(0f).alpha(1f).setDuration(250)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /** 收起创意面板：面板下滑淡出，被隐藏的控件淡入还原 */
    private fun closeCreativeMenu() {
        if (!menuOpen) return
        menuOpen = false
        binding.menuScrim.visibility = View.GONE
        val menu = binding.creativeMenu
        val slide = 100f * resources.displayMetrics.density
        menu.animate().translationY(slide).alpha(0f).setDuration(200)
            .withEndAction {
                menu.visibility = View.GONE
                menu.translationY = 0f
                menu.alpha = 1f
            }
            .start()
        // 收起面板后回到正常拍照模式：贴纸不再响应点击
        stickerViews.forEach { it.isEnabled = false }
        menuControls(true)
    }

    /** 菜单开关时统一淡出/还原相机控件（右上角胶囊保持显示，供贴纸计数） */
    private fun menuControls(show: Boolean) {
        val views = listOf(
            binding.btnShutter,    // 快门
            binding.btnFlip,       // 翻转
            binding.btnReserve1,   // 预留键
            binding.btnReserve2,   // 纯净模式键
            binding.btnZoomOut,    // 变焦 −
            binding.zoomSlider,    // 变焦拨杆
            binding.btnZoomIn,     // 变焦 +
        )
        if (show) {
            views.forEach { v ->
                v.visibility = View.VISIBLE
                v.alpha = 0f
                v.animate().alpha(1f).setDuration(200).start()
            }
        } else {
            views.forEach { v ->
                v.animate().alpha(0f).setDuration(200).withEndAction {
                    v.visibility = View.GONE
                }.start()
            }
        }
    }

    /** 切换面板分类：更新胶囊按钮选中态并重建主体选择条 */
    private fun selectCategory(category: Int) {
        currentCategory = category
        val knobs = listOf(binding.btnCatFilter, binding.btnCatFrame, binding.btnCatSticker)
        knobs.forEachIndexed { i, knob ->
            val selected = i == category
            knob.setBackgroundResource(
                if (selected) R.drawable.bg_knob_selected else R.drawable.bg_menu_knob
            )
            (knob.getChildAt(0) as ImageView).setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (selected) R.color.accent else R.color.text_primary
                )
            )
        }
        buildMenuItems()
    }

    /** 按当前分类构建主体选择条：滤镜（占位）/ 边框（实时预览）/ 贴纸（占位） */
    private fun buildMenuItems() {
        val row = binding.menuItemsRow
        row.removeAllViews()
        when (currentCategory) {
            CATEGORY_FILTER -> {
                // 滤镜卡片：缩略图 = 固定样张离线预套 LUT 的成品图（零运行时开销）
                Filter.entries.forEach { f ->
                    addMenuCard(row, f.label, f == selectedFilter) {
                        ImageView(this).apply { setImageResource(f.thumbRes) }
                    }.setOnClickListener {
                        selectedFilter = f
                        lutEffect.setFilter(f)
                        buildMenuItems()
                    }
                }
            }

            CATEGORY_FRAME -> {
                Frame.entries.forEach { f ->
                    // 缩略图为 PC 端预生成静态图（原透明底素材缩小），即显无等待
                    val thumb = ImageView(this).apply {
                        if (f.thumbRes != null) setImageResource(f.thumbRes)
                        else setBackgroundResource(R.drawable.bg_frame_thumb)
                    }
                    addMenuCard(row, f.label, f == selectedFrame) { thumb }.setOnClickListener {
                        selectedFrame = f
                        applyFrameOverlay()
                        buildMenuItems()
                    }
                }
            }

            CATEGORY_STICKER -> {
                // 贴纸素材卡片：点击添加到取景画面中央（拖动/缩放/旋转可调）
                com.zzzcam.app.sticker.Sticker.entries.forEach { s ->
                    val thumb = ImageView(this).apply {
                        setImageBitmap(decodeSampledDrawable(s.resId, targetPx = 150))
                    }
                    addMenuCard(row, s.label, false) { thumb }.setOnClickListener {
                        addSticker(s)
                    }
                }
            }
        }
    }

    /**
     * 采样解码资源位图（仅菜单缩略图用）：37 张贴纸全尺寸解码约 37MB，
     * 按 targetPx 算 inSampleSize 后内存占用降到 ~1MB 量级。烙印/上屏仍用全尺寸。
     */
    private fun decodeSampledDrawable(resId: Int, targetPx: Int): android.graphics.Bitmap? {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(resources, resId, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= targetPx && opts.outHeight / (sample * 2) >= targetPx) {
            sample *= 2
        }
        return BitmapFactory.decodeResource(
            resources, resId,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    /**
     * 往选择条加一张卡片：缩略图(88×50dp) + 名称 + 选中金色✓角标，
     * 返回卡片本身，由调用方补点击事件。
     */
    private fun addMenuCard(
        row: LinearLayout,
        label: String,
        selected: Boolean,
        thumb: () -> View
    ): View {
        val dp = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(
                (10 * dp).toInt(), (8 * dp).toInt(),
                (10 * dp).toInt(), (4 * dp).toInt()
            )
            setBackgroundResource(
                if (selected) R.drawable.bg_menu_card_selected else R.drawable.bg_menu_card
            )
        }
        val thumbWrap = FrameLayout(this)
        thumbWrap.addView(
            thumb(),
            FrameLayout.LayoutParams((88 * dp).toInt(), (50 * dp).toInt())
        )
        if (selected) {
            val badge = TextView(this).apply {
                text = "✓"
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.knob_icon_dark))
                setBackgroundResource(R.drawable.bg_check_badge)
            }
            thumbWrap.addView(
                badge,
                FrameLayout.LayoutParams(
                    (18 * dp).toInt(), (18 * dp).toInt(),
                    Gravity.END or Gravity.TOP
                )
            )
        }
        card.addView(thumbWrap)
        val tv = TextView(this).apply {
            text = label
            textSize = 11f
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (selected) R.color.accent else R.color.text_secondary
                )
            )
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        card.addView(tv)
        val margin = (4 * dp).toInt()
        row.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(margin, 0, margin, 0) }
        )
        return card
    }

    private fun takePhoto() {
        val dir = File(cacheDir, "captures")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")

        val t0 = android.os.SystemClock.elapsedRealtime()
        val hasFrame0 = selectedFrame != Frame.NONE
        val hasFilter0 = selectedFilter != Filter.NONE
        camera.takePhoto(file) { ok ->
            val captureMs = android.os.SystemClock.elapsedRealtime() - t0
            android.util.Log.i(
                "Perf",
                "capture=$captureMs ms (frame=$hasFrame0 filter=$hasFilter0)"
            )
            if (!ok) {
                Toast.makeText(this, "拍摄失败，请重试", Toast.LENGTH_SHORT).show()
                return@takePhoto
            }
            // 即时反馈：出片后立刻提示，完成后原地更新文案（复用同一 Toast 避免排队）
            notifySave(
                when {
                    hasFrame0 -> "正在处理边框…"
                    hasFilter0 -> "正在处理滤镜…"
                    stickerViews.isNotEmpty() -> "正在处理贴纸…"
                    else -> "正在保存…"
                }
            )
            // 后台处理：入库 → 回主线程提示
            Thread {
                val ts = android.os.SystemClock.elapsedRealtime()
                val result = runCatching { saveToGallery(file) }
                android.util.Log.i(
                    "Perf",
                    "save=${android.os.SystemClock.elapsedRealtime() - ts} ms (frame=$hasFrame0 filter=$hasFilter0)"
                )
                mainHandler.post {
                    file.delete()
                    if (result.isSuccess && result.getOrNull() == true) {
                        notifySave("已保存到相册 ✓")
                    } else {
                        notifySave("保存失败，请重试")
                    }
                }
            }.start()
        }
    }

    /** 保存进度提示：先取消上一条再新建 Toast（vivo 上复用实例二次 show 会静默失效） */
    private fun notifySave(text: String) {
        saveToast?.cancel()
        saveToast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    /** 保存进度提示（复用实例，原地更新文案） */
    private var saveToast: Toast? = null

    /**
     * 滤镜/边框处理流水线：解码 → 滤镜烙印（LUT）→ 按边框裁剪 → 烙框。
     * 滤镜与边框均未选时调用方走 JPEG 直拷快速路径，不进本方法。
     */
    @Throws(java.io.IOException::class)
    private fun renderProcessedPhoto(file: File): Bitmap {
        val src = BitmapFactory.decodeFile(file.absolutePath)
            ?: throw java.io.IOException("decode capture failed")
        // 先确保边框素材就位（cropToFrameIfNeeded 依赖 frameArt）
        val art = if (selectedFrame != Frame.NONE && selectedFrame.artRes != null) {
            ensureFrameArt(selectedFrame.artRes!!)
        } else null
        val filtered = if (selectedFilter != Filter.NONE) selectedFilter.apply(src, this) else src
        if (filtered !== src) src.recycle()
        val fullW = filtered.width
        val fullH = filtered.height
        val disp = streamDisplayRect()
        val cropped = cropToFrameIfNeeded(filtered)
        // 中心裁剪的偏移（贴纸视图坐标按整张照片映射，再平移到裁剪结果坐标系）
        val cropOffX = (fullW - cropped.width) / 2f
        val cropOffY = (fullH - cropped.height) / 2f
        if (art == null && stickerViews.isEmpty()) return cropped
        val output = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888).apply {
            android.graphics.Canvas(this).apply {
                drawBitmap(cropped, 0f, 0f, null)
                // 贴纸在边框之下（与取景分层一致）
                if (disp != null) {
                    drawStickersInto(this, fullW, fullH, disp, cropOffX, cropOffY)
                }
                if (art != null) {
                    drawBitmap(art, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), null)
                }
            }
        }
        if (cropped !== filtered) cropped.recycle()
        return output
    }

    /**
     * 预览流显示矩形（contain 铺在取景器里，与 PreviewView fitCenter 一致）。
     * 出图坐标映射与 cropToFrameIfNeeded 同一套假设：水平 FOV 与照片一致，垂直居中。
     */
    private fun streamDisplayRect(): RectF? {
        val stream = camera.previewStreamSize ?: return null
        val w = binding.frameOverlay.width.toFloat()
        val h = binding.frameOverlay.height.toFloat()
        if (w <= 0f || h <= 0f) return null
        val streamAspect = stream.width.toFloat() / stream.height
        val viewAspect = w / h
        val dw: Float
        val dh: Float
        if (streamAspect > viewAspect) {
            dw = w
            dh = w / streamAspect
        } else {
            dh = h
            dw = h * streamAspect
        }
        return RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
    }

    /**
     * 把画面上的贴纸烙进成图（输出 canvas 为裁剪后照片的坐标系）。
     * 视图中心/缩放/旋转 → 照片像素：scale = 整张照片宽 / 预览流显示宽。
     */
    private fun drawStickersInto(
        canvas: android.graphics.Canvas,
        fullW: Int,
        fullH: Int,
        disp: RectF,
        cropOffX: Float,
        cropOffY: Float
    ) {
        if (stickerViews.isEmpty()) return
        val s = fullW / disp.width()
        val yBase = (fullH - disp.height() * s) / 2f
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = true
        }
        val cache = HashMap<Int, android.graphics.Bitmap>()
        for (v in stickerViews) {
            val resId = v.tag as? Int ?: continue
            val bmp = cache.getOrPut(resId) {
                BitmapFactory.decodeResource(resources, resId)
            } ?: continue
            val cxView = v.left + v.width / 2f + v.translationX
            val cyView = v.top + v.height / 2f + v.translationY
            val px = (cxView - disp.left) * s - cropOffX
            val py = (cyView - disp.top) * s + yBase - cropOffY
            // 贴纸本体 = 容器第一个子视图（内缩 6dp），烙印尺寸与取景所见一致
            val content = (v as? android.view.ViewGroup)?.getChildAt(0) ?: v
            // 与预览 ImageView 的 FIT_CENTER 等比缩放一致：非正方形贴纸若按容器
            // 正方形烙印会被拉伸（竖条贴纸横向变宽）。f 为可见缩放系数。
            val cw = (content.width - content.paddingLeft - content.paddingRight).toFloat()
            val ch = (content.height - content.paddingTop - content.paddingBottom).toFloat()
            val f = minOf(cw / bmp.width, ch / bmp.height)
            val dw = bmp.width * f * v.scaleX * s
            val dh = bmp.height * f * v.scaleY * s
            canvas.save()
            canvas.translate(px, py)
            canvas.rotate(v.rotation)
            canvas.drawBitmap(bmp, null, RectF(-dw / 2f, -dh / 2f, dw / 2f, dh / 2f), paint)
            canvas.restore()
        }
    }

    /**
     * 出图入库：无滤镜无边框时直接转存原片 JPEG（零重编码，最快）；
     * 套用滤镜/边框时解码后走「滤镜烙印 → 裁剪 → 烙框」流水线再压缩。
     * API 29+：写 MediaStore Pictures/ZZZCam（免存储权限）；
     * API ≤28：RELATIVE_PATH 不存在，直接写公共 Pictures/ZZZCam + 媒体扫描入库。
     */
    private fun saveToGallery(file: File): Boolean {

        // ---------- API 29+：MediaStore ----------
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "ZZZCam_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ZZZCam")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            val ok = contentResolver.openOutputStream(uri)?.use { out ->
                if (selectedFilter == Filter.NONE && selectedFrame == Frame.NONE && stickerViews.isEmpty()) {
                    // 快速路径：原片 JPEG 字节直接拷入，不解码不重编码
                    file.inputStream().use { input -> input.copyTo(out) }
                    true
                } else {
                    // 滤镜/边框路径：解码 → 滤镜烙印 → 裁剪 → 烙框 → 压缩
                    try {
                        renderProcessedPhoto(file)
                            .compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    } catch (e: java.io.IOException) {
                        android.util.Log.e("Perf", "process photo failed", e)
                        false
                    }
                }
            } ?: false
            if (!ok) contentResolver.delete(uri, null, null)
            return ok
        }

        // ---------- API ≤28：老版 MediaStore（无 RELATIVE_PATH，用 DATA 指定路径，
        // 由 MediaProvider 以系统权限创建目录与文件——部分机型的 sdcardfs 不允许应用直建目录） ----------
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val subdir = File(base, "ZZZCam")
        // 部分机型（如 Xperia Android 9）应用进程 mkdirs 会被 sdcardfs 拒绝，退回 Pictures 根目录
        val dir: File = if (subdir.exists() || subdir.mkdirs()) subdir else base
        val dest = File(dir, "ZZZCam_${System.currentTimeMillis()}.jpg")
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, dest.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATA, dest.absolutePath)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        val result = runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                if (selectedFilter == Filter.NONE && selectedFrame == Frame.NONE && stickerViews.isEmpty()) {
                    file.inputStream().use { input -> input.copyTo(out) }
                    true
                } else {
                    try {
                        renderProcessedPhoto(file)
                            .compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    } catch (e: java.io.IOException) {
                        android.util.Log.e("Perf", "process photo failed", e)
                        false
                    }
                }
            } ?: false
        }
        result.onFailure { android.util.Log.e("Perf", "save failed", it) }
        val ok = result.getOrDefault(false)
        if (!ok) contentResolver.delete(uri, null, null)
        if (ok) {
            MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf("image/jpeg"), null)
        }
        return ok
    }

    /**
     * 套用了边框时按边框矩形裁剪照片。
     *
     * 几何换算：边框矩形（View 坐标）相对于预览流显示矩形取宽度占比 rw，
     * 照片与预览流共享水平视野（垂直居中裁切），故裁剪 = 照片中心裁出 rw 宽度、
     * 高度按边框宽高比推算。适配任意比例边框（含以后可能的竖屏边框）。
     */
    private fun cropToFrameIfNeeded(bitmap: Bitmap): Bitmap {
        val art = frameArt ?: return bitmap
        if (selectedFrame == Frame.NONE) return bitmap
        val frameRect = frameViewRect ?: return bitmap
        val stream = camera.previewStreamSize ?: return bitmap
        val viewW = binding.frameOverlay.width.toFloat()
        val viewH = binding.frameOverlay.height.toFloat()
        if (viewW <= 0 || viewH <= 0) return bitmap

        // 预览流显示矩形（contain 铺在取景器里，与 PreviewView fitCenter 一致）
        val streamAspect = stream.width.toFloat() / stream.height
        val viewAspect = viewW / viewH
        val dispW: Float
        val dispH: Float
        if (streamAspect > viewAspect) {
            dispW = viewW
            dispH = viewW / streamAspect
        } else {
            dispH = viewH
            dispW = viewH * streamAspect
        }

        // 边框宽度占预览流显示宽度的比例
        val rw = (frameRect.width() / dispW).coerceIn(0f, 1f)
        val frameAspect = art.width.toFloat() / art.height

        // 在照片上按比例裁剪：宽 = rw * 照片宽，高按边框比例换算；越界则按高度收缩
        var cropW = rw * bitmap.width
        var cropH = cropW / frameAspect
        if (cropH > bitmap.height) {
            cropH = bitmap.height.toFloat()
            cropW = cropH * frameAspect
        }
        val x = (bitmap.width - cropW) / 2f
        val y = (bitmap.height - cropH) / 2f
        return Bitmap.createBitmap(
            bitmap,
            x.toInt(), y.toInt(),
            cropW.toInt(), cropH.toInt()
        )
    }

    // ---------- 取景器边框实时预览 ----------

    /** 解码并缓存边框素材原图 */
    private fun ensureFrameArt(resId: Int): Bitmap {
        if (frameArt != null && frameArtRes == resId) return frameArt!!
        val art = BitmapFactory.decodeResource(resources, resId)
        frameArt = art
        frameArtRes = resId
        return art
    }

    /** 把选中边框叠加到取景器上，Matrix 对齐 PreviewView 的 FIT_CENTER 映射（完整 16:9，所见即所得） */
    private fun applyFrameOverlay() {
        val overlay = binding.frameOverlay
        val resId = selectedFrame.artRes
        if (selectedFrame == Frame.NONE || resId == null) {
            overlay.visibility = View.GONE
            frameViewRect = null
            binding.frameDim.setHoleRect(null)
            return
        }
        val art = ensureFrameArt(resId)
        overlay.setImageBitmap(art)
        overlay.visibility = View.VISIBLE
        updateFrameMatrix()
        // 窗口尺寸变化（挖孔避让、首次布局等）会改变预览映射，必须跟着重算矩阵，否则相框错位
        if (!frameMatrixHooked) {
            frameMatrixHooked = true
            overlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (overlay.visibility == View.VISIBLE) updateFrameMatrix()
            }
        }
    }

    // ---------- 取景器贴纸 ----------

    /** 当前画面上的贴纸容器（含已选中的）；tag 存素材 resId，烙印时按它取图 */
    private val stickerViews = ArrayList<View>()
    private var selectedSticker: View? = null

    /** 编辑态中的贴纸：仅它显示选中框 + 左上删除键 + 右下调整键，其余 UI 全部隐藏 */
    private var editingSticker: View? = null

    /**
     * 贴纸容器 → (删除键, 调整键)。编辑钮直接挂在贴纸层上（不是容器子 View），
     * 避免被容器边界裁剪；位置由 updateHandles 按容器变换矩阵实时跟随，
     * 并反向缩放/旋转保持按钮视觉尺寸与朝向恒定。
     */
    private val stickerHandles = HashMap<View, Pair<ImageView, ImageView>>()

    /**
     * 添加一张贴纸到取景画面中央并直接进入编辑态（隐藏所有 UI）：
     *  - 选中框左上角删除键：点击删除
     *  - 选中框右下角调整键：拖动 = 以贴纸中心与调整键为两锚点缩放 + 旋转
     *  - 点击选中框以外区域退出编辑，回到正常拍照模式
     * 最多 3 张。
     */
    private fun addSticker(s: com.zzzcam.app.sticker.Sticker) {
        if (stickerViews.size >= MAX_STICKERS) {
            Toast.makeText(this, "贴纸最多 ${MAX_STICKERS} 个，删除后再添加", Toast.LENGTH_SHORT).show()
            return
        }
        val dp = resources.displayMetrics.density
        val container = FrameLayout(this).apply {
            tag = s.resId // 烙印时按 resId 取图
            layoutParams = android.widget.FrameLayout.LayoutParams(
                (110 * dp).toInt(), (110 * dp).toInt(),
                android.view.Gravity.CENTER
            )
        }
        val img = ImageView(this).apply {
            setImageResource(s.resId)
            // 内缩一点，金色选中框不贴住贴纸本体
            setPadding((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt())
        }
        container.addView(
            img,
            android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        val btnDelete = makeEditButton(R.drawable.ic_edit_delete)
        val btnAdjust = makeEditButton(R.drawable.ic_edit_adjust)
        container.setOnTouchListener(
            com.zzzcam.app.sticker.StickerTouchListener(
                onSelect = { onStickerTouched(container) },
                onTransform = { updateHandles(container) }
            )
        )
        binding.stickerLayer.addView(container)
        // 编辑钮加在贴纸层顶层：半颗压在选中框角上也不被裁剪，框外半颗同样可点
        binding.stickerLayer.addView(btnDelete)
        binding.stickerLayer.addView(btnAdjust)
        stickerViews.add(container)
        stickerHandles[container] = btnDelete to btnAdjust
        attachEditButtons(container, btnDelete, btnAdjust)
        updateStickerCount()
        enterEditMode(container) // 菜单中选择贴纸后立即进入编辑态
    }

    /** 生成编辑小圆钮（删除 / 调整）：整图用糖包高清圆钮素材，位置由 updateHandles 指定 */
    private fun makeEditButton(iconRes: Int): ImageView {
        val dp = resources.displayMetrics.density
        return ImageView(this).apply {
            setImageResource(iconRes)
            layoutParams = android.widget.FrameLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt())
            visibility = View.GONE
        }
    }

    /** 编辑钮交互：调整键两锚点缩放旋转 + 删除键点击 */
    private fun attachEditButtons(container: View, delete: ImageView, adjust: ImageView) {
        // 调整键：贴纸中心为第一锚点，手指（调整键）为第二锚点
        var initDist = 0f
        var initAngle = 0f
        var initScale = 1f
        var initRot = 0f
        adjust.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val c = stickerCenterOnScreen(container)
                    initDist = hypot(e.rawX - c[0], e.rawY - c[1])
                    initAngle = atan2(e.rawY - c[1], e.rawX - c[0])
                    initScale = container.scaleX
                    initRot = container.rotation
                }
                MotionEvent.ACTION_MOVE -> {
                    val c = stickerCenterOnScreen(container)
                    val dist = hypot(e.rawX - c[0], e.rawY - c[1])
                    val ratio = if (initDist > 0f) dist / initDist else 1f
                    val scale = (initScale * ratio).coerceIn(0.3f, 5f)
                    container.scaleX = scale
                    container.scaleY = scale
                    container.rotation = initRot + Math.toDegrees(
                        (atan2(e.rawY - c[1], e.rawX - c[0]) - initAngle).toDouble()
                    ).toFloat()
                    updateHandles(container)
                }
            }
            true
        }
        delete.setOnClickListener {
            removeSticker(container)
            Toast.makeText(this, "已删除贴纸", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 贴纸中心（屏幕坐标）。pivot 固定在视图中心：缩放/旋转均围绕中心进行，
     * 中心恒为 left + translationX + 半宽/高，与 scale/rotation 完全无关。
     * 不可用 getLocationOnScreen + width*scaleX/2 推算——部分 ROM 返回的坐标
     * 不含视图变换，会使中心随缩放漂移，拖调整键时形成正反馈导致贴纸瞬间爆大。
     */
    private fun stickerCenterOnScreen(v: View): FloatArray {
        val layer = IntArray(2)
        binding.stickerLayer.getLocationOnScreen(layer)
        return floatArrayOf(
            layer[0] + v.left + v.translationX + v.width / 2f,
            layer[1] + v.top + v.translationY + v.height / 2f
        )
    }

    /**
     * 编辑钮跟随：把容器（选中框）左上/右下角映射到屏幕坐标，
     * 钮心钉在角上；反向缩放/旋转使按钮视觉尺寸与朝向恒定。
     */
    private fun updateHandles(container: View) {
        val btns = stickerHandles[container] ?: return
        val (delete, adjust) = btns
        val m = Matrix()
        m.setScale(container.scaleX, container.scaleY, container.pivotX, container.pivotY)
        m.postRotate(container.rotation, container.pivotX, container.pivotY)
        m.postTranslate(
            container.left + container.translationX,
            container.top + container.translationY
        )
        // 钉在圆角弧的 45° 中点而非直角点：圆角随缩放变大时弧线会离开直角点，
        // 内缩量 d 随矩阵一起缩放，任何倍率下按钮都骑在边框线上不脱节
        val r = 16 * resources.displayMetrics.density // 与 bg_sticker_border 圆角一致
        val d = r * (1f - 1f / sqrt(2f))
        val pts = floatArrayOf(
            d, d,
            container.width - d, container.height - d
        )
        m.mapPoints(pts)
        val halfW = delete.layoutParams.width / 2f
        val halfH = delete.layoutParams.height / 2f
        delete.translationX = pts[0] - halfW
        delete.translationY = pts[1] - halfH
        adjust.translationX = pts[2] - halfW
        adjust.translationY = pts[3] - halfH
        // 编辑钮挂在贴纸层上，不受容器缩放/旋转影响，无需任何反向补偿，
        // 保持 32dp 正立即可（位置已由上面的矩阵映射钉在角上）
    }

    /** 贴纸被触摸（仅创意菜单呼出时可达）：进入该贴纸的编辑态 */
    private fun onStickerTouched(view: View) {
        if (editingSticker === view) return
        enterEditMode(view)
    }

    /** 进入贴纸编辑态：隐藏所有 UI（面板/遮罩/胶囊/相机控件），仅当前贴纸可交互 */
    private fun enterEditMode(view: View) {
        if (editingSticker === view) return
        editingSticker = view
        stickerViews.forEach { v ->
            v.isEnabled = v === view
            stickerHandles[v]?.let { (d, a) ->
                d.visibility = if (v === view) View.VISIBLE else View.GONE
                a.visibility = if (v === view) View.VISIBLE else View.GONE
            }
        }
        selectSticker(view)
        // 等布局完成后再定位编辑钮（新增贴纸首次进入时 left/width 尚未就绪）
        view.post { if (editingSticker === view) updateHandles(view) }
        if (menuOpen) {
            binding.menuScrim.visibility = View.GONE
            binding.creativeMenu.visibility = View.GONE
            binding.btnCreative.visibility = View.GONE
            menuControls(false)
        }
    }

    /** 退出编辑态回到正常拍照模式：收起编辑钮、取消选中、还原控件并收起面板 */
    private fun exitEditMode() {
        if (editingSticker == null) return
        editingSticker = null
        stickerViews.forEach { v ->
            v.isEnabled = false
            stickerHandles[v]?.let { (d, a) ->
                d.visibility = View.GONE
                a.visibility = View.GONE
            }
        }
        selectSticker(null)
        if (menuOpen) closeCreativeMenu()
        binding.btnCreative.visibility = View.VISIBLE
    }

    /** 选中一张贴纸（金框）；传 null 清除所有选中态 */
    private fun selectSticker(view: View?) {
        stickerViews.forEach { v ->
            v.background = if (v === view)
                ContextCompat.getDrawable(this, R.drawable.bg_sticker_border) else null
        }
        selectedSticker = view
    }

    private fun removeSticker(view: View) {
        if (editingSticker === view) {
            // 编辑态中删除：直接回到正常拍照模式
            editingSticker = null
            stickerViews.forEach { v ->
                v.isEnabled = false
                stickerHandles[v]?.let { (d, a) ->
                    d.visibility = View.GONE
                    a.visibility = View.GONE
                }
            }
            selectedSticker = null
            if (menuOpen) closeCreativeMenu()
            binding.btnCreative.visibility = View.VISIBLE
        }
        binding.stickerLayer.removeView(view)
        val btns = stickerHandles.remove(view)
        btns?.let { (d, a) ->
            binding.stickerLayer.removeView(d)
            binding.stickerLayer.removeView(a)
        }
        stickerViews.remove(view)
        if (selectedSticker === view) selectedSticker = null
        updateStickerCount()
    }

    /** 清空全部贴纸（清除全部效果时调用） */
    private fun clearStickers() {
        if (editingSticker != null) exitEditMode()
        binding.stickerLayer.removeAllViews()
        stickerViews.clear()
        stickerHandles.clear()
        selectedSticker = null
        updateStickerCount()
    }

    /** 更新右上角胶囊的贴纸计数（n / 03） */
    private fun updateStickerCount() {
        binding.tvPhotoCount.text = String.format("%02d / 03", stickerViews.size)
    }

    /** 按当前叠加层尺寸重算相框矩阵（contain，居中），并同步压暗层镂空矩形 */
    private fun updateFrameMatrix() {
        val art = frameArt ?: return
        val overlay = binding.frameOverlay
        val w = overlay.width.toFloat()
        val h = overlay.height.toFloat()
        if (w <= 0f || h <= 0f) return
        // contain：完整显示相框，与 FIT_CENTER 取景一致
        val s = minOf(w / art.width, h / art.height)
        overlay.imageMatrix = Matrix().apply {
            setScale(s, s)
            postTranslate((w - art.width * s) / 2f, (h - art.height * s) / 2f)
        }
        // 同步：边框矩形（供压暗层镂空 + 出图裁剪用）
        val fw = art.width * s
        val fh = art.height * s
        val rect = RectF((w - fw) / 2f, (h - fh) / 2f, (w + fw) / 2f, (h + fh) / 2f)
        frameViewRect = rect
        binding.frameDim.setHoleRect(rect)
    }

    // ---------- 生命周期 ----------

    override fun onRestart() {
        super.onRestart()
        // 后台长时间放置后相机会话可能被系统回收（厂商 Extension 会话尤其常见），
        // 回到前台时无条件重绑一次，保证预览恢复；变焦/曝光设定会自动带回。
        // 冷启动不走这里（onCreate 已 start），只有后台返回才会触发。
        camera.start()
    }

    override fun onResume() {
        super.onResume()
    }

    override fun onPause() {
        super.onPause()
    }

    companion object {
        /** 创意面板分类 */
        private const val CATEGORY_FILTER = 0
        private const val CATEGORY_FRAME = 1
        private const val CATEGORY_STICKER = 2

        /** 贴纸数量上限（右上角胶囊计数 n / 03） */
        private const val MAX_STICKERS = 3

        private const val ZOOM_SLIDER_STEPS = 1000
        private const val EXPOSURE_THROTTLE_MS = 120L
        private const val MARKER_VISIBLE_MS = 2500L

        /** 出图 JPEG 质量（90：编码速度与画质的平衡点，肉眼与 95 无差） */
        private const val JPEG_QUALITY = 95

        /** 对焦环可移动半径（dp，相对对焦基准位置上下对称） */
        private const val RING_MOVE_RANGE_DP = 90f
        private const val UNSUPPORTED_TOAST_THROTTLE_MS = 2000L
    }
}
