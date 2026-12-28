package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 时间线纯逻辑单测：前缀和/缩略图档位与缓存/播放列表 diff/节流。 */
class TimelineLogicTest {

    private fun span(start: Long, end: Long) = SegmentSpan(start, end)

    // ---------- 前缀和 / 合成定位 ----------

    @Test
    fun prefixSumsAccumulate() {
        val prefix = segmentPrefixSums(listOf(span(0, 3000), span(5000, 9000), span(2000, 2500)))
        assertEquals(listOf(0L, 3000L, 7000L, 7500L), prefix.toList())
    }

    @Test
    fun compositionToSegmentBoundaries() {
        val prefix = segmentPrefixSums(listOf(span(0, 3000), span(5000, 9000)))
        assertEquals(0 to 0L, compositionToSegment(prefix, 0))
        assertEquals(0 to 2999L, compositionToSegment(prefix, 2999))
        // 边界归入后一片段
        assertEquals(1 to 0L, compositionToSegment(prefix, 3000))
        assertEquals(1 to 4000L, compositionToSegment(prefix, 7000))
        // 越界钳制
        assertEquals(0 to 0L, compositionToSegment(prefix, -100))
        assertEquals(1 to 4000L, compositionToSegment(prefix, 99999))
        assertNull(compositionToSegment(segmentPrefixSums(emptyList()), 0))
    }

    // ---------- 缩略图档位 ----------

    @Test
    fun thumbnailIntervalTiersAlignWithDefaultZoom() {
        // 默认缩放 0.1 落入 2s 档且绘制可见（差一档修复）
        assertEquals(2000L, thumbnailIntervalMs(DEFAULT_PIXELS_PER_MS, 60_000))
        assertTrue(DEFAULT_PIXELS_PER_MS >= THUMBNAIL_MIN_PIXELS_PER_MS)
        assertEquals(1000L, thumbnailIntervalMs(0.21f, 60_000))
        assertEquals(2000L, thumbnailIntervalMs(0.2f, 60_000))
        assertEquals(5000L, thumbnailIntervalMs(0.099f, 60_000))
        assertEquals(5000L, thumbnailIntervalMs(0.005f, 60_000))
    }

    @Test
    fun thumbnailIntervalCapsCountForLongVideo() {
        // 2 小时视频：2s 档本应 3600 张，按 400 封顶放大间隔
        val interval = thumbnailIntervalMs(0.1f, 7_200_000)
        assertEquals(18_000L, interval)
        assertTrue(thumbnailSampleTimes(7_200_000, interval).size <= 400)
        // 短视频不放大
        assertEquals(2000L, thumbnailIntervalMs(0.1f, 10_000))
    }

    @Test
    fun sampleTimesCoverDuration() {
        assertEquals(listOf(0L, 2000L, 4000L, 6000L, 8000L), thumbnailSampleTimes(9_900, 2000))
        assertEquals(emptyList<Long>(), thumbnailSampleTimes(0, 2000))
        assertEquals(emptyList<Long>(), thumbnailSampleTimes(10_000, 0))
    }

    @Test
    fun visibleFirstOrderPrioritizesVisibleRange() {
        val times = (0L..20_000L step 2000).toList()
        val ordered = visibleFirstOrder(times, 8_000, 12_000)
        // 可见区内先（时间升序），然后按距离
        assertEquals(listOf(8_000L, 10_000L, 12_000L), ordered.take(3))
        assertEquals(times.toSet(), ordered.toSet())
        // 距离单调不减
        fun dist(t: Long) = when {
            t < 8_000 -> 8_000 - t
            t > 12_000 -> t - 12_000
            else -> 0L
        }
        assertEquals(ordered.map(::dist).sorted(), ordered.map(::dist))
    }

    // ---------- 分档缓存 ----------

    @Test
    fun tierCacheHitAndEntriesSorted() {
        val evicted = mutableListOf<String>()
        val cache = ThumbnailTierCache<String>(maxTotalEntries = 800) { evicted.add(it) }
        cache.touchTier(2000)
        cache.put(2000, 4000, "c")
        cache.put(2000, 0, "a")
        cache.put(2000, 2000, "b")
        assertEquals("b", cache.get(2000, 2000))
        assertTrue(cache.contains(2000, 4000))
        assertFalse(cache.contains(2000, 6000))
        assertEquals(listOf(0L to "a", 2000L to "b", 4000L to "c"), cache.entries(2000))
        assertTrue(evicted.isEmpty())
    }

    @Test
    fun tierCacheEvictsLruNonCurrentTierWhenBounded() {
        val evicted = mutableListOf<String>()
        val cache = ThumbnailTierCache<String>(maxTotalEntries = 4) { evicted.add(it) }
        cache.touchTier(5000)
        cache.put(5000, 0, "old1")
        cache.put(5000, 5000, "old2")
        cache.touchTier(2000)
        cache.put(2000, 0, "new1")
        cache.put(2000, 2000, "new2")
        // 第 5 条超限：整档淘汰最久未用的 5000 档，当前档保留
        cache.put(2000, 4000, "new3")
        assertEquals(listOf("old1", "old2"), evicted)
        assertEquals(3, cache.totalEntries)
        assertEquals(1, cache.tierCount)
        assertEquals("new3", cache.get(2000, 4000))
    }

    @Test
    fun tierCacheReplaceAndClearEvict() {
        val evicted = mutableListOf<String>()
        val cache = ThumbnailTierCache<String>(maxTotalEntries = 800) { evicted.add(it) }
        cache.touchTier(2000)
        cache.put(2000, 0, "a")
        cache.put(2000, 0, "a2") // 覆盖：旧值交还回收
        assertEquals(listOf("a"), evicted)
        cache.put(1000, 0, "x")
        cache.clear()
        assertEquals(listOf("a", "a2", "x"), evicted)
        assertEquals(0, cache.totalEntries)
    }

    // ---------- 播放列表 diff ----------

    @Test
    fun diffNoneAndFullRebuild() {
        val spans = listOf(span(0, 3000), span(3000, 6000))
        assertEquals(PlaylistOp.None, computePlaylistDiff(spans, spans))
        assertEquals(PlaylistOp.FullRebuild, computePlaylistDiff(emptyList(), spans))
        assertEquals(PlaylistOp.FullRebuild, computePlaylistDiff(spans, emptyList()))
    }

    @Test
    fun diffSplitIsReplaceOneWithTwo() {
        val old = listOf(span(0, 6000))
        val new = listOf(span(0, 2500), span(2500, 6000))
        assertEquals(
            PlaylistOp.Replace(0, 1, new),
            computePlaylistDiff(old, new)
        )
        // 多片段中分割第二段：前缀不动
        val oldMulti = listOf(span(0, 2000), span(2000, 6000), span(6000, 9000))
        val newMulti = listOf(span(0, 2000), span(2000, 4000), span(4000, 6000), span(6000, 9000))
        assertEquals(
            PlaylistOp.Replace(1, 2, listOf(span(2000, 4000), span(4000, 6000))),
            computePlaylistDiff(oldMulti, newMulti)
        )
    }

    @Test
    fun diffDeleteFirstMiddleLast() {
        val old = listOf(span(0, 2000), span(2000, 4000), span(4000, 6000))
        assertEquals(
            PlaylistOp.Remove(0, 1),
            computePlaylistDiff(old, listOf(span(2000, 4000), span(4000, 6000)))
        )
        assertEquals(
            PlaylistOp.Remove(1, 2),
            computePlaylistDiff(old, listOf(span(0, 2000), span(4000, 6000)))
        )
        assertEquals(
            PlaylistOp.Remove(2, 3),
            computePlaylistDiff(old, listOf(span(0, 2000), span(2000, 4000)))
        )
    }

    @Test
    fun diffUndoRedoAreInverseOps() {
        // 撤销分割：2→1 Replace；撤销删除：Add 回原位
        val split = listOf(span(0, 2500), span(2500, 6000))
        val whole = listOf(span(0, 6000))
        assertEquals(PlaylistOp.Replace(0, 2, whole), computePlaylistDiff(split, whole))
        assertEquals(PlaylistOp.Replace(0, 1, split), computePlaylistDiff(whole, split))

        val beforeDelete = listOf(span(0, 2000), span(2000, 4000), span(4000, 6000))
        val afterDelete = listOf(span(0, 2000), span(4000, 6000))
        assertEquals(
            PlaylistOp.Add(1, listOf(span(2000, 4000))),
            computePlaylistDiff(afterDelete, beforeDelete)
        )
    }

    @Test
    fun diffDuplicateSpansUsePrefixSuffix() {
        // 复制片段（相同区间出现两次）删除其一：只删一个
        val old = listOf(span(0, 2000), span(0, 2000), span(4000, 6000))
        val new = listOf(span(0, 2000), span(4000, 6000))
        val op = computePlaylistDiff(old, new)
        assertTrue(op is PlaylistOp.Remove)
        op as PlaylistOp.Remove
        assertEquals(1, op.toIndex - op.fromIndex)
    }

    // ---------- 节流 ----------

    @Test
    fun redrawThrottleByPixelDisplacement() {
        // 默认缩放 0.1px/ms：位移 <10ms 不足 1px 不重绘
        assertFalse(shouldRedrawForPosition(1000f, 1005f, 0.1f))
        assertTrue(shouldRedrawForPosition(1000f, 1010f, 0.1f))
        // 高缩放 2px/ms：1ms 位移即 2px，恒重绘保平滑
        assertTrue(shouldRedrawForPosition(1000f, 1001f, 2.0f))
        // 低缩放 0.005：需 200ms 才移动 1px
        assertFalse(shouldRedrawForPosition(0f, 100f, 0.005f))
        assertTrue(shouldRedrawForPosition(0f, 200f, 0.005f))
    }

    @Test
    fun refreshThrottleIntervalAndForce() {
        val throttle = RefreshThrottle(100)
        assertTrue(throttle.shouldRefresh(0, force = false)) // 首次
        assertFalse(throttle.shouldRefresh(50, force = false))
        assertTrue(throttle.shouldRefresh(100, force = false))
        assertFalse(throttle.shouldRefresh(150, force = false))
        assertTrue(throttle.shouldRefresh(160, force = true)) // force 立即
        assertFalse(throttle.shouldRefresh(200, force = false)) // 计时重置
        assertTrue(throttle.shouldRefresh(260, force = false))
    }

    @Test
    fun timelineLabelFormat() {
        assertEquals("00.0", formatTimelineLabel(0))
        assertEquals("05.5", formatTimelineLabel(5_500))
        assertEquals("59.9", formatTimelineLabel(59_900))
        assertEquals("01:05.5", formatTimelineLabel(65_500))
        assertEquals("10:00.0", formatTimelineLabel(600_000))
    }
}
