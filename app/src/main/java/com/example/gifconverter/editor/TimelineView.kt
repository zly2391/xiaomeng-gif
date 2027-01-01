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

    private val density = resources.displayMetrics.density

    // 轨道几何（dp）：阶段5 把旧裸像素值直接当 dp，密度下放大约 3 倍
    // （刻度重叠/播放头圆点过大/边距内缩），此处按视觉等效重新定值：
    // 刻度区 18dp（10sp 标签+刻度线）、片段上下内缩 2/6dp、底边距 4dp
    private val trackTopPx = 18f * density
    private val trackBottomInsetPx = 4f * density
    private val segmentTopInsetPx = 2f * density
    private val segmentBottomInsetPx = 6f * density
    private val segmentCornerRadiusPx = 3f * density

    // 触摸状态机：手势状态/阈值/位置与缩放数学全在纯逻辑层，
    // 本 View 只做 MotionEvent 翻译、意图执行与绘制（阶段5）
    private val touchMachine = TimelineTouchStateMachine(
        longPressSlopPx = 10f * density,
        dragMovedThresholdPx = 3f * density
    )

    private val pixelsPerMs: Float get() = touchMachine.pixelsPerMs

    /** 当前时间线缩放（像素/毫秒），供 scrubbing 容差计算。 */
    val currentPixelsPerMs: Float get() = pixelsPerMs
    private val playheadWidth = 2f * density
    private val playheadHandleSize = 12f * density

    private val backgroundPaint = Paint().apply {
        color = 0xFF0D1728.toInt()
        style = Paint.Style.FILL
    }

    private val trackPaint = Paint().apply {
        color = 0xFF16263F.toInt()
        style = Paint.Style.FILL
    }

    private val playheadPaint = Paint().apply {
        color = 0xFFFF7A59.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val playheadHandlePaint = Paint().apply {
        color = 0xFFFF7A59.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val borderPaint = Paint().apply {
        color = 0xFF2C4568.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }

    private val timeTextPaint = Paint().apply {
        color = 0xFFFFFFFF.toInt()
        textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics
        )
        isAntiAlias = true
    }

    private val segmentPaint = Paint().apply {
        color = 0xFF2563EB.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val selectedSegmentPaint = Paint().apply {
        color = 0xFF7FB0FF.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val segmentBorderPaint = Paint().apply {
        color = 0xFF3D5A82.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        isAntiAlias = true
    }

    // 预分配RectF对象，避免在onDraw中重复创建（性能优化）
    private val segmentRectF = RectF()

    private val currentPositionMs: Float get() = touchMachine.currentPositionMs
    private val isDraggingTimeline: Boolean get() = touchMachine.isDragging
    private val draggingMoved: Boolean get() = touchMachine.draggingMoved
    private val playheadRect = RectF()

    private val segments = mutableListOf<VideoSegment>()
    private var selectedSegmentId: Long = -1
    
    // 长按计时仍在 View（Handler），到期通知状态机判定是否仍待定
    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        executeIntents(touchMachine.onLongPressFired())
    }

    // 缩略图加载/解码/缓存：独立 ThumbnailLoader，本 View 只持有引用绘制
    private val thumbnailLoader = ThumbnailLoader(context, handler) {
        cachedReferenceBitmap = null
        invalidate()
    }
    private val thumbnails: List<ThumbnailInfo> get() = thumbnailLoader.thumbnails

    private val selectedOverlayPaint = Paint().apply {
        color = 0x407FB0FF
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val thumbnailPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
    }

    // 拖动播放头时右下角浮层预览
    private val previewBubblePaint = Paint().apply {
        color = 0xE60D1728.toInt()
        isAntiAlias = true
    }
    private val previewBubbleBorderPaint = Paint().apply {
        color = 0xFF7FB0FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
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
        color = 0xFF22344F.toInt()
        strokeWidth = 1f * density
    }
    private val thumbnailSrcRect = android.graphics.Rect()
    private val thumbnailDstRect = RectF()
    // onDraw 零分配复用 holder（阶段5）：aspect-fill 源矩形/合成定位
    private val aspectFillHolder = AspectFillSrcRectHolder()
    private val segmentLookup = SegmentLookup()
    // 参考缩略图缓存：槽宽宽高比只依赖首张有效图，显示列表变化时失效，
    // 不再每片段每帧 firstOrNull 扫描（阶段5）
    private var cachedReferenceBitmap: Bitmap? = null
    
    // 吸附阈值用像素制：按当前缩放换算成毫秒，各缩放档手感一致
    private val snapThresholdPx = 24f * density

    init {
        touchMachine.snapper = { snapToSegmentBoundary(it) }
        // 自定义 View 无障碍最低版：可聚焦 + 状态描述（阶段5）
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        updateAccessibilityDescription(force = true)
    }

    private var lastAccessibilitySecond = Long.MIN_VALUE
    private var pendingClickAction: (() -> Unit)? = null

    /** 状态描述：当前位置/总时长/片段数；位置秒数变化才更新防播报刷屏。 */
    private fun updateAccessibilityDescription(force: Boolean = false) {
        val second = currentPositionMs.toLong() / 1000L
        if (!force && second == lastAccessibilitySecond) return
        lastAccessibilitySecond = second
        contentDescription = "时间线，当前 ${formatEditorTime(currentPositionMs.toLong())}，" +
            "共 ${formatEditorTime(compositionDurationMs)}，${segments.size} 个片段。" +
            "左右拖动定位，双指缩放，轻点片段选中"
    }

    /**
     * 无障碍激活（TalkBack 双击）：选中播放头所在片段（无片段则定位回调）；
     * 触摸轻点经 pendingClickAction 走同一入口，保证点击语义完整。
     */
    override fun performClick(): Boolean {
        super.performClick()
        val pending = pendingClickAction
        pendingClickAction = null
        if (pending != null) {
            pending()
            return true
        }
        val positionMs = currentPositionMs
        val segment = if (compositionToSegmentInto(
                segmentPrefix, positionMs.toLong(), segmentLookup
            )
        ) {
            segments.getOrNull(segmentLookup.index)
        } else {
            null
        }
        if (segment != null) {
            selectedSegmentId = segment.id
            invalidate()
            listener?.onSegmentClick(segment)
        } else {
            listener?.onEmptyAreaClick(positionMs)
        }
        updateAccessibilityDescription(force = true)
        return true
    }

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
        touchMachine.compositionDurationMs = compositionDurationMs
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()

        canvas.drawRect(0f, 0f, viewWidth, viewHeight, backgroundPaint)

        val trackTop = trackTopPx
        val trackBottom = viewHeight - trackBottomInsetPx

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
            val segmentTop = trackTop + segmentTopInsetPx
            val segmentBottom = trackBottom - segmentBottomInsetPx

            if (segmentRight > 0 && segmentLeft < viewWidth) {
                // 使用预分配的RectF对象，避免在绘制时分配内存
                segmentRectF.set(segmentLeft, segmentTop, segmentRight, segmentBottom)

                // 先画片段底色、再画缩略图，避免不透明填充盖住缩略图
                val paint = if (segment.id == selectedSegmentId) selectedSegmentPaint else segmentPaint
                canvas.drawRoundRect(segmentRectF, segmentCornerRadiusPx, segmentCornerRadiusPx, paint)
                if (pixelsPerMs >= THUMBNAIL_MIN_PIXELS_PER_MS) {
                    drawThumbnailsForSegment(
                        canvas, segment, segmentLeft, segmentRight,
                        segmentTop, segmentBottom, viewWidth
                    )
                }
                if (segment.id == selectedSegmentId) {
                    canvas.drawRoundRect(segmentRectF, segmentCornerRadiusPx, segmentCornerRadiusPx, selectedOverlayPaint)
                }
                canvas.drawRoundRect(segmentRectF, segmentCornerRadiusPx, segmentCornerRadiusPx, segmentBorderPaint)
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

        val density = density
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
        if (!compositionToSegmentInto(segmentPrefix, compositionMs, segmentLookup)) {
            return 0L
        }
        return segments[segmentLookup.index].startTime + segmentLookup.offsetMs
    }

    private fun drawThumbnailsForSegment(
        canvas: Canvas, segment: VideoSegment, left: Float, right: Float,
        top: Float, bottom: Float, viewWidth: Float
    ) {
        val segmentDuration = segment.endTime - segment.startTime
        // 胶片条式槽宽：轨道高 × 视频宽高比（钳制 40..120dp），
        // 竖屏每格接近完整画面，不再是 50px 细长条；无缩略图时回退 48dp。
        // 槽宽只定分格密度，每格时间仍按片段时长均分，映射不变。
        var referenceBitmap = cachedReferenceBitmap
        if (referenceBitmap == null || referenceBitmap.isRecycled) {
            referenceBitmap = thumbnails.firstOrNull { !it.bitmap.isRecycled }?.bitmap
            cachedReferenceBitmap = referenceBitmap
        }
        val bitmapAspect = if (referenceBitmap != null && referenceBitmap.height > 0) {
            referenceBitmap.width.toFloat() / referenceBitmap.height
        } else {
            0f
        }
        val targetSlotWidth = thumbnailSlotWidthPx(
            trackHeightPx = bottom - top,
            bitmapAspect = bitmapAspect,
            density = density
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
                aspectFillSourceRectInto(
                    bitmapWidth = thumbnail.bitmap.width,
                    bitmapHeight = thumbnail.bitmap.height,
                    slotWidth = thumbRight - thumbLeft,
                    slotHeight = bottom - top,
                    out = aspectFillHolder
                )
                if (aspectFillHolder.right <= aspectFillHolder.left ||
                    aspectFillHolder.bottom <= aspectFillHolder.top
                ) {
                    continue
                }
                thumbnailSrcRect.set(
                    aspectFillHolder.left, aspectFillHolder.top,
                    aspectFillHolder.right, aspectFillHolder.bottom
                )
                thumbnailDstRect.set(thumbLeft, top, thumbRight.coerceAtMost(right), bottom)
                canvas.drawBitmap(thumbnail.bitmap, thumbnailSrcRect, thumbnailDstRect, thumbnailPaint)
            }
        }
    }

    private fun drawTimeAxis(canvas: Canvas, scrollOffset: Float, totalWidth: Float, trackTop: Float, viewHeight: Float) {
        val startMs = (-scrollOffset / pixelsPerMs).toLong()
        val endMs = ((width - scrollOffset) / pixelsPerMs).toLong()

        // 标签间隔按实测文字宽自适应：间隔像素 >= 标签宽+最小间隙才选该档，
        // 缩放/时长/字号变化自动跳档，标签永不重叠（旧固定档在默认缩放下
        // 0.5s 间隔仅 50px、12sp 标签宽约 90px，挤成一团）
        val labelWidthPx = timeTextPaint.measureText(formatTime(compositionDurationMs))
        val stepMs = chooseTickStepMs(pixelsPerMs, labelWidthPx, 8f * density)
        val minorStepMs = stepMs / 5
        val showMinor = minorStepMs > 0 && minorStepMs * pixelsPerMs >= 6f * density

        var currentMs = ((startMs / minorStepMs) * minorStepMs) - minorStepMs
        if (currentMs < 0) currentMs = 0

        while (currentMs <= endMs && currentMs <= compositionDurationMs) {
            val x = currentMs * pixelsPerMs + scrollOffset
            if (x >= 0 && x <= width) {
                if (currentMs % stepMs == 0L) {
                    canvas.drawLine(x, trackTop - 5f * density, x, trackTop, borderPaint)
                    val timeStr = formatTime(currentMs)
                    // 标签以刻度为中心、基线在刻度线上方，10sp 字高约 10dp 不被裁
                    canvas.drawText(
                        timeStr, x - labelWidthPx / 2, trackTop - 7f * density, timeTextPaint
                    )
                } else if (showMinor) {
                    canvas.drawLine(x, trackTop - 3f * density, x, trackTop, minorTickPaint)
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
        val intents = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touchMachine.onDown(
                x = event.x,
                y = event.y,
                hitSegmentId = findSegmentAtPosition(event.x, event.y)?.id,
                withinWidth = event.x >= 0 && event.x < width
            )
            MotionEvent.ACTION_POINTER_DOWN -> touchMachine.onPointerDown(
                pointerCount = event.pointerCount,
                distancePx = if (event.pointerCount >= 2) getTouchDistance(event) else 0f
            )
            MotionEvent.ACTION_MOVE -> touchMachine.onMove(
                x = event.x,
                y = event.y,
                pointerCount = event.pointerCount,
                pinchDistancePx = if (event.pointerCount >= 2) getTouchDistance(event) else 0f
            )
            MotionEvent.ACTION_POINTER_UP -> {
                // pointerCount 含正在抬起的手指；剩余恰一指时传其 x 供接续重锚
                val remaining = remainingPointerCountAfterUp(event.pointerCount)
                val remainingX = if (remaining == 1) {
                    val remainingIndex = (0 until event.pointerCount)
                        .firstOrNull { it != event.actionIndex } ?: 0
                    event.getX(remainingIndex)
                } else {
                    null
                }
                touchMachine.onPointerUp(event.pointerCount, remainingX)
            }
            MotionEvent.ACTION_UP -> touchMachine.onUp(event.x, width.toFloat())
            MotionEvent.ACTION_CANCEL -> touchMachine.onCancel()
            else -> return super.onTouchEvent(event)
        }
        if (intents.isEmpty() &&
            touchMachine.state == TimelineTouchStateMachine.State.IDLE
        ) {
            return super.onTouchEvent(event)
        }
        executeIntents(intents)
        return true
    }

    /** 执行状态机意图：回调、长按计时、拦截开关、缩略图换档、重绘。 */
    private fun executeIntents(intents: List<TimelineTouchStateMachine.Intent>) {
        for (intent in intents) {
            when (intent) {
                TimelineTouchStateMachine.Intent.ScheduleLongPress ->
                    handler.postDelayed(
                        longPressRunnable,
                        TimelineTouchStateMachine.LONG_PRESS_TIMEOUT_MS
                    )
                TimelineTouchStateMachine.Intent.CancelLongPress ->
                    handler.removeCallbacks(longPressRunnable)
                is TimelineTouchStateMachine.Intent.LongPressSegment -> {
                    selectedSegmentId = intent.segmentId
                    segments.firstOrNull { it.id == intent.segmentId }?.let {
                        listener?.onSegmentClick(it)
                    }
                }
                TimelineTouchStateMachine.Intent.DragStart -> listener?.onDraggingStart()
                TimelineTouchStateMachine.Intent.DragEnd -> listener?.onDraggingEnd()
                is TimelineTouchStateMachine.Intent.ScrollTo ->
                    listener?.onTimelineScroll(intent.positionMs)
                is TimelineTouchStateMachine.Intent.SegmentTap -> {
                    pendingClickAction = {
                        segments.firstOrNull { it.id == intent.segmentId }?.let {
                            listener?.onSegmentClick(it)
                        }
                    }
                    performClick()
                }
                is TimelineTouchStateMachine.Intent.EmptyTap -> {
                    pendingClickAction = { listener?.onEmptyAreaClick(intent.positionMs) }
                    performClick()
                }
                TimelineTouchStateMachine.Intent.PinchEnded -> {
                    // 缩放跨档才重载缩略图（同档命中缓存不重解）
                    if (currentIntervalMs() != thumbnailLoader.currentTierIntervalMs) {
                        loadThumbnails()
                    }
                }
                is TimelineTouchStateMachine.Intent.DisallowIntercept ->
                    parent?.requestDisallowInterceptTouchEvent(intent.disallow)
                TimelineTouchStateMachine.Intent.Invalidate -> invalidate()
            }
        }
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
        val trackTop = trackTopPx
        val trackBottom = viewHeight - trackBottomInsetPx
        val segmentTop = trackTop + segmentTopInsetPx
        val segmentBottom = trackBottom - segmentBottomInsetPx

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
        touchMachine.setPositionMs(initialPositionMs.toFloat())
        touchMachine.compositionDurationMs = compositionDurationMs
        cachedReferenceBitmap = null
        updateAccessibilityDescription(force = true)
        lastDrawnPositionMs = Float.NaN
        loadThumbnails(initialCenterSourceMs)
        invalidate()
    }

    /** 恢复缩放（旋转后）：钳制到合法范围，跨档触发缩略图档位切换。 */
    fun setPixelsPerMs(value: Float) {
        if (!touchMachine.setPixelsPerMs(value)) return
        if (videoUri != null && currentIntervalMs() != thumbnailLoader.currentTierIntervalMs) {
            loadThumbnails()
        }
        invalidate()
    }

    /** 片段轨道像素高（与 onDraw 的 segmentTop/Bottom 同口径）。 */
    private fun segmentHeightPx(): Float =
        height - (trackTopPx + segmentTopInsetPx + segmentBottomInsetPx + trackBottomInsetPx)

    /** 当前缩放档采样间隔（张数上限随目标盒/字节预算变化）。 */
    private fun currentIntervalMs(): Long = thumbnailLoader.currentIntervalMs(
        pixelsPerMs, videoDurationMs, segmentHeightPx(),
        density
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 布局后轨道高变化（首帧布局/旋转）使目标盒换档时，
        // 旧尺寸缩略图全部作废重解，保证整条时间线清晰度一致
        if (videoUri != null && thumbnailLoader.onTargetBoxChanged(
                segmentHeightPx(), density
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
            density = density,
            centerSourceMs = centerSourceMs,
            halfWindowMs = halfWindowMs
        )
    }

    /**
     * 播放中更新位置：位移不足 1px 不重绘（低缩放省主线程）；
     * 显式定位（拖动结束/步进/暂停等）传 force=true 立即重绘。
     */
    fun setCurrentPosition(positionMs: Long, forceRedraw: Boolean = false) {
        touchMachine.setPositionMs(positionMs.toFloat())
        updateAccessibilityDescription()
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
        updateAccessibilityDescription(force = true)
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
        touchMachine.reset()
    }

}