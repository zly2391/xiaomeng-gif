package com.example.gifconverter.editor

/**
 * 时间线拖动（scrubbing）会话状态机，纯逻辑可单测。
 *
 * 与 ExoPlayer scrubbing mode 的对应关系：
 * - [start] 返回 true 时调用方应 setScrubbingModeEnabled(true)；
 * - 拖动中每次 seek 前 [recordSeek]，仅会话活跃时计数；
 * - [finish] 返回是否应恢复播放，调用方应先做最终精确 seek，
 *   再 setScrubbingModeEnabled(false)；
 * - [cancel] 用于旋转/退出/播放器释放等异常路径，只关会话不恢复播放。
 *
 * 重复 start/finish 幂等，避免双指缩放等手势路径重复开关 scrubbing。
 */
class ScrubSession {

    var isActive: Boolean = false
        private set

    var wasPlayingBeforeDrag: Boolean = false
        private set

    var seekCount: Int = 0
        private set

    /** 开始拖动。已在拖动中返回 false（不重复开 scrubbing、不覆盖播放状态）。 */
    fun start(wasPlaying: Boolean): Boolean {
        if (isActive) return false
        isActive = true
        wasPlayingBeforeDrag = wasPlaying
        seekCount = 0
        return true
    }

    /** 记录一次拖动中 seek。会话不活跃返回 false，调用方不应 seek。 */
    fun recordSeek(): Boolean {
        if (!isActive) return false
        seekCount++
        return true
    }

    /**
     * 正常结束拖动。返回拖动前是否在播（松手后应否恢复播放）；
     * 会话本就不活跃时返回 false。
     */
    fun finish(): Boolean {
        if (!isActive) return false
        isActive = false
        return wasPlayingBeforeDrag
    }

    /** 异常取消（旋转/退出/释放播放器）：关会话，不恢复播放。 */
    fun cancel() {
        isActive = false
        wasPlayingBeforeDrag = false
    }
}

/**
 * 按时间线缩放计算 scrubbing 的 fractional seek tolerance。
 *
 * 官方建议以 2dp 触摸容差为基准：容差占媒体时长的比例 =
 * 容差像素 / scrubber 宽度像素（scrubber 全宽映射整个时长时）。
 * 本时间线可缩放，宽度映射的是可见窗口而非全长，故先把 2dp
 * 换算成时间（容差像素 / pixelsPerMs），再除以合成总时长。
 *
 * 返回 null 表示参数无效，调用方应保持播放器级 SeekParameters（精确 seek）。
 * 结果钳制到 [0, MAX_FRACTION]，避免极端缩放下容差过大跳帧。
 */
fun scrubbingFractionalTolerance(
    toleranceDp: Double,
    density: Float,
    pixelsPerMs: Float,
    compositionDurationMs: Long
): Double? {
    if (toleranceDp <= 0.0 || density <= 0f || pixelsPerMs <= 0f ||
        compositionDurationMs <= 0L
    ) {
        return null
    }
    val toleranceMs = toleranceDp * density / pixelsPerMs
    val fraction = toleranceMs / compositionDurationMs
    if (!fraction.isFinite() || fraction <= 0.0) return null
    return fraction.coerceAtMost(MAX_SCRUBBING_TOLERANCE_FRACTION)
}

/** 容差比例上限：再大就会明显跳过目标帧附近内容。 */
const val MAX_SCRUBBING_TOLERANCE_FRACTION = 0.05

/** 官方推荐的触摸容差（dp），与 ProgressSlider 默认一致。 */
const val SCRUBBING_TOLERANCE_DP = 2.0
