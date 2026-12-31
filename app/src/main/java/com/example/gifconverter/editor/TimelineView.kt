package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class TimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface OnTimelineChangeListener {
        fun onTimelineScroll(positionMs: Float)
        fun onSegmentClick(segment: VideoSegment)
        fun onEmptyAreaClick(positionMs: Float)
        fun onDraggingStart()
        fun onDraggingEnd()
    }

    private var listener: OnTimelineChangeListener? = null

    fun setOnTimelineChangeListener(listener: OnTimelineChangeListener?) {
        this.listener = listener
    }

    private var videoUri: Uri? = null
    private var videoDurationMs: Long = 0L

    private var pixelsPerMs = DEFAULT_PIXELS_PER_MS

    /** 当前时间线缩放（像素/毫秒），供 scrubbing 容差计算。 */
    val currentPixelsPerMs: Float get() = pixelsPerMs
    private val minPixelsPerMs = 0.005f
    private val maxPixelsPerMs = 2.0f
    private val playheadWidth = 3f
    private val playheadHandleSize = 20f

    private var lastTouchDistance = 0f
    private var isPinching = false

    private val backgroundPaint = Paint().apply {
        color = 0xFF1A1A1A.toInt()
        style = Paint.Style.FILL
    }

    private val trackPaint = Paint().apply {
        color = 0xFF2A2A2A.toInt()
        style = Paint.Style.FILL
    }

    private val playheadPaint = Paint().apply {
        color = 0xFFFF5722.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val playheadHandlePaint = Paint().apply {
        color = 0xFFFF5722.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val borderPaint = Paint().apply {
        color = 0xFF4A4A4A.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val timeTextPaint = Paint().apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 12f
        isAntiAlias = true
    }

    private val segmentPaint = Paint().apply {
        color = 0xFF4A90D9.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val selectedSegmentPaint = Paint().apply {
        color = 0xFF5DADE2.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val segmentBorderPaint = Paint().apply {
        color = 0xFF2C3E50.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
        isAntiAlias = true
    }

    // 预分配RectF对象，避免在onDraw中重复创建（性能优化）
    private val segmentRectF = RectF()

    private var currentPositionMs: Float = 0f
    private var isDraggingTimeline = false
    private var draggingMoved = false
    private var lastTouchX = 0f
    private var lastTouchPositionMs = 0f
    private val playheadRect = RectF()
    
    // 上次已上报的拖动位置（毫秒取整）：位置没变不重复上报，
    // 频繁 seek 的合并交给 ExoPlayer scrubbing mode，不再本地防抖
    private var lastEmittedDragMs = Long.MIN_VALUE

    private val segments = mutableListOf<VideoSegment>()
    private var selectedSegmentId: Long = -1
    
    // 长按检测相关
    private val handler = Handler(Looper.getMainLooper())
    private var pendingLongPressSegment: VideoSegment? = null
    private var isLongPressDetected = false
    private val longPressTimeoutMs = 300L
    private var longPressInitialX = 0f
    private var longPressInitialY = 0f
    private val longPressSlop = 10f
    
    private val longPressRunnable = Runnable {
        pendingLongPressSegment?.let { segment ->
            isLongPressDetected = true
            selectedSegmentId = segment.id
            invalidate()
            listener?.onSegmentClick(segment)
        }
    }

    // 缩略图加载/解码/缓存：独立 ThumbnailLoader，本 View 只持有引用绘制
    private val thumbnailLoader = ThumbnailLoader(context, handler) { invalidate() }
    private val thumbnails: List<ThumbnailInfo> get() = thumbnailLoader.thumbnails

    private val selectedOverlayPaint = Paint().apply {
        color = 0x405DADE2
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val thumbnailPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
    }

    // 拖动播放头时右下角浮层预览
    private val previewBubblePaint = Paint().apply {
        color = 0xE6000000.toInt()
        isAntiAlias = true
    }
    private val previewBubbleBorderPaint = Paint().apply {
        color = 0xFF4FC3F7.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
        isAntiAlias = true
    }
    private val previewBubbleRect = RectF()
    private val previewDstRect = RectF()

    // 刻度标签缓存：同一时刻标签不变，避免每帧 String.format
    private val timeLabelCache = HashMap<Long, String>()

    // 片段前缀和缓存（setSegments 时重算）：合成总时长/片段起点 O(1)
    private var segmentPrefix = LongArray(1)
    private var cachedCompositionDurationMs = 0L

    // 上次实际绘制的播放头位置：播放中位移不足 1px 不重绘
    private var lastDrawnPositionMs = Float.NaN

    // 预分配绘制对象，避免在 onDraw 中反复创建
    private val minorTickPaint = Paint().apply {
        color = 0xFF3A3A3A.toInt()
        strokeWidth = 1f
    }
    private val thumbnailSrcRect = android.graphics.Rect()
    private val thumbnailDstRect = RectF()
    
    // 吸附阈值用像素制：按当前缩放换算成毫秒，各缩放档手感一致
    private val snapThresholdPx = 24f * resources.displayMetrics.density

    // 片段按顺序拼接后的总时长（缓存，setSegments 时重算）
    private val compositionDurationMs: Long
        get() = cachedCompositionDurationMs.takeIf { it > 0L } ?: videoDurationMs

    /** 第 index 个片段在合成时间轴上的起点（前缀和 O(1)） */
    private fun compositionStartOf(index: Int): Long =
        segmentPrefix[index.coerceIn(0, segments.size)]

    private fun recomputeSegmentCache() {
        segmentPrefix = segmentPrefixSums(
            segments.map { SegmentSpan(it.startTime, it.endTime) }
        )
        cachedCompositionDurationMs = segmentPrefix.lastOrNull() ?: 0L
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()

        canvas.drawRect(0f, 0f, viewWidth, viewHeight, backgroundPaint)

        val trackTop = 20f
        val trackBottom = viewHeight - 10f

        val playheadX = viewWidth / 2

        val totalWidth = compositionDurationMs * pixelsPerMs
        val scrollOffset = playheadX - currentPositionMs * pixelsPerMs

        drawTimeAxis(canvas, scrollOffset, totalWidth, trackTop, viewHeight)

        segments.forEachIndexed { index, segment ->
            // 片段按顺序首尾相接排布，宽度等于自身时长，粘贴的副本自然排在后面
            val compStart = compositionStartOf(index)
            val duration = segment.endTime - segment.startTime
            val segmentLeft = compStart * pixelsPerMs + scrollOffset
            val segmentRight = (compStart + duration) * pixelsPerMs + scrollOffset
            val segmentTop = trackTop + 5
            val segmentBottom = trackBottom - 20

            if (segmentRight > 0 && segmentLeft < viewWidth) {
                // 使用预分配的RectF对象，避免在绘制时分配内存
                segmentRectF.set(segmentLeft, segmentTop, segmentRight, segmentBottom)

                // 先画片段底色、再画缩略图，避免不透明填充盖住缩略图
                val paint = if (segment.id == selectedSegmentId) selectedSegmentPaint else segmentPaint
                canvas.drawRoundRect(segmentRectF, 4f, 4f, paint)
                if (pixelsPerMs >= THUMBNAIL_MIN_PIXELS_PER_MS) {
                    drawThumbnailsForSegment(
                        canvas, segment, segmentLeft, segmentRight,
                        segmentTop, segmentBottom, viewWidth
                    )
                }
                if (segment.id == selectedSegmentId) {
                    canvas.drawRoundRect(segmentRectF, 4f, 4f, selectedOverlayPaint)
                }
                canvas.drawRoundRect(segmentRectF, 4f, 4f, segmentBorderPaint)
            }
        }

        canvas.drawRect(0f, trackTop, viewWidth, trackBottom, borderPaint)

        canvas.drawRect(playheadX - playheadWidth / 2, trackTop, playheadX + playheadWidth / 2, trackBottom, playheadPaint)

        canvas.drawCircle(playheadX, trackTop + playheadHandleSize / 2, playheadHandleSize / 2, playheadHandlePaint)

        canvas.drawCircle(playheadX, trackBottom - playheadHandleSize / 2, playheadHandleSize / 2, playheadHandlePaint)

        if (isDraggingTimeline && draggingMoved) {
            drawDragPreview(canvas, viewWidth, viewHeight)
        }
        lastDrawnPositionMs = currentPositionMs
    }

    /** 拖动过程中在右下角显示播放头附近的缩略图，弥补 seek 跟手性不足 */
    private fun drawDragPreview(canvas: Canvas, viewWidth: Float, viewHeight: Float) {
        val sourceMs = compositionToSourceMs(currentPositionMs.toLong())
        val thumbnail = thumbnailLoader.findThumbnail(sourceMs) ?: return
        val bitmap = thumbnail.bitmap
        if (bitmap.isRecycled) return

        val density = resources.displayMetrics.density
        val maxWidth = 120f * density
        val maxHeight = 68f * density
        val scale = minOf(maxWidth / bitmap.width, maxHeight / bitmap.height)
        val drawWidth = bitmap.width * scale
        val drawHeight = bitmap.height * scale

        val margin = 8f * density
        val padding = 3f * density
        val right = viewWidth - margin
        val bottom = viewHeight - margin
        val left = right - drawWidth
        val top = bottom - drawHeight

        previewBubbleRect.set(left - padding, top - padding, right + padding, bottom + padding)
        canvas.drawRoundRect(previewBubbleRect, 6f * density, 6f * density, previewBubblePaint)
        canvas.drawRoundRect(previewBubbleRect, 6f * density, 6f * density, previewBubbleBorderPaint)

        thumbnailSrcRect.set(0, 0, bitmap.width, bitmap.height)
        previewDstRect.set(left, top, right, bottom)
        canvas.drawBitmap(bitmap, thumbnailSrcRect, previewDstRect, thumbnailPaint)
    }

    /** 合成时间 → 源视频时间（拖动浮层按源时间取缩略图，前缀和二分） */
    private fun compositionToSourceMs(compositionMs: Long): Long {
        val (index, offset) = compositionToSegment(segmentPrefix, compositionMs)
            ?: return 0L
        return segments[index].startTime + offset
    }

    private fun drawThumbnailsForSegment(
        canvas: Canvas, segment: VideoSegment, left: Float, right: Float,
        top: Float, bottom: Float, viewWidth: Float
    ) {
        val segmentDuration = segment.endTime - segment.startTime
        // 胶片条式槽宽：轨道高 × 视频宽高比（钳制 40..120dp），
        // 竖屏每格接近完整画面，不再是 50px 细长条；无缩略图时回退 48dp。
        // 槽宽只定分格密度，每格时间仍按片段时长均分，映射不变。
        val referenceBitmap = thumbnails.firstOrNull { !it.bitmap.isRecycled }?.bitmap
        val bitmapAspect = if (referenceBitmap != null && referenceBitmap.height > 0) {
            referenceBitmap.width.toFloat() / referenceBitmap.height
        } else {
            0f
        }
        val targetSlotWidth = thumbnailSlotWidthPx(
            trackHeightPx = bottom - top,
            bitmapAspect = bitmapAspect,
            density = resources.displayMetrics.density
        )
        val thumbnailCount = kotlin.math.round((right - left) / targetSlotWidth)
            .toInt().coerceAtLeast(1)
        val slotWidth = (right - left) / thumbnailCount
        if (slotWidth <= 0f) return
        // 只绘制与可见区相交的槽位，避免大缩放下每帧数千次 drawBitmap
        val firstVisible = kotlin.math.floor((0f - left) / slotWidth).toInt()
            .coerceIn(0, thumbnailCount - 1)
        val lastVisible = kotlin.math.ceil((viewWidth - left) / slotWidth).toInt()
            .coerceIn(0, thumbnailCount - 1)

        for (i in firstVisible..lastVisible) {
            val thumbnailTime = segment.startTime + (segmentDuration * i / thumbnailCount)
            val thumbnail = thumbnailLoader.findThumbnail(thumbnailTime)

            if (thumbnail != null && !thumbnail.bitmap.isRecycled) {
                val thumbLeft = left + (right - left) * i / thumbnailCount
                val thumbRight = thumbLeft + (right - left) / thumbnailCount

                // aspect-fill 中心裁剪：源矩形与槽位同宽高比，填满不变形
                //（旧写法整幅 Bitmap 拉进窄高槽，竖屏被压扁拉长）
                val src = aspectFillSourceRect(
                    bitmapWidth = thumbnail.bitmap.width,
                    bitmapHeight = thumbnail.bitmap.height,
                    slotWidth = thumbRight - thumbLeft,
                    slotHeight = bottom - top
                )
                if (src.right <= src.left || src.bottom <= src.top) continue
                thumbnailSrcRect.set(src.left, src.top, src.right, src.bottom)
                thumbnailDstRect.set(thumbLeft, top, thumbRight.coerceAtMost(right), bottom)
                canvas.drawBitmap(thumbnail.bitmap, thumbnailSrcRect, thumbnailDstRect, thumbnailPaint)
            }
        }
    }

    private fun drawTimeAxis(canvas: Canvas, scrollOffset: Float, totalWidth: Float, trackTop: Float, viewHeight: Float) {
        val startMs = (-scrollOffset / pixelsPerMs).toLong()
        val endMs = ((width - scrollOffset) / pixelsPerMs).toLong()

        val stepMs = if (pixelsPerMs < 0.02f) {
            5000L
        } else if (pixelsPerMs < 0.05f) {
            2000L
        } else if (pixelsPerMs < 0.1f) {
            1000L
        } else {
            500L
        }

        val minorStepMs = stepMs / 5

        var currentMs = ((startMs / minorStepMs) * minorStepMs) - minorStepMs
        if (currentMs < 0) currentMs = 0

        while (currentMs <= endMs && currentMs <= compositionDurationMs) {
            val x = currentMs * pixelsPerMs + scrollOffset
            if (x >= 0 && x <= width) {
                if (currentMs % stepMs == 0L) {
                    canvas.drawLine(x, trackTop - 15, x, trackTop, borderPaint)
                    val timeStr = formatTime(currentMs)
                    // 基线在轨道上方留字高：旧 y=trackTop-20=0，标签上半被裁掉
                    canvas.drawText(timeStr, x - 15, trackTop - 6, timeTextPaint)
                } else if (pixelsPerMs > 0.05f) {
                    canvas.drawLine(x, trackTop - 8, x, trackTop, minorTickPaint)
                }
            }
            currentMs += minorStepMs
        }
    }

    private fun formatTime(ms: Long): String {
        timeLabelCache[ms]?.let { return it }
        if (timeLabelCache.size >= 512) timeLabelCache.clear()
        val label = formatTimelineLabel(ms)
        timeLabelCache[ms] = label
        return label
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_DOWN -> {
                if (!isPinching) {
                    val clickedSegment = findSegmentAtPosition(event.x, event.y)
                    if (clickedSegment != null) {
                        // 开始长按检测
                        pendingLongPressSegment = clickedSegment
                        longPressInitialX = event.x
                        longPressInitialY = event.y
                        isLongPressDetected = false
                        handler.postDelayed(longPressRunnable, longPressTimeoutMs)
                        return true
                    }

                    if (event.x >= 0 && event.x < width) {
                        isDraggingTimeline = true
                        draggingMoved = false
                        lastTouchX = event.x
                        lastTouchPositionMs = currentPositionMs
                        parent.requestDisallowInterceptTouchEvent(true)
                        lastEmittedDragMs = Long.MIN_VALUE
                        listener?.onDraggingStart()
                        return true
                    }
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    isPinching = true
                    isDraggingTimeline = false
                    cancelPendingLongPress()
                    listener?.onDraggingEnd()
                    lastTouchDistance = getTouchDistance(event)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                // 检查是否移动超过了长按判定距离
                if (pendingLongPressSegment != null && !isLongPressDetected) {
                    val dx = event.x - longPressInitialX
                    val dy = event.y - longPressInitialY
                    if (abs(dx) > longPressSlop || abs(dy) > longPressSlop) {
                        cancelPendingLongPress()
                        // 取消长按后，切换到拖动模式
                        isDraggingTimeline = true
                        lastTouchX = event.x
                        lastTouchPositionMs = currentPositionMs
                        parent.requestDisallowInterceptTouchEvent(true)
                        lastEmittedDragMs = Long.MIN_VALUE
                        listener?.onDraggingStart()
                    }
                }
                
                if (isDraggingTimeline) {
                    // 记录是否真的拖动过，用于区分“轻点定位”和“拖动滚动”
                    if (abs(event.x - lastTouchX) > 3f) {
                        draggingMoved = true
                    }
                    val deltaX = event.x - lastTouchX
                    var targetMs = (lastTouchPositionMs - deltaX / pixelsPerMs).toLong()
                        .coerceIn(0L, compositionDurationMs)
                    
                    targetMs = snapToSegmentBoundary(targetMs)
                    
                    currentPositionMs = targetMs.toFloat()

                    // 每次移动直接上报（官方 scrubbing 用法：移动中频繁 seekTo，
                    // 播放器内部合并过时 seek）；仅位置毫秒未变时跳过
                    if (targetMs != lastEmittedDragMs) {
                        lastEmittedDragMs = targetMs
                        listener?.onTimelineScroll(currentPositionMs)
                    }
                    invalidate()
                    return true
                }

                if (isPinching && event.pointerCount == 2) {
                    val currentDistance = getTouchDistance(event)
                    // 指距为 0/非有限（双指重合）时保持缩放并等待重锚，
                    // 避免 Infinity/NaN 污染 pixelsPerMs 使时间线报废
                    pixelsPerMs = scaledPixelsPerMs(
                        pixelsPerMs, lastTouchDistance, currentDistance,
                        minPixelsPerMs, maxPixelsPerMs
                    )
                    if (currentDistance.isFinite() && currentDistance > 0f) {
                        lastTouchDistance = currentDistance
                    }
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // pointerCount 含正在抬起的手指，须按剩余手指判定捏合是否结束
                // （旧写法 pointerCount < 2 永假，换档不触发、剩余手指变死指）
                val remaining = remainingPointerCountAfterUp(event.pointerCount)
                if (isPinching && remaining < 2) {
                    isPinching = false
                    lastTouchDistance = 0f
                    // 缩放跨档才重载缩略图（同档命中缓存不重解，跨档旧档保留缓存）
                    if (currentIntervalMs() != thumbnailLoader.currentTierIntervalMs) {
                        loadThumbnails()
                    }
                    if (remaining == 1) {
                        // 剩余手指无缝接续拖动：以当前播放头位置重锚，不跳位
                        val remainingIndex = (0 until event.pointerCount)
                            .firstOrNull { it != event.actionIndex } ?: 0
                        isDraggingTimeline = true
                        draggingMoved = true
                        lastTouchX = event.getX(remainingIndex)
                        lastTouchPositionMs = currentPositionMs
                        lastEmittedDragMs = currentPositionMs.toLong()
                        parent.requestDisallowInterceptTouchEvent(true)
                        listener?.onDraggingStart()
                    }
                    return true
                }
                if (isPinching) {
                    // 三指以上松开一指仍在捏合：指距基准作废，下个 MOVE 重锚
                    lastTouchDistance = 0f
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 先取走长按状态：轻点（未触发长按）也要能选中片段
                val clickedSegment = pendingLongPressSegment
                val wasLongPress = isLongPressDetected
                cancelPendingLongPress()
                isLongPressDetected = false

                if (!isDraggingTimeline && clickedSegment != null && !wasLongPress &&
                    event.action == MotionEvent.ACTION_UP
                ) {
                    // 轻点片段：定位到点击位置并回调选中
                    val tapMs = (currentPositionMs + (event.x - width / 2) / pixelsPerMs)
                        .coerceIn(0f, compositionDurationMs.toFloat())
                    currentPositionMs = tapMs
                    invalidate()
                    listener?.onTimelineScroll(tapMs)
                    listener?.onSegmentClick(clickedSegment)
                } else if (isDraggingTimeline) {
                    if (!draggingMoved) {
                        // 空白区域轻点：定位到点击位置
                        val tapMs = (currentPositionMs + (event.x - width / 2) / pixelsPerMs)
                            .coerceIn(0f, compositionDurationMs.toFloat())
                        currentPositionMs = tapMs
                        invalidate()
                        listener?.onTimelineScroll(tapMs)
                        listener?.onEmptyAreaClick(tapMs)
                    }
                    listener?.onDraggingEnd()
                }
                if (isPinching && currentIntervalMs() != thumbnailLoader.currentTierIntervalMs) {
                    loadThumbnails()
                }
                isDraggingTimeline = false
                isPinching = false
                lastTouchDistance = 0f
                draggingMoved = false
                parent.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
    
    private fun cancelPendingLongPress() {
        handler.removeCallbacks(longPressRunnable)
        pendingLongPressSegment = null
    }
    
    private fun snapToSegmentBoundary(positionMs: Long): Long {
        var best = positionMs
        val thresholdMs = (snapThresholdPx / pixelsPerMs).toLong().coerceAtLeast(1L)
        var bestDelta = thresholdMs + 1L
        for (i in segments.indices) {
            val compStart = segmentPrefix[i]
            val compEnd = segmentPrefix[i + 1]
            val dStart = abs(positionMs - compStart)
            if (dStart < bestDelta) {
                bestDelta = dStart
                best = compStart
            }
            val dEnd = abs(positionMs - compEnd)
            if (dEnd < bestDelta) {
                bestDelta = dEnd
                best = compEnd
            }
        }
        return best
    }

    private fun getTouchDistance(event: MotionEvent): Float {
        val x1 = event.getX(0)
        val y1 = event.getY(0)
        val x2 = event.getX(1)
        val y2 = event.getY(1)
        val dx = x2 - x1
        val dy = y2 - y1
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun findSegmentAtPosition(x: Float, y: Float): VideoSegment? {
        val viewWidth = width.toFloat()
        val playheadX = viewWidth / 2
        val scrollOffset = playheadX - currentPositionMs * pixelsPerMs

        val viewHeight = height.toFloat()
        val trackTop = 20f
        val trackBottom = viewHeight - 10f
        val segmentTop = trackTop + 5
        val segmentBottom = trackBottom - 20

        if (y < segmentTop || y > segmentBottom) {
            return null
        }

        // 与绘制一致：片段按顺序首尾相接，按合成坐标判断命中
        for (i in segments.indices) {
            val segment = segments[i]
            val compStart = compositionStartOf(i)
            val duration = segment.endTime - segment.startTime
            val segmentLeft = compStart * pixelsPerMs + scrollOffset
            val segmentRight = (compStart + duration) * pixelsPerMs + scrollOffset

            if (x >= segmentLeft && x <= segmentRight) {
                return segment
            }
        }
        return null
    }

    /**
     * 设置视频并加载缩略图。[initialPositionMs] 为恢复的合成位置、
     * [initialCenterSourceMs] 为其对应源时间：首轮可见区优先以此
     * 为中心（旧写法先把位置清零再加载，中心恒为 0，恢复到后段
     * 时首屏缩略图最后才解）。
     */
    fun setVideoUri(
        uri: Uri,
        durationMs: Long,
        initialPositionMs: Long = 0L,
        initialCenterSourceMs: Long = 0L
    ) {
        if (uri != videoUri) {
            thumbnailLoader.onVideoChanged()
        }
        videoUri = uri
        videoDurationMs = durationMs
        currentPositionMs = initialPositionMs.toFloat()
        lastDrawnPositionMs = Float.NaN
        loadThumbnails(initialCenterSourceMs)
        invalidate()
    }

    /** 恢复缩放（旋转后）：钳制到合法范围，跨档触发缩略图档位切换。 */
    fun setPixelsPerMs(value: Float) {
        if (!value.isFinite() || value <= 0f) return
        pixelsPerMs = value.coerceIn(minPixelsPerMs, maxPixelsPerMs)
        if (videoUri != null && currentIntervalMs() != thumbnailLoader.currentTierIntervalMs) {
            loadThumbnails()
        }
        invalidate()
    }

    /** 片段轨道像素高（与 onDraw 的 segmentTop/Bottom 同口径）。 */
    private fun segmentHeightPx(): Float = height - 55f

    /** 当前缩放档采样间隔（张数上限随目标盒/字节预算变化）。 */
    private fun currentIntervalMs(): Long = thumbnailLoader.currentIntervalMs(
        pixelsPerMs, videoDurationMs, segmentHeightPx(),
        resources.displayMetrics.density
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 布局后轨道高变化（首帧布局/旋转）使目标盒换档时，
        // 旧尺寸缩略图全部作废重解，保证整条时间线清晰度一致
        if (videoUri != null && thumbnailLoader.onTargetBoxChanged(
                segmentHeightPx(), resources.displayMetrics.density
            )
        ) {
            loadThumbnails()
        }
    }

    /** 以当前播放头（或指定源时间）为可见区中心加载缩略图。 */
    private fun loadThumbnails(
        centerSourceMs: Long = compositionToSourceMs(currentPositionMs.toLong())
    ) {
        val uri = videoUri ?: return
        val halfWindowMs = if (width > 0 && pixelsPerMs > 0f) {
            (width / 2f / pixelsPerMs).toLong()
        } else {
            5_000L
        }
        thumbnailLoader.load(
            uri = uri,
            videoDurationMs = videoDurationMs,
            pixelsPerMs = pixelsPerMs,
            segmentHeightPx = segmentHeightPx(),
            density = resources.displayMetrics.density,
            centerSourceMs = centerSourceMs,
            halfWindowMs = halfWindowMs
        )
    }

    /**
     * 播放中更新位置：位移不足 1px 不重绘（低缩放省主线程）；
     * 显式定位（拖动结束/步进/暂停等）传 force=true 立即重绘。
     */
    fun setCurrentPosition(positionMs: Long, forceRedraw: Boolean = false) {
        currentPositionMs = positionMs.toFloat()
        // 进入缓存淘汰后的无图远区时补解（判定在 ThumbnailLoader）
        if (segments.isNotEmpty()) {
            thumbnailLoader.maybeRefill(compositionToSourceMs(positionMs))
        }
        if (forceRedraw || lastDrawnPositionMs.isNaN() ||
            shouldRedrawForPosition(lastDrawnPositionMs, currentPositionMs, pixelsPerMs)
        ) {
            invalidate()
        }
    }

    fun setSegments(newSegments: List<VideoSegment>, selectedId: Long) {
        segments.clear()
        segments.addAll(newSegments)
        selectedSegmentId = selectedId
        recomputeSegmentCache()
        invalidate()
    }

    fun getSegments(): List<VideoSegment> = segments.toList()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        thumbnailLoader.attach()
        // detach 时已清缓存，重新 attach 后补加载
        if (videoUri != null && thumbnails.isEmpty()) {
            loadThumbnails()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        thumbnailLoader.detach()
        handler.removeCallbacks(longPressRunnable)
    }

}