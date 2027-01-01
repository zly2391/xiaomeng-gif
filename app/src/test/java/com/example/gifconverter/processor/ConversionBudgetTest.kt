package com.example.gifconverter.processor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 转换预算单测（阶段2 重要①）：阈值、超时推导、线程预算、帧率封顶 */
class ConversionBudgetTest {

    @Test
    fun assessTypicalConversionIsOk() {
        // 极致预设真机基线：640x1138、135 帧
        val a = ConversionBudget.assess(640, 1138, 135)
        assertEquals(640L * 1138 * 135, a.pixelFrames)
        assertEquals(ConversionBudget.Verdict.OK, a.verdict)
        assertTrue(a.estimatedSeconds in 1..60)
    }

    @Test
    fun assessOriginalResolutionLongClipIsOver() {
        // 原分辨率竖屏 1080x2400、15fps、120 秒=1800 帧
        val a = ConversionBudget.assess(1080, 2400, 1800)
        assertEquals(ConversionBudget.Verdict.OVER, a.verdict)
    }

    @Test
    fun assessWarnBandBetweenThresholds() {
        // 720x1280、24fps、60 秒=1440 帧 ≈1.33B 像素帧
        val a = ConversionBudget.assess(720, 1280, 1440)
        assertEquals(ConversionBudget.Verdict.WARN, a.verdict)
    }

    @Test
    fun assessInvalidInputsAreZero() {
        assertEquals(0L, ConversionBudget.assess(0, 100, 10).pixelFrames)
        assertEquals(0L, ConversionBudget.assess(100, 100, 0).pixelFrames)
        assertEquals(
            ConversionBudget.Verdict.OK,
            ConversionBudget.assess(0, 0, 0).verdict
        )
    }

    @Test
    fun overBudgetMessageGivesDowngradePath() {
        val a = ConversionBudget.assess(1080, 2400, 1800)
        val msg = ConversionBudget.overBudgetMessage(1080, 2400, 1800, a)
        assertTrue(msg.contains("1080x2400"))
        assertTrue(msg.contains("降低最大输出宽度或帧率"))
        assertTrue(msg.contains("关闭原分辨率"))
        assertTrue(msg.contains("降低 Gifski 质量"))
    }

    @Test
    fun warnMessagePromptsWithoutBlocking() {
        val a = ConversionBudget.assess(720, 1280, 1440)
        assertEquals(ConversionBudget.Verdict.WARN, a.verdict)
        val msg = ConversionBudget.warnMessage(720, 1280, 1440, a)
        assertTrue(msg.contains("转换量较大"))
        assertTrue(msg.contains("可能较慢"))
        assertTrue(msg.contains("720x1280"))
    }

    @Test
    fun totalTimeoutShortTaskRespectsCaller() {
        val a = ConversionBudget.assess(1080, 2400, 1800)
        assertEquals(
            60_000L,
            ConversionBudget.totalTimeoutMs(60_000L, formal = false, a)
        )
    }

    @Test
    fun totalTimeoutFormalDerivesFromBudgetWithCap() {
        val small = ConversionBudget.assess(480, 854, 150)
        // 小任务不低于调用方默认 5 分钟
        assertEquals(
            300_000L,
            ConversionBudget.totalTimeoutMs(300_000L, formal = true, small)
        )
        val huge = ConversionBudget.assess(4096, 4096, 100_000)
        assertEquals(
            ConversionBudget.MAX_TOTAL_TIMEOUT_MS,
            ConversionBudget.totalTimeoutMs(300_000L, formal = true, huge)
        )
    }

    @Test
    fun stallTimeoutFormalVsShort() {
        assertEquals(
            ConversionBudget.FORMAL_STALL_TIMEOUT_MS,
            ConversionBudget.stallTimeoutMs(formal = true, totalTimeoutMs = 600_000L)
        )
        assertEquals(
            ConversionBudget.SHORT_STALL_TIMEOUT_MS,
            ConversionBudget.stallTimeoutMs(formal = false, totalTimeoutMs = 60_000L)
        )
        // 停滞阈值不超过总超时
        assertEquals(
            10_000L,
            ConversionBudget.stallTimeoutMs(formal = true, totalTimeoutMs = 10_000L)
        )
    }

    @Test
    fun effectiveThreadsReservesCoreForGifski() {
        assertEquals(4, ConversionBudget.effectiveThreads(4, cores = 8))
        assertEquals(3, ConversionBudget.effectiveThreads(8, cores = 4))
        assertEquals(1, ConversionBudget.effectiveThreads(4, cores = 1))
        assertEquals(1, ConversionBudget.effectiveThreads(0, cores = 8))
        assertEquals(7, ConversionBudget.effectiveThreads(8, cores = 8))
    }

    @Test
    fun cappedFpsCapsManualAboveSource() {
        assertEquals(30, ConversionBudget.cappedFps(60, 30f))
        assertEquals(24, ConversionBudget.cappedFps(24, 30f))
        assertEquals(24, ConversionBudget.cappedFps(60, 23.976f))
        // 源帧率未知不封顶
        assertEquals(60, ConversionBudget.cappedFps(60, null))
        assertEquals(60, ConversionBudget.cappedFps(60, Float.NaN))
    }

    @Test
    fun estimatedOutputHeightScalesByVisibleAspect() {
        assertEquals(1138, ConversionBudget.estimatedOutputHeight(640, 720, 1280))
        // 源尺寸未知 AUTO 按竖屏 9:16 保守估（480*16/9=853→偶数 852），
        // 不再 1:1 漏拦竖屏；显式宽高比按该比例估
        assertEquals(852, ConversionBudget.estimatedOutputHeight(480, null, null))
        assertEquals(
            270,
            ConversionBudget.estimatedOutputHeight(
                480, null, null,
                com.example.gifconverter.config.AppConfig.FFmpegConfig
                    .AspectRatio.RATIO_16_9
            )
        )
        assertEquals(2, ConversionBudget.estimatedOutputHeight(2, 4096, 16))
        assertEquals(0, ConversionBudget.estimatedOutputHeight(0, 720, 1280))
    }
}
