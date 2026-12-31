package com.example.gifconverter.processor

import kotlin.math.ceil

/**
 * 转换预算（重构阶段2，重要①）：像素×帧数估算、超时推导、线程总预算
 * 与手动帧率封顶的纯逻辑，单测钉住阈值。
 *
 * 背景：旧版无预算+固定 5 分钟超时，原分辨率竖屏长片闷头转数分钟后
 * 被杀且无事前提示。现超硬预算在转换前明确报错并给降档建议（不静默
 * 改参数，由用户改设置后重试）；总超时按预算推导放宽，另加停滞检测
 * （长时间无进度/无数据才杀），挂死不再等满总超时。
 */
object ConversionBudget {

    /** 警告阈值（像素·帧）：超过只记日志提示可能较慢 */
    const val WARN_PIXEL_FRAMES = 1_200_000_000L

    /** 硬预算（像素·帧）：超过在转换前拦截并提示降档 */
    const val MAX_PIXEL_FRAMES = 2_500_000_000L

    /** 吞吐估算（像素·帧/秒）：按真机极致预设约 11M/s 保守取 6M/s */
    const val PIXEL_FRAMES_PER_SECOND = 6_000_000L

    /** 正式转换总超时上限 */
    const val MAX_TOTAL_TIMEOUT_MS = 30 * 60 * 1000L

    /** 正式转换停滞阈值：无进度/无管道数据超过此时长判定挂死 */
    const val FORMAL_STALL_TIMEOUT_MS = 90_000L

    /** 抽样等短任务停滞阈值 */
    const val SHORT_STALL_TIMEOUT_MS = 30_000L

    enum class Verdict { OK, WARN, OVER }

    data class Assessment(
        val pixelFrames: Long,
        val estimatedSeconds: Long,
        val verdict: Verdict
    )

    fun assess(outputWidth: Int, outputHeight: Int, frames: Long): Assessment {
        val pixelFrames = if (outputWidth > 0 && outputHeight > 0 && frames > 0) {
            outputWidth.toLong() * outputHeight.toLong() * frames
        } else {
            0L
        }
        val verdict = when {
            pixelFrames > MAX_PIXEL_FRAMES -> Verdict.OVER
            pixelFrames > WARN_PIXEL_FRAMES -> Verdict.WARN
            else -> Verdict.OK
        }
        return Assessment(
            pixelFrames = pixelFrames,
            estimatedSeconds = if (pixelFrames > 0) {
                ceil(pixelFrames.toDouble() / PIXEL_FRAMES_PER_SECOND).toLong()
            } else {
                0L
            },
            verdict = verdict
        )
    }

    /** 超预算报错文案：给具体数值与降档路径，不静默改参数 */
    fun overBudgetMessage(
        outputWidth: Int,
        outputHeight: Int,
        frames: Long,
        assessment: Assessment
    ): String =
        "转换量过大：输出 ${outputWidth}x$outputHeight、约 $frames 帧" +
            "（预计 ${assessment.estimatedSeconds} 秒以上），已超过预算上限。" +
            "请降低最大输出宽度或帧率、缩短片段后重试"

    /**
     * 总超时推导：短任务（抽样）尊重调用方上限；正式转换取
     * max(调用方默认, 预计耗时+2 分钟余量)，封顶 [MAX_TOTAL_TIMEOUT_MS]。
     */
    fun totalTimeoutMs(
        callerTimeoutMs: Long,
        formal: Boolean,
        assessment: Assessment
    ): Long {
        if (!formal) return callerTimeoutMs
        // 余量比例式：模型不计源解码/滤镜/gifski 质量档，取预计×1.5+2 分钟
        val derived = assessment.estimatedSeconds * 1500L + 120_000L
        return maxOf(callerTimeoutMs, derived).coerceAtMost(MAX_TOTAL_TIMEOUT_MS)
    }

    fun stallTimeoutMs(formal: Boolean, totalTimeoutMs: Long): Long {
        val stall = if (formal) FORMAL_STALL_TIMEOUT_MS else SHORT_STALL_TIMEOUT_MS
        return minOf(stall, totalTimeoutMs)
    }

    /**
     * 线程总预算：FFmpeg 滤镜线程不超过核数-1（给 Gifski 与系统留一核），
     * 不超过用户设置，不低于 1。Gifski 无线程参数可传，靠预留核数避抢。
     */
    fun effectiveThreads(configThreads: Int, cores: Int): Int {
        val budget = (cores - 1).coerceAtLeast(1)
        return configThreads.coerceIn(1, 8).coerceAtMost(budget)
    }

    /**
     * 手动帧率封顶源帧率：高于源帧率只会复制帧涨体积。
     * 源帧率未知时不封顶。返回生效帧率（向上取整源帧率）。
     */
    fun cappedFps(configFps: Int, sourceFps: Float?): Int {
        if (sourceFps == null || !sourceFps.isFinite() || sourceFps <= 0f) {
            return configFps
        }
        val cap = ceil(sourceFps.toDouble()).toInt().coerceAtLeast(1)
        return minOf(configFps, cap)
    }

    /** 输出高度估算：按裁剪后可见尺寸等比缩放，向下对齐偶数至少 2 */
    fun estimatedOutputHeight(
        outputWidth: Int,
        visibleWidth: Int?,
        visibleHeight: Int?
    ): Int {
        if (outputWidth <= 0) return 0
        if (visibleWidth == null || visibleHeight == null ||
            visibleWidth <= 0 || visibleHeight <= 0
        ) {
            // 源尺寸未知时按 1:1 保守估算（只影响预算判定，不影响实际输出）
            return outputWidth
        }
        val height = kotlin.math.round(
            outputWidth.toDouble() * visibleHeight / visibleWidth
        ).toInt()
        return (height and 1.inv()).coerceAtLeast(2)
    }
}
