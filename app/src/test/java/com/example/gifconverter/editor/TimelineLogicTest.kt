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

    // ---------- 缩略图 aspect-fill / 槽宽 / 回退缩放 ----------

    @Test
    fun aspectFillPortraitIntoNarrowTallSlot() {
        // 竖图 36x64 进窄高槽 50x300（截图变形场景）：保留全宽、居中裁上下，
        // 裁剪高 = 36 / (50/300) = 216 → 钳到全高 64，实际槽宽高比更窄时裁左右
        val src = aspectFillSourceRect(36, 64, slotWidth = 50f, slotHeight = 300f)
        // 图宽高比 0.5625 > 槽 0.1667：裁左右，宽 = 64*0.1667 ≈ 10，居中
        assertEquals(AspectFillSrcRect(13, 0, 23, 64), src)
    }

    @Test
    fun aspectFillLandscapeIntoNarrowTallSlot() {
        // 横图 64x36 进窄高槽：裁左右，宽 = 36*(50/300)=6，居中
        val src = aspectFillSourceRect(64, 36, slotWidth = 50f, slotHeight = 300f)
        assertEquals(AspectFillSrcRect(29, 0, 35, 36), src)
    }

    @Test
    fun aspectFillSquareAndSameAspect() {
        // 方图进横槽 200x100：裁上下，高 = 64/(200/100)=32，居中
        assertEquals(
            AspectFillSrcRect(0, 16, 64, 48),
            aspectFillSourceRect(64, 64, slotWidth = 200f, slotHeight = 100f)
        )
        // 同宽高比：整幅不裁
        assertEquals(
            AspectFillSrcRect(0, 0, 36, 64),
            aspectFillSourceRect(36, 64, slotWidth = 90f, slotHeight = 160f)
        )
        assertEquals(
            AspectFillSrcRect(0, 0, 64, 36),
            aspectFillSourceRect(64, 36, slotWidth = 320f, slotHeight = 180f)
        )
    }

    @Test
    fun aspectFillExtremeSlotsAndInvalidInput() {
        // 极窄槽：裁剪宽至少 1px 且在图内
        val narrow = aspectFillSourceRect(64, 64, slotWidth = 1f, slotHeight = 1000f)
        assertTrue(narrow.right - narrow.left >= 1)
        assertTrue(narrow.left >= 0 && narrow.right <= 64)
        // 极宽槽：裁剪高至少 1px 且在图内
        val wide = aspectFillSourceRect(64, 64, slotWidth = 1000f, slotHeight = 1f)
        assertTrue(wide.bottom - wide.top >= 1)
        assertTrue(wide.top >= 0 && wide.bottom <= 64)
        // 非法 Bitmap 尺寸 → 空矩形（调用方跳过）
        assertEquals(AspectFillSrcRect(0, 0, 0, 0), aspectFillSourceRect(0, 64, 50f, 300f))
        assertEquals(AspectFillSrcRect(0, 0, 0, 0), aspectFillSourceRect(36, -1, 50f, 300f))
        // 非法槽位 → 整幅兜底
        assertEquals(
            AspectFillSrcRect(0, 0, 36, 64),
            aspectFillSourceRect(36, 64, slotWidth = 0f, slotHeight = 300f)
        )
        assertEquals(
            AspectFillSrcRect(0, 0, 36, 64),
            aspectFillSourceRect(36, 64, slotWidth = Float.NaN, slotHeight = 300f)
        )
    }

    @Test
    fun thumbnailSlotWidthFilmstripClamp() {
        // 竖屏 9:16、轨道高 300px、density 2.75：300*0.5625=168.75，
        // 在 [110, 330] 内原样取（约 61dp，接近完整画面）
        assertEquals(168.75f, thumbnailSlotWidthPx(300f, 0.5625f, 2.75f), 0.01f)
        // 横屏 16:9：300*1.777=533 → 钳到 120dp=330px
        assertEquals(330f, thumbnailSlotWidthPx(300f, 16f / 9f, 2.75f), 0.01f)
        // 极竖 9:21：300*0.4286=128.6 → 高于下限 110 原样取；
        // 更窄 1:4：75 → 钳到 40dp=110px
        assertEquals(110f, thumbnailSlotWidthPx(300f, 0.25f, 2.75f), 0.01f)
        // 非法输入回退 48dp
        assertEquals(132f, thumbnailSlotWidthPx(300f, 0f, 2.75f), 0.01f)
        assertEquals(132f, thumbnailSlotWidthPx(0f, 0.5625f, 2.75f), 0.01f)
        assertEquals(48f, thumbnailSlotWidthPx(300f, Float.NaN, 0f), 0.01f)
    }

    @Test
    fun scaledThumbnailSizePreservesAspect() {
        // 竖屏 720x1280 fit 64 盒：36x64（旧写法钳高 60 变形）
        assertEquals(36 to 64, scaledThumbnailSize(720, 1280, 64))
        // 横屏 1920x1080：64x36
        assertEquals(64 to 36, scaledThumbnailSize(1920, 1080, 64))
        // 方形与极端宽高比
        assertEquals(64 to 64, scaledThumbnailSize(1000, 1000, 64))
        assertEquals(64 to 1, scaledThumbnailSize(4000, 100, 64))
        assertEquals(1 to 64, scaledThumbnailSize(100, 4000, 64))
        // 非法源尺寸兜底
        assertEquals(64 to 64, scaledThumbnailSize(0, 1280, 64))
    }

    // ---------- 高清缩略图：目标盒 / 字节预算 ----------

    @Test
    fun thumbnailTargetBoxCoversTrackHeight() {
        // Xiaomi 15 实测轨道段高约 315px：取 320 档，1:1 不放大
        assertEquals(320, thumbnailTargetBoxPx(315f, 2.75f))
        assertEquals(320, thumbnailTargetBoxPx(300f, 2.75f))
        assertEquals(256, thumbnailTargetBoxPx(256f, 2.75f))
        assertEquals(320, thumbnailTargetBoxPx(257f, 2.75f))
        assertEquals(192, thumbnailTargetBoxPx(100f, 2.75f))
        // 超高轨道钳制在最大档
        assertEquals(512, thumbnailTargetBoxPx(600f, 3.5f))
        // 布局前高度未知：按 112dp 估算兜底
        assertEquals(320, thumbnailTargetBoxPx(0f, 2.75f))
        assertEquals(192, thumbnailTargetBoxPx(0f, 1f))
        assertEquals(320, thumbnailTargetBoxPx(Float.NaN, 2.75f))
    }

    @Test
    fun thumbnailMaxCountFromByteBudget() {
        // 320 盒估算单张约 240KB，32MiB 预算约 136 张
        assertEquals(136L, thumbnailMaxCount(320))
        // 盒越大张数越少，盒越小张数越多（钳制 400）
        assertEquals(213L, thumbnailMaxCount(256))
        assertEquals(53L, thumbnailMaxCount(512))
        assertEquals(379L, thumbnailMaxCount(192))
        // 非法输入回退旧上限；极小预算钳制下限 24
        assertEquals(MAX_THUMBNAIL_COUNT, thumbnailMaxCount(0))
        assertEquals(24L, thumbnailMaxCount(512, byteBudget = 1024L))
    }

    @Test
    fun thumbnailIntervalCapsByMaxCount() {
        // 10 分钟视频、136 张上限：间隔放大到约 4.4s，张数不超上限
        val interval = thumbnailIntervalMs(0.1f, 600_000, maxCount = 136)
        assertEquals(4412L, interval)
        assertTrue(thumbnailSampleTimes(600_000, interval).size <= 136)
        // 短视频不受上限影响
        assertEquals(2000L, thumbnailIntervalMs(0.1f, 10_000, maxCount = 136))
    }

    @Test
    fun tierCacheByteBudgetEvictsNonCurrentTier() {
        val evicted = mutableListOf<String>()
        val cache = ThumbnailTierCache<String>(
            maxTotalEntries = 800,
            maxTotalBytes = 250L,
            sizeOf = { 100L }
        ) { evicted.add(it) }
        cache.touchTier(5000)
        cache.put(5000, 0, "old1")
        cache.put(5000, 5000, "old2")
        cache.touchTier(2000)
        // 300 > 250 预算：整档淘汰非当前档，当前档保留
        cache.put(2000, 0, "new1")
        assertEquals(listOf("old1", "old2"), evicted)
        assertEquals(100L, cache.totalBytes)
        assertEquals("new1", cache.get(2000, 0))
    }

    @Test
    fun tierCacheByteBudgetEvictsCurrentTierTail() {
        val evicted = mutableListOf<String>()
        val cache = ThumbnailTierCache<String>(
            maxTotalEntries = 800,
            maxTotalBytes = 250L,
            sizeOf = { 100L }
        ) { evicted.add(it) }
        cache.touchTier(2000)
        cache.put(2000, 0, "visible1")
        cache.put(2000, 2000, "visible2")
        // 只剩当前档仍超预算：淘汰档尾（最晚入缓存、离可见区最远），
        // 先解的可见区缩略图保留
        cache.put(2000, 4000, "far")
        assertEquals(listOf("far"), evicted)
        assertEquals(200L, cache.totalBytes)
        assertEquals("visible1", cache.get(2000, 0))
        assertEquals("visible2", cache.get(2000, 2000))
    }

    @Test
    fun timelineLabelFormat() {
        assertEquals("00.0", formatTimelineLabel(0))
        assertEquals("05.5", formatTimelineLabel(5_500))
        assertEquals("59.9", formatTimelineLabel(59_900))
        assertEquals("01:05.5", formatTimelineLabel(65_500))
        assertEquals("10:00.0", formatTimelineLabel(600_000))
    }

    // ---------- 捏合守卫（检查报告先修 1） ----------

    @Test
    fun remainingPointerCountExcludesLiftedFinger() {
        assertEquals(1, remainingPointerCountAfterUp(2))
        assertEquals(2, remainingPointerCountAfterUp(3))
        assertEquals(0, remainingPointerCountAfterUp(1))
        assertEquals(0, remainingPointerCountAfterUp(0))
    }

    @Test
    fun pinchScaleGuardsZeroAndNonFiniteDistance() {
        // 正常缩放
        assertEquals(0.2f, scaledPixelsPerMs(0.1f, 100f, 200f, 0.01f, 2f), 0.0001f)
        // 双指重合/异常指距：保持当前缩放，不产生 NaN/Infinity
        assertEquals(0.1f, scaledPixelsPerMs(0.1f, 100f, 0f, 0.01f, 2f), 0.0001f)
        assertEquals(0.1f, scaledPixelsPerMs(0.1f, 0f, 100f, 0.01f, 2f), 0.0001f)
        assertEquals(0.1f, scaledPixelsPerMs(0.1f, 0f, 0f, 0.01f, 2f), 0.0001f)
        assertEquals(
            0.1f,
            scaledPixelsPerMs(0.1f, Float.NaN, 100f, 0.01f, 2f), 0.0001f
        )
        // 当前缩放已被污染时回退默认档并钳制
        assertEquals(
            DEFAULT_PIXELS_PER_MS,
            scaledPixelsPerMs(Float.NaN, 100f, 200f, 0.01f, 2f), 0.0001f
        )
        // 钳制上下限
        assertEquals(2f, scaledPixelsPerMs(1f, 10f, 1000f, 0.01f, 2f), 0.0001f)
        assertEquals(0.01f, scaledPixelsPerMs(0.1f, 1000f, 10f, 0.01f, 2f), 0.0001f)
    }

    // ---------- 帧表表外回退（检查报告先修 4） ----------

    @Test
    fun frameSampleStrideCoversFullDuration() {
        assertEquals(1, frameSampleStride(120_000, 120_000))
        assertEquals(2, frameSampleStride(216_000, 120_000))
        assertEquals(3, frameSampleStride(360_000, 120_000))
        assertEquals(1, frameSampleStride(0, 120_000))
        assertEquals(1, frameSampleStride(-1, 120_000))
    }

    @Test
    fun snapBeyondFrameTableExtrapolatesInsteadOfJumpingBack() {
        val frames = longArrayOf(0, 33, 66, 99)
        // 表内真实帧
        assertEquals(66L, snapSourceToFrameMs(frames, 70, 33))
        // 表外后段：以表尾为锚外推，不拉回 99
        assertEquals(99L + 33L * 10, snapSourceToFrameMs(frames, 99 + 330, 33))
        assertEquals(99L, snapSourceToFrameMs(frames, 110, 33))
        // 空表平均帧率吸附
        assertEquals(99L, snapSourceToFrameMs(LongArray(0), 100, 33))
    }

    @Test
    fun stepBeyondFrameTableKeepsMoving() {
        val frames = longArrayOf(0, 33, 66, 99)
        assertEquals(66L, stepSourceFrameMs(frames, 99, -1, 33))
        // 表尾向前外推，不停在截断点
        assertEquals(132L, stepSourceFrameMs(frames, 99, 1, 33))
        assertEquals(165L, stepSourceFrameMs(frames, 132, 1, 33))
        // 表外向后先落回表尾帧本身
        assertEquals(99L, stepSourceFrameMs(frames, 110, -1, 33))
        assertEquals(132L, stepSourceFrameMs(frames, 165, -1, 33))
        // 表内非边界位置步进到方向侧相邻帧
        assertEquals(66L, stepSourceFrameMs(frames, 50, 1, 33))
        assertEquals(33L, stepSourceFrameMs(frames, 50, -1, 33))
    }

    // ---------- 删除/撤销播放头重映射（检查报告先修 5） ----------

    @Test
    fun remapPlayheadAfterDeleteBeforePlayhead() {
        val old = listOf(span(0, 10_000), span(10_000, 20_000), span(20_000, 30_000))
        // 播放头在第三段 25s（合成 25s），删第一段后同一画面合成位置平移 -10s
        val afterDeleteFirst = listOf(span(10_000, 20_000), span(20_000, 30_000))
        assertEquals(15_000L, remapCompositionPosition(old, afterDeleteFirst, 25_000))
        // 撤销删除：位置平移回 +10s
        assertEquals(25_000L, remapCompositionPosition(afterDeleteFirst, old, 15_000))
        // 删播放头之后片段：位置不变
        val afterDeleteLast = listOf(span(0, 10_000), span(10_000, 20_000))
        assertEquals(5_000L, remapCompositionPosition(old, afterDeleteLast, 5_000))
    }

    @Test
    fun remapPlayheadInsideDeletedSegment() {
        val old = listOf(span(0, 10_000), span(10_000, 20_000), span(20_000, 30_000))
        val afterDeleteMiddle = listOf(span(0, 10_000), span(20_000, 30_000))
        // 播放头在被删中段：落到下一个保留片段起点（合成 10s）
        assertEquals(10_000L, remapCompositionPosition(old, afterDeleteMiddle, 15_000))
        // 被删的是最后一段且播放头在其中：落到新合成末尾
        val afterDeleteLast = listOf(span(0, 10_000), span(10_000, 20_000))
        assertEquals(20_000L, remapCompositionPosition(old, afterDeleteLast, 25_000))
        // 空表兜底
        assertEquals(0L, remapCompositionPosition(emptyList(), old, 5_000))
        assertEquals(0L, remapCompositionPosition(old, emptyList(), 5_000))
    }

    // ---------- 刻度标签间隔自适应（dp 化观感回归修复） ----------

    @Test
    fun tickStepNeverOverlapsLabel() {
        // 默认缩放 0.1px/ms、10sp 标签宽约 75px（密度 3）+间隙 24px：
        // 旧固定档 500ms 仅 50px 必重叠，新算法应跳到 1000ms（100px）
        assertEquals(1_000L, chooseTickStepMs(0.1f, 75f, 24f))
        // 放大到 0.5px/ms：200ms=100px 已够
        assertEquals(200L, chooseTickStepMs(0.5f, 75f, 24f))
        // 缩到最小 0.005px/ms：需 99px -> 30000ms=150px（15000 仅 75px 不够）
        assertEquals(30_000L, chooseTickStepMs(0.005f, 75f, 24f))
        // 长视频标签更宽（"1:02:03.4" 约 150px）：默认缩放跳 2000ms
        assertEquals(2_000L, chooseTickStepMs(0.1f, 150f, 24f))
        // 任意缩放下所选档间隔像素恒 >= 标签宽+间隙（或已是最大档）
        for (ppm in listOf(0.005f, 0.02f, 0.05f, 0.1f, 0.3f, 1f, 2f)) {
            val step = chooseTickStepMs(ppm, 90f, 24f)
            assertTrue(step * ppm >= 114f || step == 3_600_000L)
        }
        // 非法入参回退最大档不崩
        assertEquals(3_600_000L, chooseTickStepMs(0f, 75f, 24f))
        assertEquals(3_600_000L, chooseTickStepMs(Float.NaN, 75f, 24f))
    }
}
