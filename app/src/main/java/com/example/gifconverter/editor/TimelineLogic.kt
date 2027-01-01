package com.example.gifconverter.editor

import java.util.Locale
import kotlin.math.abs

/**
 * 时间线纯逻辑：片段前缀和、缩略图档位/排序/缓存、播放列表 diff、
 * 刷新节流判定、刻度标签格式化。无 Android 依赖，可 JVM 单测。
 */

/** 片段在源视频中的区间（毫秒），播放列表 diff 的比较单位。 */
data class SegmentSpan(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

/** 前缀和：result[i] 为前 i 个片段的总时长，result[size] 为合成总时长。 */
fun segmentPrefixSums(spans: List<SegmentSpan>): LongArray {
    val result = LongArray(spans.size + 1)
    for (i in spans.indices) {
        result[i + 1] = result[i] + spans[i].durationMs
    }
    return result
}

/**
 * 合成时间 → (片段下标, 片段内偏移)。prefixSums 来自 [segmentPrefixSums]。
 * 位置恰在片段边界时归入后一片段（与 seek 语义一致）；末尾归入最后片段末端。
 * 无片段返回 null。
 */
fun compositionToSegment(prefixSums: LongArray, compositionMs: Long): Pair<Int, Long>? {
    val out = SegmentLookup()
    return if (compositionToSegmentInto(prefixSums, compositionMs, out)) {
        out.index to out.offsetMs
    } else {
        null
    }
}

/** [compositionToSegmentInto] 的复用 holder，避免 onDraw 每帧分配 Pair。 */
class SegmentLookup(var index: Int = 0, var offsetMs: Long = 0L)

/**
 * [compositionToSegment] 的零分配版：结果写入 [out] 复用 holder，
 * 无片段返回 false（out 内容无意义）。
 */
fun compositionToSegmentInto(
    prefixSums: LongArray,
    compositionMs: Long,
    out: SegmentLookup
): Boolean {
    val count = prefixSums.size - 1
    if (count <= 0) return false
    val total = prefixSums[count]
    val clamped = compositionMs.coerceIn(0L, total)
    // 二分找最后一个 prefixSums[i] <= clamped 的 i（i 为片段下标）
    var lo = 0
    var hi = count - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (prefixSums[mid] <= clamped) lo = mid else hi = mid - 1
    }
    out.index = lo
    out.offsetMs = (clamped - prefixSums[lo])
        .coerceAtMost(prefixSums[lo + 1] - prefixSums[lo])
    return true
}

/** 默认缩放（像素/毫秒）：打开编辑页的初始值，缩略图在此档可见。 */
const val DEFAULT_PIXELS_PER_MS = 0.1f

/** 缩略图绘制的最低缩放：默认档恰好可见（>=），再缩小才隐藏。 */
const val THUMBNAIL_MIN_PIXELS_PER_MS = 0.1f

/** 单档缩略图数量上限（超长视频降低采样密度）。 */
const val MAX_THUMBNAIL_COUNT = 400L

/**
 * 缩略图缓存字节预算：高清缩略图每张约 180x320x4≈230KB，
 * 旧的 800 张条目上限会涨到 180MB 级。32MiB 在旗舰机上约占
 * 编辑页可用内存的零头，低端机也不至于触发回收；按 320 盒
 * 竖屏图估算可容纳约 140 张，覆盖数分钟视频的默认档采样。
 */
const val THUMBNAIL_CACHE_BUDGET_BYTES = 32L * 1024 * 1024

/**
 * 缩略图解码目标盒边长（像素）：按片段轨道实际像素高向上取档，
 * 保证解码长边覆盖槽位显示高、每格 1:1 显示不放大
 * （旧固定 64 盒在胶片条槽位约 180x320 下放大 5 倍，明显糊）。
 * 轨道高未知（首帧布局前为 0）时按 112dp 估算段高兜底；
 * 档位取整避免旋转/微调布局时频繁换盒重解码。
 */
fun thumbnailTargetBoxPx(segmentHeightPx: Float, density: Float): Int {
    val safeDensity = if (density > 0f && density.isFinite()) density else 1f
    val needed = if (segmentHeightPx > 0f && segmentHeightPx.isFinite()) {
        segmentHeightPx
    } else {
        112f * safeDensity
    }
    val tiers = intArrayOf(192, 256, 320, 384, 448, 512)
    return tiers.firstOrNull { it >= needed } ?: tiers.last()
}

/**
 * 某目标盒下单档采样张数上限：按字节预算反推。
 * 单张字节按盒面积 60% 估算（9:16/16:9 图 fit 进方盒后
 * 实际面积约为盒的 56%，方形源为 100%，由缓存字节淘汰兜底）；
 * 结果钳制在 [24, MAX_THUMBNAIL_COUNT]，长视频据此放大采样间隔。
 */
fun thumbnailMaxCount(
    targetBoxPx: Int,
    byteBudget: Long = THUMBNAIL_CACHE_BUDGET_BYTES
): Long {
    if (targetBoxPx <= 0 || byteBudget <= 0L) return MAX_THUMBNAIL_COUNT
    val estimatedBytesPerThumb =
        (targetBoxPx.toLong() * targetBoxPx * 4L * 3L / 5L).coerceAtLeast(1L)
    return (byteBudget / estimatedBytesPerThumb)
        .coerceIn(24L, MAX_THUMBNAIL_COUNT)
}

/**
 * 缩略图采样间隔（毫秒），同时作为缓存档位键：
 * 高缩放 1s、默认档 2s、低缩放 5s；超长视频按张数上限放大间隔
 * （上限由目标盒与字节预算决定，见 [thumbnailMaxCount]）。
 * 档位边界与绘制可见阈值对齐（默认 0.1 落入 2s 档）。
 */
fun thumbnailIntervalMs(
    pixelsPerMs: Float,
    videoDurationMs: Long,
    maxCount: Long = MAX_THUMBNAIL_COUNT
): Long {
    var interval = when {
        pixelsPerMs > 0.2f -> 1000L
        pixelsPerMs >= THUMBNAIL_MIN_PIXELS_PER_MS -> 2000L
        else -> 5000L
    }
    val cap = maxCount.coerceAtLeast(1L)
    if (videoDurationMs > 0 && videoDurationMs / interval > cap) {
        // 向上取整：采样张数（含 0 时刻）不超过上限，字节预算不被突破
        interval = ((videoDurationMs + cap - 1) / cap).coerceAtLeast(1000L)
    }
    return interval
}

/** 某档位下全部采样时刻（升序，含 0，不含时长末端）。 */
fun thumbnailSampleTimes(videoDurationMs: Long, intervalMs: Long): List<Long> {
    if (videoDurationMs <= 0L || intervalMs <= 0L) return emptyList()
    val result = ArrayList<Long>()
    var timeMs = 0L
    while (timeMs < videoDurationMs) {
        result.add(timeMs)
        timeMs += intervalMs
    }
    return result
}

/**
 * 可见区优先排序：距可见区间 [visibleStartMs, visibleEndMs] 越近越先解码，
 * 区间内距离为 0 并按时间升序，其余按距离、再按时间升序（稳定确定）。
 */
fun visibleFirstOrder(
    timesMs: List<Long>,
    visibleStartMs: Long,
    visibleEndMs: Long
): List<Long> {
    val start = minOf(visibleStartMs, visibleEndMs)
    val end = maxOf(visibleStartMs, visibleEndMs)
    fun distance(t: Long): Long = when {
        t < start -> start - t
        t > end -> t - end
        else -> 0L
    }
    return timesMs.sortedWith(compareBy({ distance(it) }, { it }))
}

/**
 * 缩略图分档缓存（泛型，Bitmap 所有权由调用方经 [onEvict] 回收）。
 *
 * - 键为档位间隔，档内按采样时刻存值；同档命中不重解码；
 * - 总条目（[maxTotalEntries]）与总字节（[maxTotalBytes]，经 [sizeOf]
 *   计量）双有界，超限时整档淘汰最久未用的非当前档；只剩当前档
 *   仍超字节预算时从档尾（最晚入缓存、离可见区最远）逐张淘汰，
 *   至少保留 1 张；
 * - [put] 同键覆盖时旧值经 [onEvict] 交还调用方回收；
 * - [clear] 全部交还回收（换视频/detach）。
 *
 * 非线程安全：仅主线程访问（解码在 IO、发布回主线程入缓存）。
 */
class ThumbnailTierCache<T>(
    private val maxTotalEntries: Int,
    private val maxTotalBytes: Long = Long.MAX_VALUE,
    private val sizeOf: (T) -> Long = { 1L },
    private val onEvict: (T) -> Unit
) {
    // accessOrder=true：get/put 刷新档位 LRU 顺序
    private val tiers = LinkedHashMap<Long, LinkedHashMap<Long, T>>(4, 0.75f, true)
    private var currentTier: Long = Long.MIN_VALUE

    val totalEntries: Int get() = tiers.values.sumOf { it.size }
    val tierCount: Int get() = tiers.size
    val totalBytes: Long
        get() = tiers.values.sumOf { tier -> tier.values.sumOf { sizeOf(it) } }

    /** 标记当前使用档（淘汰时保护该档），并刷新其 LRU 顺序。 */
    fun touchTier(tierIntervalMs: Long) {
        currentTier = tierIntervalMs
        tiers[tierIntervalMs] // accessOrder 下 get 刷新顺序
    }

    fun get(tierIntervalMs: Long, timeMs: Long): T? = tiers[tierIntervalMs]?.get(timeMs)

    fun contains(tierIntervalMs: Long, timeMs: Long): Boolean =
        tiers[tierIntervalMs]?.containsKey(timeMs) == true

    /** 某档全部条目（时刻升序），供增量发布时重建显示列表。 */
    fun entries(tierIntervalMs: Long): List<Pair<Long, T>> =
        tiers[tierIntervalMs]?.entries
            ?.map { it.key to it.value }
            ?.sortedBy { it.first }
            ?: emptyList()

    fun put(tierIntervalMs: Long, timeMs: Long, value: T) {
        val tier = tiers.getOrPut(tierIntervalMs) { LinkedHashMap() }
        val replaced = tier.put(timeMs, value)
        if (replaced != null && replaced !== value) onEvict(replaced)
        trimToBound()
    }

    fun clear() {
        for (tier in tiers.values) {
            for (value in tier.values) onEvict(value)
        }
        tiers.clear()
        currentTier = Long.MIN_VALUE
    }

    private fun trimToBound() {
        while (totalEntries > maxTotalEntries || totalBytes > maxTotalBytes) {
            // 先整档淘汰最久未用的非当前档
            val victimKey = tiers.keys.firstOrNull { it != currentTier }
            if (victimKey != null) {
                val victim = tiers.remove(victimKey) ?: return
                for (value in victim.values) onEvict(value)
                continue
            }
            // 只剩当前档仍超限：从档尾逐张淘汰。入缓存顺序为
            // 可见区优先，档尾离当前可见区最远；至少保留 1 张，
            // 避免单张超预算时把刚解的图也回收掉。
            val tier = tiers[currentTier] ?: return
            if (tier.size <= 1) return
            val tailKey = tier.keys.last()
            val evicted = tier.remove(tailKey) ?: return
            onEvict(evicted)
        }
    }
}

/** 播放列表增量操作（对应 Media3 Player 的 add/remove/replace）。 */
sealed class PlaylistOp {
    object None : PlaylistOp()
    data class Add(val index: Int, val spans: List<SegmentSpan>) : PlaylistOp()
    data class Remove(val fromIndex: Int, val toIndex: Int) : PlaylistOp()
    data class Replace(
        val fromIndex: Int,
        val toIndex: Int,
        val spans: List<SegmentSpan>
    ) : PlaylistOp()

    /** 无法增量等价（旧列表为空等），调用方整表重建。 */
    object FullRebuild : PlaylistOp()
}

/**
 * 最小单区间 diff：公共前缀/后缀不动，中间段按增/删/替换处理。
 * 覆盖分割（1→2 Replace）、删除（Remove）、撤销分割（2→1 Replace）、
 * 撤销删除（Add）、裁剪区间变化（Replace）等全部片段操作。
 */
fun computePlaylistDiff(old: List<SegmentSpan>, new: List<SegmentSpan>): PlaylistOp {
    if (old == new) return PlaylistOp.None
    if (old.isEmpty() || new.isEmpty()) return PlaylistOp.FullRebuild

    var prefix = 0
    val maxPrefix = minOf(old.size, new.size)
    while (prefix < maxPrefix && old[prefix] == new[prefix]) prefix++

    var suffix = 0
    val maxSuffix = minOf(old.size - prefix, new.size - prefix)
    while (suffix < maxSuffix &&
        old[old.size - 1 - suffix] == new[new.size - 1 - suffix]
    ) {
        suffix++
    }

    val oldMidEnd = old.size - suffix
    val newMid = new.subList(prefix, new.size - suffix)
    return when {
        prefix == oldMidEnd && newMid.isNotEmpty() ->
            PlaylistOp.Add(prefix, newMid.toList())
        newMid.isEmpty() && prefix < oldMidEnd ->
            PlaylistOp.Remove(prefix, oldMidEnd)
        else ->
            PlaylistOp.Replace(prefix, oldMidEnd, newMid.toList())
    }
}

/**
 * 播放中重绘节流：播放头位移不足 1px 不重绘。
 * 高缩放下每帧位移大、恒重绘（平滑不倒退）；低缩放省主线程。
 */
fun shouldRedrawForPosition(
    lastDrawnPositionMs: Float,
    newPositionMs: Float,
    pixelsPerMs: Float
): Boolean {
    if (pixelsPerMs <= 0f) return true
    return abs(newPositionMs - lastDrawnPositionMs) * pixelsPerMs >= 1f
}

/** 文本刷新节流（注入时钟可测）：force 立即刷新并重置计时。 */
class RefreshThrottle(private val intervalMs: Long) {
    private var lastRefreshMs: Long = Long.MIN_VALUE

    fun shouldRefresh(nowMs: Long, force: Boolean): Boolean {
        if (force || lastRefreshMs == Long.MIN_VALUE ||
            nowMs - lastRefreshMs >= intervalMs
        ) {
            lastRefreshMs = nowMs
            return true
        }
        return false
    }
}

/**
 * 刻度标签间隔档位选择（纯函数）：从候选档里取第一个使
 * 间隔像素 >= 标签实测宽 + 最小间隙 的档位，标签永不重叠；
 * 缩放越小（pixelsPerMs 越低）自动跳大档。入参非法时回退最大档。
 */
fun chooseTickStepMs(pixelsPerMs: Float, labelWidthPx: Float, minGapPx: Float): Long {
    val steps = longArrayOf(
        100L, 200L, 500L, 1_000L, 2_000L, 5_000L, 10_000L, 15_000L,
        30_000L, 60_000L, 120_000L, 300_000L, 600_000L, 1_800_000L, 3_600_000L
    )
    if (!pixelsPerMs.isFinite() || pixelsPerMs <= 0f) return steps.last()
    val needPx = labelWidthPx.coerceAtLeast(0f) + minGapPx.coerceAtLeast(0f)
    return steps.firstOrNull { it * pixelsPerMs >= needPx } ?: steps.last()
}

/**
 * 时间线刻度标签：<1 分钟 "SS.d"，<1 小时 "MM:SS.d"，
 * >=1 小时 "H:MM:SS.d"（与编辑页时间显示同一小时口径，
 * 长视频后段不再出现 75:00 这类分钟溢出或小时回绕）。
 */
fun formatTimelineLabel(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val millis = (safeMs % 1000) / 100
    return when {
        hours > 0 -> String.format(
            Locale.US, "%d:%02d:%02d.%01d", hours, minutes, seconds, millis
        )
        minutes > 0 -> String.format(
            Locale.US, "%02d:%02d.%01d", minutes, seconds, millis
        )
        else -> String.format(Locale.US, "%02d.%01d", seconds, millis)
    }
}

/**
 * 编辑页当前/总时长显示：<1 小时 "MM:SS.cc"，>=1 小时 "H:MM:SS.cc"。
 * 旧写法分钟取 (totalSeconds % 3600) / 60，超过 1 小时整段回绕
 * （1:00:00 显示为 00:00.00），与刻度标签口径不一致。
 */
fun formatEditorTime(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val centis = (safeMs % 1000) / 10
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d.%02d", hours, minutes, seconds, centis)
    } else {
        String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, centis)
    }
}

/**
 * 播放头钳制到 [0, 合成总时长-1]：恰等于总时长 seek 会触发
 * STATE_ENDED 回绕到开头；总时长为 0 时归零，避免空区间崩溃。
 */
fun clampPlayheadMs(positionMs: Long, compositionDurationMs: Long): Long =
    if (compositionDurationMs <= 0L) {
        0L
    } else {
        positionMs.coerceIn(0L, compositionDurationMs - 1L)
    }

/** aspect-fill 源裁剪矩形（像素，右/下为开区间，与 android.graphics.Rect 一致）。 */
data class AspectFillSrcRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * aspect-fill 中心裁剪：把 Bitmap 填满槽位且不变形时应取的源矩形。
 * Bitmap 宽高比大于槽位时居中裁左右，否则居中裁上下；
 * 同宽高比返回整幅。Bitmap 尺寸非法返回空矩形（调用方跳过绘制），
 * 槽位尺寸非法返回整幅（不裁剪兜底）。
 */
fun aspectFillSourceRect(
    bitmapWidth: Int,
    bitmapHeight: Int,
    slotWidth: Float,
    slotHeight: Float
): AspectFillSrcRect {
    val out = AspectFillSrcRectHolder()
    aspectFillSourceRectInto(bitmapWidth, bitmapHeight, slotWidth, slotHeight, out)
    return AspectFillSrcRect(out.left, out.top, out.right, out.bottom)
}

/** [aspectFillSourceRectInto] 的复用 holder，避免 onDraw 每槽分配矩形对象。 */
class AspectFillSrcRectHolder(
    var left: Int = 0,
    var top: Int = 0,
    var right: Int = 0,
    var bottom: Int = 0
) {
    fun set(l: Int, t: Int, r: Int, b: Int) {
        left = l
        top = t
        right = r
        bottom = b
    }
}

/** [aspectFillSourceRect] 的零分配版：结果写入 [out] 复用 holder。 */
fun aspectFillSourceRectInto(
    bitmapWidth: Int,
    bitmapHeight: Int,
    slotWidth: Float,
    slotHeight: Float,
    out: AspectFillSrcRectHolder
) {
    if (bitmapWidth <= 0 || bitmapHeight <= 0) {
        out.set(0, 0, 0, 0)
        return
    }
    if (slotWidth <= 0f || slotHeight <= 0f ||
        !slotWidth.isFinite() || !slotHeight.isFinite()
    ) {
        out.set(0, 0, bitmapWidth, bitmapHeight)
        return
    }
    val bitmapAspect = bitmapWidth.toFloat() / bitmapHeight
    val slotAspect = slotWidth / slotHeight
    if (bitmapAspect > slotAspect) {
        // 图更宽：保留全高，居中裁左右
        val cropWidth = (bitmapHeight * slotAspect).toInt().coerceIn(1, bitmapWidth)
        val left = (bitmapWidth - cropWidth) / 2
        out.set(left, 0, left + cropWidth, bitmapHeight)
    } else {
        // 图更高（含同宽高比）：保留全宽，居中裁上下
        val cropHeight = (bitmapWidth / slotAspect).toInt().coerceIn(1, bitmapHeight)
        val top = (bitmapHeight - cropHeight) / 2
        out.set(0, top, bitmapWidth, top + cropHeight)
    }
}

/**
 * 胶片条式槽宽（像素）：按轨道高 × 视频宽高比取宽，使每格接近完整画面，
 * 再钳制在 [40dp, 120dp]——竖屏不至过窄、横屏不至一格占满屏。
 * 宽高比/轨道高非法时回退 48dp。槽宽只决定分格密度，
 * 每格时间仍按片段时长均分，时间对应关系不变。
 */
fun thumbnailSlotWidthPx(
    trackHeightPx: Float,
    bitmapAspect: Float,
    density: Float
): Float {
    val safeDensity = if (density > 0f && density.isFinite()) density else 1f
    if (trackHeightPx <= 0f || !trackHeightPx.isFinite() ||
        bitmapAspect <= 0f || !bitmapAspect.isFinite()
    ) {
        return 48f * safeDensity
    }
    return (trackHeightPx * bitmapAspect)
        .coerceIn(40f * safeDensity, 120f * safeDensity)
}

/**
 * 低版本回退解码的目标尺寸：在 targetPx×targetPx 盒内保宽高比 fit
 * （与 API 27+ getScaledFrameAtTime 语义一致）。旧写法固定宽 64、
 * 高钳制 28..60，竖屏图高被钳到 60 后 Bitmap 本身即变形。
 * 源尺寸非法返回 targetPx×targetPx 兜底。
 */
fun scaledThumbnailSize(
    sourceWidth: Int,
    sourceHeight: Int,
    targetPx: Int
): Pair<Int, Int> {
    val target = targetPx.coerceAtLeast(1)
    if (sourceWidth <= 0 || sourceHeight <= 0) return target to target
    val scale = minOf(
        target.toFloat() / sourceWidth,
        target.toFloat() / sourceHeight
    )
    val width = (sourceWidth * scale).toInt().coerceIn(1, target)
    val height = (sourceHeight * scale).toInt().coerceIn(1, target)
    return width to height
}

/** ACTION_POINTER_UP 后仍留在屏幕上的手指数量（事件的 pointerCount 含抬起手指）。 */
fun remainingPointerCountAfterUp(pointerCount: Int): Int =
    (pointerCount - 1).coerceAtLeast(0)

/**
 * 捏合缩放后的 pixelsPerMs：指距为 0/非有限（双指重合、异常事件）时
 * 保持当前缩放，绝不让 Infinity/NaN 污染时间线缩放状态。
 */
fun scaledPixelsPerMs(
    currentPixelsPerMs: Float,
    lastDistancePx: Float,
    currentDistancePx: Float,
    minPixelsPerMs: Float,
    maxPixelsPerMs: Float
): Float {
    val min = if (minPixelsPerMs.isFinite() && minPixelsPerMs > 0f) {
        minPixelsPerMs
    } else {
        DEFAULT_PIXELS_PER_MS
    }
    val max = if (maxPixelsPerMs.isFinite() && maxPixelsPerMs >= min) {
        maxPixelsPerMs
    } else {
        min
    }
    if (!currentPixelsPerMs.isFinite() || currentPixelsPerMs <= 0f) {
        // 当前缩放已被污染：回退默认档，不在未知基准上继续缩放
        return DEFAULT_PIXELS_PER_MS.coerceIn(min, max)
    }
    val current = currentPixelsPerMs.coerceIn(min, max)
    if (!lastDistancePx.isFinite() || !currentDistancePx.isFinite() ||
        lastDistancePx <= 0f || currentDistancePx <= 0f
    ) {
        return current
    }
    val scaled = current * (currentDistancePx / lastDistancePx)
    return if (scaled.isFinite()) scaled.coerceIn(min, max) else current
}

/**
 * 帧表采样步长：预计帧数超过上限时每 stride 帧保留一帧，
 * 使固定大小的帧表覆盖完整视频时长，而不是只覆盖前段后截断。
 */
fun frameSampleStride(expectedFrameCount: Long, maxSamples: Int): Int {
    if (expectedFrameCount <= 0L || maxSamples <= 0) return 1
    if (expectedFrameCount <= maxSamples) return 1
    return ((expectedFrameCount + maxSamples - 1) / maxSamples)
        .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

private fun nearestFrameIndexIn(frames: LongArray, sourceMs: Long): Int {
    val found = frames.binarySearch(sourceMs)
    if (found >= 0) return found
    val insert = -found - 1
    if (insert <= 0) return 0
    if (insert >= frames.size) return frames.lastIndex
    return if (sourceMs - frames[insert - 1] <= frames[insert] - sourceMs) {
        insert - 1
    } else {
        insert
    }
}

/**
 * 源时间吸附到帧边界：帧表覆盖范围内用真实帧时间戳；
 * 表外（长视频后段/表前）以最近表端帧为锚按平均帧时长外推，
 * 不再把位置拉回截断点。frames 须升序。
 */
fun snapSourceToFrameMs(
    frames: LongArray,
    sourceMs: Long,
    frameDurationMs: Long
): Long {
    val duration = frameDurationMs.coerceAtLeast(1L)
    if (frames.isEmpty()) {
        val half = duration / 2
        return ((sourceMs.coerceAtLeast(0L) + half) / duration) * duration
    }
    val first = frames.first()
    val last = frames.last()
    return when {
        sourceMs < first -> {
            val steps = (first - sourceMs + duration / 2) / duration
            (first - steps * duration).coerceAtLeast(0L)
        }
        sourceMs > last -> {
            val steps = (sourceMs - last + duration / 2) / duration
            last + steps * duration
        }
        else -> frames[nearestFrameIndexIn(frames, sourceMs)]
    }
}

/**
 * 源时间单帧步进：表内走真实帧时间戳；跨出表端或表外时
 * 以表端帧为锚按平均帧时长步进，长视频后段可继续前进/后退。
 * direction 为 0 返回吸附后的当前位置。
 */
fun stepSourceFrameMs(
    frames: LongArray,
    sourceMs: Long,
    direction: Int,
    frameDurationMs: Long
): Long {
    val duration = frameDurationMs.coerceAtLeast(1L)
    val dir = when {
        direction > 0 -> 1
        direction < 0 -> -1
        else -> return snapSourceToFrameMs(frames, sourceMs, duration)
    }
    if (frames.isEmpty()) {
        return (snapSourceToFrameMs(frames, sourceMs, duration) + dir * duration)
            .coerceAtLeast(0L)
    }
    val first = frames.first()
    val last = frames.last()
    if (sourceMs > last || (dir > 0 && sourceMs >= last)) {
        val snapped = snapSourceToFrameMs(frames, sourceMs, duration)
        // 吸附后仍在表尾且向前：直接外推一帧，不停在截断点；
        // 向后且吸附回表尾：先落回表尾帧本身，不跳过它
        if (dir < 0 && snapped <= last) return last
        val base = if (dir > 0 && snapped <= last) last else snapped
        return (base + dir * duration).coerceAtLeast(0L)
    }
    if (sourceMs < first || (dir < 0 && sourceMs <= first)) {
        val snapped = snapSourceToFrameMs(frames, sourceMs, duration)
        if (dir > 0 && snapped >= first) return first
        val base = if (dir < 0 && snapped >= first) first else snapped
        return (base + dir * duration).coerceAtLeast(0L)
    }
    val index = nearestFrameIndexIn(frames, sourceMs)
    // 当前位置不在帧边界上时，先落到方向侧的相邻帧
    val current = frames[index]
    val targetIndex = when {
        current == sourceMs -> index + dir
        dir > 0 && current < sourceMs -> index + 1
        dir < 0 && current > sourceMs -> index - 1
        else -> index
    }
    return when {
        targetIndex in frames.indices -> frames[targetIndex]
        targetIndex > frames.lastIndex -> last + duration
        else -> (first - duration).coerceAtLeast(0L)
    }
}

/**
 * 片段表变更（删除/撤销/重做）后播放头位置重映射：
 * 先把旧合成位置换算为源时间，再在新片段表中定位同一源画面，
 * 删掉播放头之前的片段时合成位置随之平移、画面不跳。
 * 源画面已被删除时落到其后第一个保留片段的起点；
 * 其后无保留片段时落到新合成末尾（调用方再钳制）。
 */
fun remapCompositionPosition(
    oldSpans: List<SegmentSpan>,
    newSpans: List<SegmentSpan>,
    oldCompositionMs: Long
): Long {
    if (oldSpans.isEmpty() || newSpans.isEmpty()) return 0L
    val oldPrefix = segmentPrefixSums(oldSpans)
    val (oldIndex, oldOffset) = compositionToSegment(oldPrefix, oldCompositionMs)
        ?: return 0L
    val sourceMs = oldSpans[oldIndex].startMs + oldOffset

    var acc = 0L
    for (span in newSpans) {
        val length = span.durationMs
        if (sourceMs >= span.startMs && sourceMs < span.endMs) {
            return acc + (sourceMs - span.startMs)
        }
        if (sourceMs < span.startMs) {
            // 源画面落在被删区间：跳到下一个保留片段起点
            return acc
        }
        acc += length
    }
    return acc
}

/**
 * 缩略图补解判定（缓存淘汰后远区不补解的修复）：最近一张图距
 * 可见区中心超过一个采样间隔（或完全无图）、且当前无加载任务、
 * 且中心已离开上次补解尝试点超过一个间隔时才补解。
 * 最后一项防止解码恒失败的区域在播放中被反复触发。
 */
fun shouldRefillThumbnails(
    nearestDistanceMs: Long?,
    intervalMs: Long,
    jobActive: Boolean,
    centerMs: Long,
    lastAttemptCenterMs: Long
): Boolean {
    if (intervalMs <= 0L || jobActive) return false
    if (nearestDistanceMs != null && nearestDistanceMs <= intervalMs) return false
    if (lastAttemptCenterMs != Long.MIN_VALUE &&
        abs(centerMs - lastAttemptCenterMs) <= intervalMs
    ) {
        return false
    }
    return true
}
