package com.example.gifconverter.estimator

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 转换前体积预估的纯函数集合（无 Android 依赖，可单测）：
 * - 抽样窗口规划：在片段拼接后的时间轴上取 25%/50%/75% 三处窗口，
 *   抗内容不均；极短片整片作样本，结果基本确切；
 * - 外推：扣除 GIF 固定开销后按帧外推再加回；
 * - 即时粗估：按真机数据校准的每像素每帧系数分档；
 * - 预估缓存键：选片+片段+全部转换参数，任一变化即失效。
 *
 * 帧数口径：帧数只由生效帧率 × 片段总时长决定。播放速度 speed
 * 只改变 GIF 帧间隔（时间轴），不改变采样帧数，绝不计入帧数；
 * autoFps（极致画质）开启时生效帧率按源帧率整除选取，
 * 与 MediaProcessor 转换入口的解析一致。
 */
object SampleEstimator {

    /** 单个抽样窗口时长（毫秒），三窗口合计约 2.1 秒 */
    const val WINDOW_MS = 700L

    /** 总时长不超过此值时整片作样本（毫秒），结果基本确切 */
    const val EXACT_TOTAL_MS = 2400L

    /**
     * GIF 固定开销估算（字节）：文件头 6 + 逻辑屏幕描述符 7 +
     * 全局调色板至多 768 + NETSCAPE 循环扩展 19 + 尾字节 1 ≈ 801。
     * 每帧的局部调色板属逐帧成本，已含在按帧外推里，不在此扣除。
     */
    const val FIXED_OVERHEAD_BYTES = 801L

    /** 抽样规划：窗口为源视频时间轴上的区间（毫秒），exact 表示整片样本 */
    data class SamplePlan(
        val windows: List<TimeRange>,
        val exact: Boolean
    ) {
        val sampleDurationMs: Long get() = windows.sumOf { it.end - it.start }
    }

    /**
     * 规划抽样窗口。segments 为用户选定片段（源时间轴毫秒，未排序/重叠
     * 均可，内部归一化）；窗口中心取拼接时间轴的 25%/50%/75% 处，
     * 映射回源时间轴，窗口不跨片段边界（不采未选内容），
     * 所在片段短于窗口时取整个片段；重叠窗口合并。
     */
    fun planWindows(segments: List<TimeRange>): SamplePlan {
        val normalized = normalize(segments)
        val totalMs = normalized.sumOf { it.end - it.start }
        if (normalized.isEmpty() || totalMs <= 0L) {
            return SamplePlan(emptyList(), exact = false)
        }
        if (totalMs <= EXACT_TOTAL_MS) {
            return SamplePlan(normalized, exact = true)
        }
        val windows = listOf(0.25, 0.5, 0.75).map { fraction ->
            val centerOnTimeline = (totalMs * fraction).toLong()
            windowAt(normalized, centerOnTimeline)
        }
        return SamplePlan(normalize(windows), exact = false)
    }

    /** 在拼接时间轴 offsetMs 处取一个窗口，映射回源时间轴并钳在所在片段内 */
    private fun windowAt(segments: List<TimeRange>, offsetMs: Long): TimeRange {
        var remaining = offsetMs
        for (segment in segments) {
            val length = segment.end - segment.start
            if (remaining < length || segment === segments.last()) {
                val center = segment.start + remaining.coerceIn(0L, length)
                if (length <= WINDOW_MS) {
                    return TimeRange(segment.start, segment.end)
                }
                val start = (center - WINDOW_MS / 2)
                    .coerceIn(segment.start, segment.end - WINDOW_MS)
                return TimeRange(start, start + WINDOW_MS)
            }
            remaining -= length
        }
        // segments 非空时不可达，防御性回退
        val last = segments.last()
        return TimeRange(last.start, last.end)
    }

    /** 片段归一化：钳负值、丢空段、排序、合并重叠/相邻，不改入参对象 */
    private fun normalize(raw: List<TimeRange>): List<TimeRange> {
        val cleaned = raw.mapNotNull { segment ->
            val start = segment.start.coerceAtLeast(0L)
            val end = segment.end.coerceAtLeast(0L)
            if (end > start) TimeRange(start, end) else null
        }.sortedBy { it.start }
        val merged = mutableListOf<TimeRange>()
        for (segment in cleaned) {
            val last = merged.lastOrNull()
            if (last != null && segment.start <= last.end) {
                if (segment.end > last.end) last.end = segment.end
            } else {
                merged.add(TimeRange(segment.start, segment.end))
            }
        }
        return merged
    }

    /** 生效帧率：autoFps 时按源帧率整除选取（与转换入口一致），否则用设置帧率 */
    fun effectiveFps(config: AppConfig.FFmpegConfig, sourceFps: Float?): Int =
        if (config.autoFpsFromSource) {
            AppConfig.divisorFps(sourceFps)
        } else {
            // 与转换入口一致：手动帧率封顶源帧率，预估帧数不虚高
            com.example.gifconverter.processor.ConversionBudget
                .cappedFps(config.fps, sourceFps)
        }

    /**
     * 逐片段帧数求和（阶段2 口径统一）：每片段独立按 fps 抽帧取整，
     * 与命令构造逐片段 fps 滤镜一致；总时长一次取整会逐窗多算 0~1 帧。
     */
    fun frameCountForSegments(segments: List<TimeRange>, fps: Int): Long =
        com.example.gifconverter.processor.FfmpegCommandBuilder
            .expectedFrameCount(segments, fps)

    /** 帧数 = 生效帧率 × 时长，四舍五入至少 1 帧；speed 不参与 */
    fun frameCount(durationMs: Long, fps: Int): Long {
        if (durationMs <= 0L || fps <= 0) return 0L
        return (durationMs.toDouble() * fps / 1000.0).roundToLong().coerceAtLeast(1L)
    }

    /**
     * 按样本外推预计字节数：先扣固定开销、按帧外推、再加回，
     * 避免短样本把文件头/调色板重复放大。样本帧数或总帧数无效时
     * 回退样本字节数本身；总帧数不超过样本帧数时不缩小样本值。
     */
    fun extrapolateBytes(
        sampleBytes: Long,
        sampleFrames: Long,
        totalFrames: Long,
        fixedOverheadBytes: Long = FIXED_OVERHEAD_BYTES
    ): Long {
        if (sampleBytes <= 0L) return 0L
        if (sampleFrames <= 0L || totalFrames <= sampleFrames) return sampleBytes
        val overhead = fixedOverheadBytes.coerceIn(0L, sampleBytes / 2)
        val perFrame = (sampleBytes - overhead).toDouble() / sampleFrames
        return (overhead + perFrame * totalFrames).roundToLong().coerceAtLeast(1L)
    }

    /**
     * 即时粗估字节数（不真转，供选片后即时显示）。
     * 系数按真机数据校准：quality=100、motion=100、lossy=100 时
     * 三次实测为 0.64 / 0.45 / 0.52 B/px/帧，取中位约 0.54；
     * 质量降低按幂次回落，有损越强、运动质量越低体积越小。
     * 内容相关性很强，只能作量级参考，文案须标注粗估。
     */
    fun roughEstimateBytes(
        outWidth: Int,
        outHeight: Int,
        totalFrames: Long,
        gifski: AppConfig.GifskiConfig
    ): Long {
        if (outWidth <= 0 || outHeight <= 0 || totalFrames <= 0L) return 0L
        val quality = gifski.quality.coerceIn(1, 100) / 100.0
        val lossy = gifski.lossyQuality.coerceIn(0, 100) / 100.0
        val motion = gifski.motionQuality.coerceIn(1, 100) / 100.0
        val bytesPerPixelFrame = (0.08 + 0.46 * quality.pow(1.5)) *
            (0.55 + 0.45 * lossy) *
            (0.85 + 0.15 * motion)
        val bytes = outWidth.toDouble() * outHeight * totalFrames * bytesPerPixelFrame
        return bytes.roundToLong().coerceAtLeast(1L)
    }

    /**
     * 预估缓存键：选片标识 + 片段 + 全部转换参数（含裁剪与 speed）。
     * 配置为 data class，toString 含全部字段（含嵌套滤镜），
     * 任一参数变化键即变化，旧预估自动失效。
     */
    fun cacheKey(
        sourceId: String,
        segments: List<TimeRange>,
        ffmpeg: AppConfig.FFmpegConfig,
        gifski: AppConfig.GifskiConfig,
        textOverlay: TextOverlayConfig? = null,
        // 源文件指纹（大小:mtime，阶段6 G4）：同 URI 内容被替换后
        // 旧抽样结果失效，不再只认 URI 字符串
        sourceFingerprint: String = ""
    ): String {
        val segmentPart = segments.joinToString(",") { "${it.start}-${it.end}" }
        // 文字参数纳入键：改文字/颜色/字号/位置后旧抽样结果自动失效
        val textPart = textOverlay?.cacheKeyPart() ?: ""
        return "$sourceId@$sourceFingerprint|$segmentPart|$ffmpeg|$gifski|$textPart"
    }

    /** 单条内存缓存：只保留最近一次抽样结果，键不符即视为失效 */
    class EstimateCache {
        private var key: String? = null
        private var bytes: Long = 0L
        private var exact: Boolean = false

        fun get(key: String): Pair<Long, Boolean>? =
            if (this.key == key && bytes > 0L) bytes to exact else null

        fun put(key: String, bytes: Long, exact: Boolean) {
            this.key = key
            this.bytes = bytes
            this.exact = exact
        }

        fun clear() {
            key = null
            bytes = 0L
            exact = false
        }
    }
}
