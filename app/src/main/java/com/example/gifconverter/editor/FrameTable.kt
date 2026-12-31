package com.example.gifconverter.editor

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.example.gifconverter.Logger
import kotlinx.coroutines.CancellationException

/**
 * 帧表：源视频帧起始时间（毫秒，升序）+ 平均帧时长，负责
 * 吸附/步进/帧号估算的纯逻辑（底层吸附/步进算法在 TimelineLogic）。
 * 异步扫描与 Activity 生命周期分离：[loadTimestamps] 为阻塞 IO，
 * 调用方在 IO 线程执行并以 isActiveCheck 响应取消。
 */
class FrameTable {

    var timestampsMs: LongArray = LongArray(0)
    var frameDurationMs: Long = 33L

    val isLoaded: Boolean get() = timestampsMs.isNotEmpty()

    /** 源时间 → 最近的帧起始时间（表外按平均帧时长外推，不拉回截断点）。 */
    fun snapSource(sourceMs: Long): Long =
        snapSourceToFrameMs(timestampsMs, sourceMs, frameDurationMs)

    /** 合成时间 → 对齐到所在片段内真实帧的合成时间。 */
    fun snapComposition(segments: List<VideoSegment>, compositionMs: Long): Long {
        if (segments.isEmpty()) return compositionMs
        var acc = 0L
        for ((index, segment) in segments.withIndex()) {
            val length = segment.endTime - segment.startTime
            if (compositionMs < acc + length || index == segments.lastIndex) {
                val offset = (compositionMs - acc).coerceIn(0L, length)
                val sourceMs = segment.startTime + offset
                val snappedSource = snapSource(sourceMs)
                    .coerceIn(segment.startTime, segment.endTime)
                return acc + (snappedSource - segment.startTime)
            }
            acc += length
        }
        return compositionMs
    }

    /** 距 sourceMs 最近的帧下标（表空返回 0）。 */
    fun nearestIndex(sourceMs: Long): Int {
        val frames = timestampsMs
        if (frames.isEmpty()) return 0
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
     * 源帧时间落在某个片段内时返回其合成位置，否则 null。
     * 片段区间为 [start, end)：恰等于 end 的帧是片段外第一帧，
     * 归后一片段（与 compositionToSegment 边界口径一致），
     * 不再被前一片段以 <= 吞掉导致步进停在已删/界外帧上。
     */
    fun compositionOfSourceFrame(
        segments: List<VideoSegment>,
        sourceMs: Long
    ): Long? {
        var acc = 0L
        for (segment in segments) {
            if (sourceMs >= segment.startTime && sourceMs < segment.endTime) {
                return acc + (sourceMs - segment.startTime)
            }
            acc += segment.endTime - segment.startTime
        }
        return null
    }

    /**
     * 单帧步进目标合成位置：表内走真实帧时间戳，表外按平均帧时长
     * 外推；跨被删除区间继续步进直到落回保留片段或越出源时长。
     * 无可达目标（已在首/末帧）返回 null。
     */
    fun stepTargetComposition(
        segments: List<VideoSegment>,
        compositionMs: Long,
        direction: Int,
        videoDurationMs: Long,
        compositionToSource: (Long) -> Long
    ): Long? {
        if (segments.isEmpty() || direction == 0) return null
        var candidateSource = compositionToSource(compositionMs)
        var guard = 0
        while (guard++ < 1_000_000) {
            val previousSource = candidateSource
            candidateSource = stepSourceFrameMs(
                timestampsMs, candidateSource, direction, frameDurationMs
            )
            if (candidateSource == previousSource) return null
            if (candidateSource < 0L || candidateSource > videoDurationMs) {
                return null
            }
            compositionOfSourceFrame(segments, candidateSource)?.let { return it }
        }
        return null
    }

    /** 帧信息文案：表内 "帧 n/total"，表外估算帧号不报假总数，表空为空串。 */
    fun frameInfoText(sourceMs: Long): String {
        val frames = timestampsMs
        if (frames.isEmpty()) return ""
        return if (sourceMs > frames.last()) {
            val estimated = frames.size +
                (sourceMs - frames.last()) / frameDurationMs.coerceAtLeast(1L)
            "帧 ~$estimated"
        } else {
            "帧 ${nearestIndex(sourceMs) + 1}/${frames.size}"
        }
    }

    /** 视频元数据探测结果：时长 + 推导的单帧时长。 */
    data class VideoInfo(val durationMs: Long, val frameDurationMs: Long)

    companion object {
        const val MAX_FRAME_SAMPLES = 120_000

        /** 播放帧率判定（纯函数）：帧数推导优先，捕获帧率仅 <=60 采信。 */
        fun resolveFrameRate(
            frameCountRate: Float?,
            captureRate: Float?
        ): Float? = when {
            frameCountRate != null && frameCountRate.isFinite() &&
                frameCountRate > 0f -> frameCountRate
            captureRate != null && captureRate.isFinite() &&
                captureRate > 0f && captureRate <= 60f -> captureRate
            else -> null
        }

        /**
         * 阻塞探测时长与帧率（IO 线程调用）：时长读不到抛
         * IllegalStateException，绝不伪造时长；帧率优先 capture
         * framerate，其次总帧数/时长，都没有回退 33ms。
         */
        fun probeVideoInfo(context: Context, uri: Uri): VideoInfo {
            var retriever: MediaMetadataRetriever? = null
            try {
                retriever = MediaMetadataRetriever()
                retriever.setDataSource(context, uri)
                val durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L
                if (durationMs <= 0L) {
                    throw IllegalStateException("无法读取视频时长")
                }
                // 帧率判定（阶段6 G14b）：总帧数/时长是播放帧率，优先；
                // 捕获帧率是拍摄速率，慢动作可达 240fps 而播放只有
                // 30fps，只在 <=60（普通视频拍摄=播放）时作回退，
                // 否则误判帧时长、步进/吸附全错位
                val frameCountRate = if (android.os.Build.VERSION.SDK_INT >=
                    android.os.Build.VERSION_CODES.P
                ) {
                    retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT
                    )?.toFloatOrNull()
                        ?.let { it * 1000f / durationMs }
                        ?.takeIf { it > 0f && it <= 240f }
                } else {
                    null
                }
                val capturedRate =
                    if (frameCountRate == null &&
                        android.os.Build.VERSION.SDK_INT >=
                        android.os.Build.VERSION_CODES.N
                    ) {
                        retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
                        )?.toFloatOrNull()?.takeIf { it > 0f && it <= 60f }
                    } else {
                        null
                    }
                val frameRate = resolveFrameRate(frameCountRate, capturedRate)
                val frameDuration = if (frameRate != null) {
                    (1000f / frameRate).toLong().coerceIn(4L, 100L)
                } else {
                    33L
                }
                return VideoInfo(durationMs, frameDuration)
            } finally {
                try {
                    retriever?.release()
                } catch (e: Exception) {
                    // 忽略释放时的异常
                }
            }
        }

        /**
         * 读取视频轨道每一帧的 PTS，转成相对视频开头的毫秒时间戳（升序）。
         * 长视频按预计帧数稀疏采样覆盖全长（见 frameSampleStride）；
         * 阻塞 IO，须在后台线程调用；取消经 [isActiveCheck] 在扫描
         * 边界检查并抛 CancellationException，不吞。
         */
        fun loadTimestamps(
            context: Context,
            uri: Uri,
            frameDurationMs: Long,
            logger: Logger,
            isActiveCheck: () -> Boolean = { true }
        ): LongArray {
            val extractor = android.media.MediaExtractor()
            return try {
                extractor.setDataSource(context, uri, null)
                var videoTrack = -1
                for (i in 0 until extractor.trackCount) {
                    val mime = extractor.getTrackFormat(i)
                        .getString(android.media.MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        videoTrack = i
                        break
                    }
                }
                if (videoTrack < 0) return LongArray(0)
                extractor.selectTrack(videoTrack)

                val format = extractor.getTrackFormat(videoTrack)
                val durationUs = if (format.containsKey(
                        android.media.MediaFormat.KEY_DURATION
                    )
                ) {
                    format.getLong(android.media.MediaFormat.KEY_DURATION)
                } else {
                    0L
                }
                val formatFps = if (format.containsKey(
                        android.media.MediaFormat.KEY_FRAME_RATE
                    )
                ) {
                    format.getInteger(android.media.MediaFormat.KEY_FRAME_RATE)
                } else {
                    0
                }
                val expectedFrames = when {
                    durationUs > 0 && formatFps > 0 ->
                        durationUs / 1_000_000L * formatFps
                    durationUs > 0 && frameDurationMs > 0 ->
                        durationUs / 1000L / frameDurationMs
                    else -> 0L
                }
                val stride = frameSampleStride(expectedFrames, MAX_FRAME_SAMPLES)

                // 基准取全部样本的最小 PTS，而非解码序首样本——B 帧时
                // 首样本 PTS 不是最小值，以它为基准会让部分帧时间为负。
                val rawPtsUs = ArrayList<Long>()
                var sampleIndex = 0L
                while (rawPtsUs.size < MAX_FRAME_SAMPLES) {
                    if (sampleIndex % 1024L == 0L && !isActiveCheck()) {
                        throw CancellationException("帧表扫描已取消")
                    }
                    val ptsUs = extractor.sampleTime
                    if (ptsUs < 0) break
                    if (sampleIndex % stride == 0L) {
                        rawPtsUs.add(ptsUs)
                    }
                    sampleIndex++
                    if (!extractor.advance()) break
                }
                if (stride > 1) {
                    logger.i(
                        "VideoEditorActivity",
                        "帧表稀疏采样: 步长=$stride 预计帧数=$expectedFrames " +
                            "保留=${rawPtsUs.size} 扫描=$sampleIndex"
                    )
                }
                if (rawPtsUs.isEmpty()) return LongArray(0)
                val basePtsUs = rawPtsUs.minOrNull() ?: 0L
                val result = LongArray(rawPtsUs.size) { i ->
                    (rawPtsUs[i] - basePtsUs) / 1000L
                }
                result.sort()
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w("VideoEditorActivity", "读取帧时间戳失败，退回平均帧率", e)
                LongArray(0)
            } finally {
                runCatching { extractor.release() }
            }
        }
    }
}
