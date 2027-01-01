package com.example.gifconverter.estimator

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleEstimatorTest {

    // ---- 抽样窗口规划 ----

    @Test
    fun planWindowsSingleSegmentThreeWindows() {
        val plan = SampleEstimator.planWindows(listOf(TimeRange(0, 20_000)))
        assertFalse(plan.exact)
        assertEquals(3, plan.windows.size)
        // 中心在 5s/10s/15s，各 700ms
        assertEquals(TimeRange(4_650, 5_350), plan.windows[0])
        assertEquals(TimeRange(9_650, 10_350), plan.windows[1])
        assertEquals(TimeRange(14_650, 15_350), plan.windows[2])
        assertEquals(2_100L, plan.sampleDurationMs)
    }

    @Test
    fun planWindowsRespectsSegmentOffset() {
        val plan = SampleEstimator.planWindows(listOf(TimeRange(60_000, 80_000)))
        assertEquals(TimeRange(64_650, 65_350), plan.windows[0])
        assertEquals(TimeRange(74_650, 75_350), plan.windows[2])
    }

    @Test
    fun planWindowsMultiSegmentMapsAcrossSegments() {
        // 两段各 10s，拼接总长 20s：25% 在第一段 5s 处，
        // 50% 恰在第二段起点，75% 在第二段 5s 处；窗口不跨段
        val plan = SampleEstimator.planWindows(
            listOf(TimeRange(0, 10_000), TimeRange(30_000, 40_000))
        )
        assertEquals(3, plan.windows.size)
        assertEquals(TimeRange(4_650, 5_350), plan.windows[0])
        assertEquals(TimeRange(30_000, 30_700), plan.windows[1])
        assertEquals(TimeRange(34_650, 35_350), plan.windows[2])
        plan.windows.forEach { window ->
            assertTrue(
                (window.start >= 0 && window.end <= 10_000) ||
                    (window.start >= 30_000 && window.end <= 40_000)
            )
        }
    }

    @Test
    fun planWindowsShortSegmentTakenWhole() {
        // 第一段只有 400ms：25% 处（总长 10.4s 的 2.6s）落在第二段，
        // 构造中心落入短段的情形：短段在中间
        val plan = SampleEstimator.planWindows(
            listOf(
                TimeRange(0, 4_800),
                TimeRange(10_000, 10_400),
                TimeRange(20_000, 24_800)
            )
        )
        // 总长 10s，50% = 5s，落在短段内（4.8s~5.2s），整段作窗口
        assertTrue(plan.windows.contains(TimeRange(10_000, 10_400)))
    }

    @Test
    fun planWindowsVeryShortIsExactWholeClip() {
        val plan = SampleEstimator.planWindows(listOf(TimeRange(1_000, 3_000)))
        assertTrue(plan.exact)
        assertEquals(listOf(TimeRange(1_000, 3_000)), plan.windows)

        val multi = SampleEstimator.planWindows(
            listOf(TimeRange(0, 1_000), TimeRange(5_000, 6_200))
        )
        assertTrue(multi.exact)
        assertEquals(2, multi.windows.size)
        assertEquals(2_200L, multi.sampleDurationMs)
    }

    @Test
    fun planWindowsJustAboveExactThresholdMergesOverlaps() {
        // 总长 2.5s，三窗口中心 625/1250/1875，窗口重叠合并为一段
        val plan = SampleEstimator.planWindows(listOf(TimeRange(0, 2_500)))
        assertFalse(plan.exact)
        assertEquals(1, plan.windows.size)
        assertTrue(plan.sampleDurationMs in 1_900L..2_500L)
    }

    @Test
    fun planWindowsEmptyAndInvalid() {
        assertTrue(SampleEstimator.planWindows(emptyList()).windows.isEmpty())
        assertTrue(
            SampleEstimator.planWindows(listOf(TimeRange(5_000, 5_000))).windows.isEmpty()
        )
        // 负值钳制与重叠合并
        val plan = SampleEstimator.planWindows(
            listOf(TimeRange(-1_000, 1_000), TimeRange(500, 2_000))
        )
        assertTrue(plan.exact)
        assertEquals(listOf(TimeRange(0, 2_000)), plan.windows)
    }

    @Test
    fun planWindowsDoesNotMutateInput() {
        val input = listOf(TimeRange(0, 10_000), TimeRange(5_000, 20_000))
        SampleEstimator.planWindows(input)
        assertEquals(10_000L, input[0].end)
        assertEquals(5_000L, input[1].start)
    }

    // ---- 生效帧率与帧数 ----

    @Test
    fun effectiveFpsManualIgnoresSource() {
        val config = AppConfig.FFmpegConfig(fps = 12, autoFpsFromSource = false)
        assertEquals(12, SampleEstimator.effectiveFps(config, 60f))
    }

    @Test
    fun effectiveFpsAutoDividesSource() {
        val config = AppConfig.FFmpegConfig(fps = 15, autoFpsFromSource = true)
        assertEquals(15, SampleEstimator.effectiveFps(config, 30f))
        assertEquals(20, SampleEstimator.effectiveFps(config, 60f))
        // 读不到源帧率回退 15，与转换入口一致
        assertEquals(15, SampleEstimator.effectiveFps(config, null))
    }

    @Test
    fun frameCountRoundsAndFloorsAtOne() {
        assertEquals(135L, SampleEstimator.frameCount(9_000, 15))
        assertEquals(73L, SampleEstimator.frameCount(4_834, 15))
        assertEquals(1L, SampleEstimator.frameCount(10, 15))
        assertEquals(0L, SampleEstimator.frameCount(0, 15))
        assertEquals(0L, SampleEstimator.frameCount(1_000, 0))
    }

    // ---- 外推 ----

    @Test
    fun extrapolateDeductsFixedOverhead() {
        // 样本 30 帧 300801 B：扣 801 后每帧 10000 B，
        // 外推 135 帧 = 801 + 1350000
        assertEquals(
            1_350_801L,
            SampleEstimator.extrapolateBytes(300_801, 30, 135)
        )
    }

    @Test
    fun extrapolateGuards() {
        assertEquals(0L, SampleEstimator.extrapolateBytes(0, 30, 135))
        assertEquals(1_000L, SampleEstimator.extrapolateBytes(1_000, 0, 135))
        // 总帧数不超过样本帧数时不缩小
        assertEquals(1_000L, SampleEstimator.extrapolateBytes(1_000, 30, 30))
        assertEquals(1_000L, SampleEstimator.extrapolateBytes(1_000, 30, 10))
        // 固定开销至多扣样本一半，小样本不被扣成负数
        val small = SampleEstimator.extrapolateBytes(100, 10, 100)
        assertTrue(small > 100L)
    }

    // ---- 粗估校准 ----

    @Test
    fun roughEstimateMatchesRealDeviceMagnitude() {
        val gifski = AppConfig.GifskiConfig(
            quality = 100, motionQuality = 100, lossyQuality = 100
        )
        // 真机：640x1138、135 帧实测 62,732,134 B（0.64 B/px/帧）
        val estimate = SampleEstimator.roughEstimateBytes(640, 1138, 135, gifski)
        val bytesPerPixelFrame = estimate.toDouble() / (640.0 * 1138 * 135)
        assertTrue(bytesPerPixelFrame in 0.45..0.64)
        // 量级与实测同档（旧公式约低估 2-3 倍）
        assertTrue(estimate > 62_732_134L / 2)
        assertTrue(estimate < 62_732_134L * 2)
    }

    @Test
    fun roughEstimateQualityAndLossyTiers() {
        val high = AppConfig.GifskiConfig(quality = 100, motionQuality = 100, lossyQuality = 100)
        val mid = AppConfig.GifskiConfig(quality = 70, motionQuality = 100, lossyQuality = 100)
        val lossy = AppConfig.GifskiConfig(quality = 100, motionQuality = 100, lossyQuality = 40)
        val base = SampleEstimator.roughEstimateBytes(480, 854, 73, high)
        assertTrue(SampleEstimator.roughEstimateBytes(480, 854, 73, mid) < base)
        assertTrue(SampleEstimator.roughEstimateBytes(480, 854, 73, lossy) < base)
        assertEquals(0L, SampleEstimator.roughEstimateBytes(0, 854, 73, high))
        assertEquals(0L, SampleEstimator.roughEstimateBytes(480, 854, 0, high))
    }

    @Test
    fun roughEstimateSpeedDoesNotAffectFramesOrSize() {
        // speed 只改播放帧间隔：帧数与粗估都不随 speed 变化
        val frames = SampleEstimator.frameCount(9_000, 15)
        val slow = AppConfig.GifskiConfig(quality = 100, speed = 0.5f)
        val fast = AppConfig.GifskiConfig(quality = 100, speed = 2f)
        assertEquals(
            SampleEstimator.roughEstimateBytes(640, 1138, frames, slow),
            SampleEstimator.roughEstimateBytes(640, 1138, frames, fast)
        )
    }

    // ---- 缓存键与失效 ----

    @Test
    fun cacheKeyChangesWithAnyInput() {
        val segments = listOf(TimeRange(0, 10_000))
        val ffmpeg = AppConfig.FFmpegConfig()
        val gifski = AppConfig.GifskiConfig()
        val base = SampleEstimator.cacheKey("uri-a", segments, ffmpeg, gifski)
        assertEquals(base, SampleEstimator.cacheKey("uri-a", segments, ffmpeg, gifski))
        assertFalse(base == SampleEstimator.cacheKey("uri-b", segments, ffmpeg, gifski))
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", listOf(TimeRange(0, 9_000)), ffmpeg, gifski
            )
        )
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg.copy(resolution = 640), gifski
            )
        )
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski.copy(quality = 80)
            )
        )
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", segments,
                ffmpeg.copy(cropLeft = 0.1f), gifski
            )
        )
    }

    @Test
    fun estimateCacheHitMissAndClear() {
        val cache = SampleEstimator.EstimateCache()
        assertNull(cache.get("k1"))
        cache.put("k1", 12_345L, exact = false)
        assertEquals(12_345L to false, cache.get("k1"))
        // 参数变化键不同，旧预估失效
        assertNull(cache.get("k2"))
        cache.put("k2", 999L, exact = true)
        assertNull(cache.get("k1"))
        assertEquals(999L to true, cache.get("k2"))
        cache.clear()
        assertNull(cache.get("k2"))
    }

    // ---- 边界补强（重构阶段1 安全网） ----

    @Test
    fun planWindowsOverlappingSegmentsNormalizedBeforePlanning() {
        // 重叠片段先合并再按拼接轴取窗口，不重复采重叠区
        val plan = SampleEstimator.planWindows(
            listOf(TimeRange(0, 10_000), TimeRange(5_000, 15_000))
        )
        assertFalse(plan.exact)
        assertEquals(
            listOf(
                TimeRange(3_400, 4_100),
                TimeRange(7_150, 7_850),
                TimeRange(10_900, 11_600)
            ),
            plan.windows
        )
    }

    @Test
    fun planWindowsUnsortedSegmentsSameAsSorted() {
        val sorted = SampleEstimator.planWindows(
            listOf(TimeRange(0, 8_000), TimeRange(20_000, 28_000))
        )
        val unsorted = SampleEstimator.planWindows(
            listOf(TimeRange(20_000, 28_000), TimeRange(0, 8_000))
        )
        assertEquals(sorted, unsorted)
    }

    @Test
    fun planWindowsAdjacentSegmentsMergedAtExactThreshold() {
        val plan = SampleEstimator.planWindows(
            listOf(TimeRange(0, 1_200), TimeRange(1_200, 2_400))
        )
        assertTrue(plan.exact)
        assertEquals(listOf(TimeRange(0, 2_400)), plan.windows)
    }

    @Test
    fun planWindowsJustAboveExactThresholdWindowsMerge() {
        // 2401ms 刚过整片阈值：三窗口两两重叠，合并成一段
        val plan = SampleEstimator.planWindows(listOf(TimeRange(0, 2_401)))
        assertFalse(plan.exact)
        assertEquals(listOf(TimeRange(250, 2_150)), plan.windows)
        assertEquals(1_900L, plan.sampleDurationMs)
    }

    @Test
    fun planWindowsClampedInsideSegmentEdges() {
        val plan = SampleEstimator.planWindows(listOf(TimeRange(0, 3_000)))
        assertEquals(
            listOf(
                TimeRange(400, 1_100),
                TimeRange(1_150, 1_850),
                TimeRange(1_900, 2_600)
            ),
            plan.windows
        )
    }

    @Test
    fun planWindowsShortMiddleSegmentTakenWhole() {
        // 中间片段只有 400ms，窗口中心落入时整段作样本，不跨到未选区
        val plan = SampleEstimator.planWindows(
            listOf(
                TimeRange(0, 10_000),
                TimeRange(20_000, 20_400),
                TimeRange(30_000, 40_000)
            )
        )
        assertEquals(
            listOf(
                TimeRange(4_750, 5_450),
                TimeRange(20_000, 20_400),
                TimeRange(34_550, 35_250)
            ),
            plan.windows
        )
    }

    @Test
    fun planWindowsDuplicateSegmentsCountedOnce() {
        val plan = SampleEstimator.planWindows(
            listOf(TimeRange(0, 10_000), TimeRange(0, 10_000))
        )
        assertEquals(2_100L, plan.sampleDurationMs)
        assertEquals(3, plan.windows.size)
    }

    @Test
    fun frameCountRoundingBoundaries() {
        // 1.5 帧四舍五入为 2；不足半帧至少 1 帧；无效输入 0
        assertEquals(2L, SampleEstimator.frameCount(100, 15))
        assertEquals(1L, SampleEstimator.frameCount(33, 15))
        assertEquals(0L, SampleEstimator.frameCount(0, 15))
        assertEquals(0L, SampleEstimator.frameCount(1_000, 0))
        assertEquals(0L, SampleEstimator.frameCount(-1_000, 15))
    }

    @Test
    fun extrapolateOverheadCappedAtHalfSampleExactValue() {
        // 样本 1000B/10帧：固定开销 801 被钳到一半 500，
        // 每帧 (1000-500)/10=50，外推 100 帧 = 500 + 50*100
        assertEquals(5_500L, SampleEstimator.extrapolateBytes(1_000, 10, 100))
        // 样本足够大时开销全额扣除：(100801-801)/100=1000/帧
        assertEquals(
            801L + 1_000L * 200,
            SampleEstimator.extrapolateBytes(100_801, 100, 200)
        )
    }

    @Test
    fun roughEstimateClampsOutOfRangeQuality() {
        val frames = 100L
        assertEquals(
            SampleEstimator.roughEstimateBytes(
                480, 854, frames, AppConfig.GifskiConfig(quality = 100)
            ),
            SampleEstimator.roughEstimateBytes(
                480, 854, frames, AppConfig.GifskiConfig(quality = 200)
            )
        )
        assertEquals(
            SampleEstimator.roughEstimateBytes(
                480, 854, frames, AppConfig.GifskiConfig(lossyQuality = 0)
            ),
            SampleEstimator.roughEstimateBytes(
                480, 854, frames, AppConfig.GifskiConfig(lossyQuality = -50)
            )
        )
        assertEquals(
            0L,
            SampleEstimator.roughEstimateBytes(0, 854, frames, AppConfig.GifskiConfig())
        )
    }

    @Test
    fun cacheKeyTextOverlayInvalidatesButInactiveTextDoesNot() {
        val segments = listOf(TimeRange(0, 10_000))
        val ffmpeg = AppConfig.FFmpegConfig()
        val gifski = AppConfig.GifskiConfig()
        val base = SampleEstimator.cacheKey("uri-a", segments, ffmpeg, gifski)
        val withText = SampleEstimator.cacheKey(
            "uri-a", segments, ffmpeg, gifski, TextOverlayConfig(text = "字")
        )
        assertFalse(base == withText)
        // 改文字颜色同样失效
        assertFalse(
            withText == SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski,
                TextOverlayConfig(text = "字", colorArgb = 0xFFFF0000.toInt())
            )
        )
        // 空文字不进键，与无文字一致
        assertEquals(
            base,
            SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski, TextOverlayConfig(text = "  ")
            )
        )
    }

    @Test
    fun estimateCacheZeroBytesNeverHits() {
        val cache = SampleEstimator.EstimateCache()
        cache.put("k", 0L, exact = true)
        assertNull(cache.get("k"))
    }

    @Test
    fun frameCountForSegmentsMatchesPerSegmentRounding() {
        // 三窗口各 700ms@15fps：逐片段 11*3=33，总时长一次取整为 32
        val windows = listOf(
            TimeRange(0, 700), TimeRange(5_000, 5_700), TimeRange(9_000, 9_700)
        )
        assertEquals(33L, SampleEstimator.frameCountForSegments(windows, 15))
        assertEquals(32L, SampleEstimator.frameCount(2_100, 15))
    }
    @Test
    fun cacheKeyIgnoresNonVolumeFields() {
        val segments = listOf(TimeRange(0, 10_000))
        val ffmpeg = AppConfig.FFmpegConfig()
        val gifski = AppConfig.GifskiConfig()
        val base = SampleEstimator.cacheKey("uri-a", segments, ffmpeg, gifski)
        // 线程/速度/循环不影响体积：不失效
        assertEquals(
            base,
            SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg.copy(threads = 8), gifski
            )
        )
        assertEquals(
            base,
            SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski.copy(speed = 2f)
            )
        )
        assertEquals(
            base,
            SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski.copy(repeat = 3)
            )
        )
        // 关闭态滤镜保留参数变化不影响样本：不失效
        val disabledSharpen = ffmpeg.copy(
            filters = ffmpeg.filters.copy(
                sharpen = ffmpeg.filters.sharpen.copy(lumaAmount = 1.5f)
            )
        )
        assertEquals(
            base, SampleEstimator.cacheKey("uri-a", segments, disabledSharpen, gifski)
        )
        // 影响体积字段变化仍失效：快速/抖动/开启的滤镜/运动质量
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski.copy(fastMode = true)
            )
        )
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", segments,
                ffmpeg.copy(
                    zscaleDither =
                        AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION
                ),
                gifski
            )
        )
        val sharpenOn = ffmpeg.copy(
            filters = ffmpeg.filters.copy(sharpenEnabled = true)
        )
        assertFalse(
            base == SampleEstimator.cacheKey("uri-a", segments, sharpenOn, gifski)
        )
        assertFalse(
            base == SampleEstimator.cacheKey(
                "uri-a", segments, ffmpeg, gifski.copy(motionQuality = 70)
            )
        )
    }

    @Test
    fun roughFactorFastDitherSharpenGrain() {
        val gifski = AppConfig.GifskiConfig()
        val plain = AppConfig.FFmpegConfig()
        assertEquals(1.0, SampleEstimator.roughFactor(plain, gifski), 0.0001)
        assertTrue(
            SampleEstimator.roughFactor(plain, gifski.copy(fastMode = true)) > 1.0
        )
        val dithered = plain.copy(
            zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION
        )
        assertTrue(SampleEstimator.roughFactor(dithered, gifski) > 1.0)
        // swscale 档抖动不生效，系数不计
        val swscale = dithered.copy(
            scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS
        )
        assertEquals(1.0, SampleEstimator.roughFactor(swscale, gifski), 0.0001)
        val sharpen = plain.copy(
            filters = plain.filters.copy(sharpenEnabled = true)
        )
        assertTrue(SampleEstimator.roughFactor(sharpen, gifski) > 1.0)
        val grain = plain.copy(
            filters = plain.filters.copy(
                debandEnabled = true,
                deband = plain.filters.deband.copy(grain = 100)
            )
        )
        assertTrue(
            SampleEstimator.roughFactor(grain, gifski) >
                SampleEstimator.roughFactor(sharpen, gifski)
        )
        // 粗估随系数单调：快速模式估得更大
        assertTrue(
            SampleEstimator.roughEstimateBytes(
                480, 854, 73, gifski.copy(fastMode = true), plain
            ) > SampleEstimator.roughEstimateBytes(480, 854, 73, gifski, plain)
        )
    }
}
