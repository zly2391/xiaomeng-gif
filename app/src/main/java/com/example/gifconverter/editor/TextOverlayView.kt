package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * 编辑页文字预览叠加层：盖在视频预览之上，按导出可见画面矩形
 * （裁剪框/宽高比映射后的区域）定位文字，与导出 overlay 同口径。
 * 文字块可直接拖动改位置；触摸不在文字块上时不拦截，
 * 播放/撤销等按钮照常可用。
 */
class TextOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var config: TextOverlayConfig = TextOverlayConfig()
    // 导出可见画面在本 View 坐标系中的矩形（由 Activity 按 Surface 位置+裁剪映射传入）
    private val frameRect = RectF()
    private var bitmap: Bitmap? = null
    private var bitmapKey: String? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** 拖动改位置回调（相对坐标 0..1） */
    var onPositionChanged: ((posX: Float, posY: Float) -> Unit)? = null

    private var dragging = false
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    fun setConfig(newConfig: TextOverlayConfig) {
        if (newConfig == config) return
        config = newConfig
        invalidate()
    }

    fun currentConfig(): TextOverlayConfig = config

    /** 设置导出可见画面矩形（View 坐标系像素） */
    fun setFrameRect(left: Float, top: Float, right: Float, bottom: Float) {
        if (frameRect.left == left && frameRect.top == top &&
            frameRect.right == right && frameRect.bottom == bottom
        ) {
            return
        }
        frameRect.set(left, top, right, bottom)
        invalidate()
    }

    private fun ensureBitmap(): Bitmap? {
        if (!config.isActive || frameRect.width() <= 0f) {
            recycleBitmap()
            return null
        }
        // 按预览画面宽渲染（上限 1440 防大屏内存浪费），比例与导出一致
        val renderWidth = frameRect.width().toInt().coerceIn(16, 1440)
        val key = "${config.cacheKeyPart()}@$renderWidth"
        if (key != bitmapKey) {
            recycleBitmap()
            bitmap = TextOverlayRenderer.renderBitmap(config, renderWidth)
            bitmapKey = key
        }
        return bitmap
    }

    private fun recycleBitmap() {
        bitmap?.let { if (!it.isRecycled) it.recycle() }
        bitmap = null
        bitmapKey = null
    }

    /** 当前文字块在本 View 坐标系中的矩形；无文字返回 null */
    private fun blockRect(): RectF? {
        val bmp = ensureBitmap() ?: return null
        // 渲染宽可能被钳制，按比例缩放到预览画面宽
        val scale = frameRect.width() /
            frameRect.width().toInt().coerceIn(16, 1440).toFloat()
        val blockWidth = bmp.width * scale
        val blockHeight = bmp.height * scale
        val left = frameRect.left + TextOverlayConfig.blockLeftPx(
            frameRect.width().toInt(), blockWidth.toInt(), config.posX
        )
        val top = frameRect.top + TextOverlayConfig.blockTopPx(
            frameRect.height().toInt(), blockHeight.toInt(), config.posY
        )
        return RectF(left, top, left + blockWidth, top + blockHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = ensureBitmap() ?: return
        val rect = blockRect() ?: return
        canvas.drawBitmap(bmp, null, rect, bitmapPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!config.isActive) return false
        val rect = blockRect() ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 扩大命中区便于手指拖动
                val hit = RectF(rect).apply { inset(-24f, -24f) }
                if (!hit.contains(event.x, event.y)) return false
                dragging = true
                dragOffsetX = event.x - rect.left
                dragOffsetY = event.y - rect.top
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                val newLeft = event.x - dragOffsetX - frameRect.left
                val newTop = event.y - dragOffsetY - frameRect.top
                val posX = TextOverlayConfig.posFromBlockLeftPx(
                    frameRect.width().toInt(), rect.width().toInt(), newLeft
                )
                val posY = TextOverlayConfig.posFromBlockTopPx(
                    frameRect.height().toInt(), rect.height().toInt(), newTop
                )
                config = config.copy(posX = posX, posY = posY)
                invalidate()
                onPositionChanged?.invoke(posX, posY)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        recycleBitmap()
        super.onDetachedFromWindow()
    }
}
