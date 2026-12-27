package com.zzzcam.app.sticker

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 贴纸触摸手势（仅创意菜单呼出时启用，按下即进入编辑态）：
 *  - 单指拖动移动
 *  - 双指捏合缩放 + 旋转（围绕贴纸中心）
 *  - 按下回调选中（进入编辑态，显示左上删除键 / 右下调整键）
 * 删除走左上角删除键，右下调整键的两锚点缩放旋转由 MainActivity 实现。
 */
class StickerTouchListener(
    private val onSelect: () -> Unit,
    private val onTransform: (() -> Unit)? = null,
) : View.OnTouchListener {

    private val mode = intArrayOf(0) // 0 空闲 / 1 拖动 / 2 双指
    private var lastX = 0f
    private var lastY = 0f
    private var lastDist = 0f
    private var lastAngle = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode[0] = 1
                lastX = e.rawX; lastY = e.rawY
                onSelect()
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount >= 2) {
                mode[0] = 2
                // 任意时刻手指集合变化都重记基线，避免旧基线与新指距差导致跳变
                lastDist = distance(e)
                lastAngle = angle(e)
            }

            MotionEvent.ACTION_MOVE -> when {
                mode[0] == 1 -> {
                    val dx = e.rawX - lastX
                    val dy = e.rawY - lastY
                    v.translationX += dx
                    v.translationY += dy
                    lastX = e.rawX; lastY = e.rawY
                    onTransform?.invoke()
                }
                mode[0] == 2 && e.pointerCount >= 2 -> {
                    val dist = distance(e)
                    val ang = angle(e)
                    if (lastDist > 0) {
                        val ratio = dist / lastDist
                        v.scaleX = (v.scaleX * ratio).coerceIn(0.3f, 5f)
                        v.scaleY = (v.scaleY * ratio).coerceIn(0.3f, 5f)
                    }
                    v.rotation += Math.toDegrees((ang - lastAngle).toDouble()).toFloat()
                    lastDist = dist; lastAngle = ang
                    onTransform?.invoke()
                }
            }

            MotionEvent.ACTION_POINTER_UP -> when {
                // 抬起一根后仍剩 ≥2 指：留在双指模式，用剩余手指重记基线（防距离突变跳变）
                e.pointerCount - 1 >= 2 -> {
                    val (i, j) = when (e.actionIndex) {
                        0 -> 1 to 2
                        1 -> 0 to 2
                        else -> 0 to 1
                    }
                    mode[0] = 2
                    lastDist = hypot(e.getX(i) - e.getX(j), e.getY(i) - e.getY(j))
                    lastAngle = atan2(e.getY(j) - e.getY(i), e.getX(j) - e.getX(i))
                }
                // 剩一根手指继续拖动
                e.pointerCount - 1 == 1 -> {
                    val idx = if (e.actionIndex == 0) 1 else 0
                    mode[0] = 1
                    lastX = e.getRawX(idx); lastY = e.getRawY(idx)
                }
                else -> mode[0] = 0
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode[0] = 0
        }
        return true
    }

    private fun distance(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return sqrt(dx * dx + dy * dy)
    }

    private fun angle(e: MotionEvent): Float =
        atan2(e.getY(1) - e.getY(0), e.getX(1) - e.getX(0))
}
