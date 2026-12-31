package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.hypot

/**
 * 编辑页文字预览叠加层：盖在视频预览之上，按导出可见画面矩形
 * （裁剪框/宽高比映射后的区域）定位文字，与导出 overlay 同口径。
 *
 * 手势（仅存在文字时拦截预览区触摸，无文字时完全透传）：
 * - 单指按住文字块拖动改位置（钳制在画面内）；
 * - 双指在预览画面内捏合缩放字号（与对话框滑杆同一参数），
 *   文字中心锚定并随捏合中点平移，可边捏边移；
 * - 单指落在文字外不移动文字，等待第二指进入捏合。
 * 播放/上一帧/下一帧/全屏等控件在本层之上，触摸优先归控件，
 * 不会被手势抢走；时间线是独立 View，双指缩放互不串扰。
 */
class TextOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var config: TextOverlayConfig = TextOverlayConfig()
    // 导出可见画面在本 View 坐标系中的矩形（由 Activity 按 Surface 位置+裁剪映射传入）
    private val frameRect = RectF()
    private var bitmap: Bitmap? = null
    // 位图缓存键（不含字号/位置）：字号变化时先等比缩放旧图显示，
    // 停顿后再重渲染，避免捏合/滑杆逐事件主线程重渲染整块 Bitmap
    private var bitmapBaseKey: String? = null
    private var bitmapSizePercent = 0f
    private var bitmapRenderFrameWidth = 0
    private var bitmapTargetWidth = 0
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable {
        bitmapBaseKey = null
        invalidate()
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val density = resources.displayMetrics.density
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.WHITE
        setShadowLayer(2f * density, 0f, 0f, Color.BLACK)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.BLACK
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xCC000000.toInt()
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
    }

    /** 手势改动回调（位置/字号已写入新配置，与对话框共用同一参数通路） */
    var onGestureConfigChanged: ((TextOverlayConfig) -> Unit)? = null

    private enum class Gesture { NONE, PENDING, DRAG, PINCH }

    private var gesture = Gesture.NONE
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    // 捏合基准：开始时的指距/字号/中点/文字中心，移动时按增量映射不跳变
    private var pinchStartSpan = 0f
    private var pinchStartSizePercent = TextOverlayConfig.DEFAULT_SIZE_PERCENT
    private var pinchStartMidX = 0f
    private var pinchStartMidY = 0f
    private var pinchStartCenterX = 0f
    private var pinchStartCenterY = 0f

    fun setConfig(newConfig: TextOverlayConfig) {
        if (newConfig == config) return
        config = newConfig
        invalidate()
    }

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
        // 按预览画面宽渲染（上限 1440 防大屏内存浪费），比例与导出一致。
        // 位图内容与位置无关，缓存键不含 posX/posY，拖动时不重渲染；
        // 字号变化（捏合/滑杆）先缩放旧图、停顿 160ms 后再重渲染，
        // 逐事件重渲染整块 Bitmap 会掉帧，长文大字时尤其明显。
        val renderWidth = frameRect.width().toInt().coerceIn(16, 1440)
        val s = config.sanitized()
        // 渲染画面高按预览宽高比换算（块高上限口径与导出一致），
        // 高度进缓存键：画面比例变化（如裁剪）须重渲染
        val renderHeight = if (frameRect.width() > 0f) {
            (renderWidth * frameRect.height() / frameRect.width()).toInt()
        } else {
            0
        }
        val baseKey = "${s.text}|${s.colorArgb}|${s.strokeEnabled}|${s.strokeColorArgb}" +
            "|${s.bold}|${s.opacity}@${renderWidth}x$renderHeight"
        val cached = bitmap
        if (cached != null && baseKey == bitmapBaseKey &&
            renderWidth == bitmapTargetWidth
        ) {
            if (s.sizePercent != bitmapSizePercent) {
                refreshHandler.removeCallbacks(refreshRunnable)
                refreshHandler.postDelayed(refreshRunnable, 160L)
            }
            return cached
        }
        refreshHandler.removeCallbacks(refreshRunnable)
        recycleBitmap()
        val rendered = TextOverlayRenderer.renderBitmapWithInfo(
            config, renderWidth, renderHeight
        )
        bitmap = rendered?.bitmap
        bitmapBaseKey = if (rendered != null) baseKey else null
        bitmapSizePercent = s.sizePercent
        bitmapRenderFrameWidth = rendered?.renderFrameWidth ?: renderWidth
        bitmapTargetWidth = renderWidth
        return bitmap
    }

    private fun recycleBitmap() {
        bitmap?.let { if (!it.isRecycled) it.recycle() }
        bitmap = null
        bitmapBaseKey = null
        bitmapSizePercent = 0f
        bitmapRenderFrameWidth = 0
        bitmapTargetWidth = 0
    }

    /** 当前文字块在本 View 坐标系中的矩形；无文字返回 null */
    private fun blockRect(): RectF? {
        val bmp = ensureBitmap() ?: return null
        // 渲染宽可能被钳制/降采样，按实际渲染画面宽等比放大到预览画面；
        // 字号刚变化、旧图尚未重渲染时再乘字号比例，尺寸与目标一致
        val sizeRatio = if (bitmapSizePercent > 0f) {
            config.sanitized().sizePercent / bitmapSizePercent
        } else {
            1f
        }
        val scale = frameRect.width() /
            bitmapRenderFrameWidth.coerceAtLeast(1).toFloat() * sizeRatio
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
        if (gesture == Gesture.DRAG || gesture == Gesture.PINCH) {
            drawSelection(canvas, rect)
        }
        if (gesture == Gesture.PINCH) {
            drawSizeLabel(canvas, rect)
        }
    }

    /** 拖动/捏合时的选中框 + 四角手柄，松手消失 */
    private fun drawSelection(canvas: Canvas, rect: RectF) {
        val pad = 4f * density
        val sel = RectF(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad)
        canvas.drawRoundRect(sel, 4f * density, 4f * density, selectionPaint)
        val r = 5f * density
        for ((cx, cy) in listOf(
            sel.left to sel.top, sel.right to sel.top,
            sel.left to sel.bottom, sel.right to sel.bottom
        )) {
            canvas.drawCircle(cx, cy, r, handlePaint)
            canvas.drawCircle(cx, cy, r, handleStrokePaint)
        }
    }

    /** 捏合时在文字块上方显示当前字号百分比 */
    private fun drawSizeLabel(canvas: Canvas, rect: RectF) {
        val label = String.format(Locale.US, "字号 %.1f%%", config.sanitized().sizePercent)
        val textWidth = labelTextPaint.measureText(label)
        val padH = 8f * density
        val labelHeight = 22f * density
        val centerX = ((rect.left + rect.right) / 2f)
            .coerceIn(textWidth / 2f + padH, width - textWidth / 2f - padH)
        var labelTop = rect.top - labelHeight - 10f * density
        if (labelTop < 0f) labelTop = rect.bottom + 10f * density
        val bg = RectF(
            centerX - textWidth / 2f - padH, labelTop,
            centerX + textWidth / 2f + padH, labelTop + labelHeight
        )
        canvas.drawRoundRect(bg, labelHeight / 2f, labelHeight / 2f, labelBgPaint)
        val baseline = labelTop + labelHeight / 2f -
            (labelTextPaint.descent() + labelTextPaint.ascent()) / 2f
        canvas.drawText(label, centerX, baseline, labelTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!config.isActive) return false
        val rect = blockRect() ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 只接管导出画面内的触摸；画面外（黑边）透传
                if (!frameRect.contains(event.x, event.y)) return false
                activePointerId = event.getPointerId(0)
                // 扩大命中区便于手指拖动；落在文字外只等待第二指捏合，不移动
                val hit = RectF(rect).apply { inset(-16f * density, -16f * density) }
                gesture = if (hit.contains(event.x, event.y)) {
                    dragOffsetX = event.x - rect.left
                    dragOffsetY = event.y - rect.top
                    Gesture.DRAG
                } else {
                    Gesture.PENDING
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (gesture == Gesture.NONE || event.pointerCount < 2) return false
                startPinch(event, rect)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (gesture) {
                    Gesture.DRAG -> {
                        val index = event.findPointerIndex(activePointerId)
                            .takeIf { it >= 0 } ?: 0
                        moveDragTo(event.getX(index), event.getY(index), rect)
                        return true
                    }
                    Gesture.PINCH -> {
                        if (event.pointerCount < 2) return true
                        movePinch(event)
                        return true
                    }
                    Gesture.PENDING -> return true
                    Gesture.NONE -> return false
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (gesture != Gesture.PINCH) return false
                // 松开一指后剩余手指无缝接续拖动：以当前块位置重锚偏移，不跳位
                val upIndex = event.actionIndex
                val remainingIndex = if (upIndex == 0) 1 else 0
                if (remainingIndex >= event.pointerCount) {
                    endGesture()
                    return true
                }
                activePointerId = event.getPointerId(remainingIndex)
                dragOffsetX = event.getX(remainingIndex) - rect.left
                dragOffsetY = event.getY(remainingIndex) - rect.top
                gesture = Gesture.DRAG
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gesture == Gesture.NONE) return false
                val wasActive = gesture == Gesture.DRAG || gesture == Gesture.PINCH
                endGesture()
                if (wasActive) performClick()
                return true
            }
        }
        return false
    }

    private fun startPinch(event: MotionEvent, rect: RectF) {
        pinchStartSpan = spanOf(event)
        pinchStartSizePercent = config.sanitized().sizePercent
        pinchStartMidX = (event.getX(0) + event.getX(1)) / 2f
        pinchStartMidY = (event.getY(0) + event.getY(1)) / 2f
        pinchStartCenterX = (rect.left + rect.right) / 2f
        pinchStartCenterY = (rect.top + rect.bottom) / 2f
        gesture = Gesture.PINCH
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun movePinch(event: MotionEvent) {
        val span = spanOf(event)
        val midX = (event.getX(0) + event.getX(1)) / 2f
        val midY = (event.getY(0) + event.getY(1)) / 2f
        val newSize = TextOverlayConfig.pinchSizePercent(
            pinchStartSizePercent, pinchStartSpan, span
        )
        // 文字中心锚定：随捏合中点平移，尺寸变化本身不挪中心
        val targetCenterX = pinchStartCenterX + (midX - pinchStartMidX)
        val targetCenterY = pinchStartCenterY + (midY - pinchStartMidY)
        config = config.copy(sizePercent = newSize)
        val newRect = blockRect() ?: return
        val pos = TextOverlayConfig.posForBlockCenter(
            frameRect.width().toInt(), frameRect.height().toInt(),
            newRect.width().toInt(), newRect.height().toInt(),
            targetCenterX - frameRect.left, targetCenterY - frameRect.top
        )
        config = config.copy(posX = pos[0], posY = pos[1])
        invalidate()
        onGestureConfigChanged?.invoke(config)
    }

    private fun moveDragTo(x: Float, y: Float, rect: RectF) {
        val newLeft = x - dragOffsetX - frameRect.left
        val newTop = y - dragOffsetY - frameRect.top
        val posX = TextOverlayConfig.posFromBlockLeftPx(
            frameRect.width().toInt(), rect.width().toInt(), newLeft
        )
        val posY = TextOverlayConfig.posFromBlockTopPx(
            frameRect.height().toInt(), rect.height().toInt(), newTop
        )
        config = config.copy(posX = posX, posY = posY)
        invalidate()
        onGestureConfigChanged?.invoke(config)
    }

    private fun spanOf(event: MotionEvent): Float =
        hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))

    private fun endGesture() {
        gesture = Gesture.NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
        parent?.requestDisallowInterceptTouchEvent(false)
        // 松手立即按最终字号重渲染，不等节流延迟
        refreshHandler.removeCallbacks(refreshRunnable)
        if (bitmap != null &&
            config.sanitized().sizePercent != bitmapSizePercent
        ) {
            bitmapBaseKey = null
        }
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        gesture = Gesture.NONE
        refreshHandler.removeCallbacks(refreshRunnable)
        recycleBitmap()
        super.onDetachedFromWindow()
    }
}
