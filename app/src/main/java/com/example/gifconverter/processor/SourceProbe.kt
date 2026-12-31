package com.example.gifconverter.processor

import com.example.gifconverter.Logger

/**
 * 源视频探测层（重构阶段2 自 MediaProcessor 迁出）：
 * 显示尺寸（按旋转换算）与源帧率，读不到返回 null 由调用方兜底。
 */
object SourceProbe {

    /**
     * 源帧率判定（纯函数，阶段6 G14b）：轨道帧率优先；捕获帧率
     * （CAPTURE_FRAMERATE）是相机拍摄速率，慢动作视频可达 240fps
     * 而播放帧率只有 30fps，直接当源帧率会误判。无轨道帧率时
     * 捕获帧率只在 <=60 时采信（普通视频拍摄=播放），更高视为
     * 慢动作捕获速率、不可靠，返回 null 走默认回退。
     */
    fun resolveSourceFps(trackFps: Float?, captureFps: Float?): Float? {
        if (trackFps != null && trackFps.isFinite() && trackFps > 0f) {
            return trackFps
        }
        if (captureFps != null && captureFps.isFinite() &&
            captureFps > 0f && captureFps <= 60f
        ) {
            return captureFps
        }
        return null
    }

    /**
     * 读取源视频显示尺寸：元数据宽高是编码尺寸，90/270 度旋转时与
     * FFmpeg 自动旋转后的画面宽高互换，这里按旋转角换算成显示尺寸，
     * 否则竖拍视频的源宽上限会算错。读不到返回 null（回退设置宽度）。
     */
    fun readSourceVideoSize(inputPath: String, logger: Logger): Pair<Int, Int>? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(inputPath)
            val w = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull() ?: return null
            val h = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull() ?: return null
            if (w <= 0 || h <= 0) {
                null
            } else {
                val rotation = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                )?.toIntOrNull() ?: 0
                if (rotation % 180 != 0) h to w else w to h
            }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "读取源视频尺寸失败，回退到设置宽度", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 读取源视频帧率：优先 MediaExtractor 轨道格式的 KEY_FRAME_RATE，
     * 其次 MediaMetadataRetriever 的捕获帧率；都读不到返回 null（回退 15）。
     */
    /** 读取源帧率（抽样预估算总帧数用，与转换入口 autoFps 解析同一口径） */
    fun readSourceFps(inputPath: String, logger: Logger): Float? {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(inputPath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                if (format.containsKey(android.media.MediaFormat.KEY_FRAME_RATE)) {
                    val fps = format.getInteger(android.media.MediaFormat.KEY_FRAME_RATE)
                    if (fps > 0) return fps.toFloat()
                }
            }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "MediaExtractor 读取源帧率失败，尝试元数据", e)
        } finally {
            runCatching { extractor.release() }
        }
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(inputPath)
            resolveSourceFps(
                trackFps = null,
                captureFps = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
                )?.toFloatOrNull()
            )
        } catch (e: Exception) {
            logger.w("MediaProcessor", "读取源帧率失败，回退默认帧率", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 读取视频时长（毫秒）；读不到返回 0，由调用方兜底或报错。 */
    fun readDurationMs(inputPath: String, logger: Logger): Long {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(inputPath)
            retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            logger.w("MediaProcessor", "读取视频时长失败", e)
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }
}
