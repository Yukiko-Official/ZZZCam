package com.zzzcam.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * 边框压暗层：整屏盖一层半透明黑，仅"镂空"边框矩形区域（框内取景保持原亮度）。
 * 镂空矩形由 [setHoleRect] 传入（View 坐标系）；传 null 即整层隐藏。
 */
class FrameDimView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DIM_COLOR
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    /** 镂空矩形（边框素材映射到取景器的位置），null = 不压暗 */
    private var holeRect: RectF? = null

    fun setHoleRect(rect: RectF?) {
        holeRect = rect?.let { RectF(it) }
        visibility = if (rect == null) GONE else VISIBLE
        contentDescription = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val rect = holeRect ?: return
        val save = canvas.saveLayer(null, null)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(rect, clearPaint)
        canvas.restoreToCount(save)
    }

    companion object {
        /** 压暗色：70% 黑 */
        private const val DIM_COLOR = 0xB3000000.toInt()
    }
}
