package com.example.gifconverter.processor

import com.example.gifconverter.Logger

/**
 * 源视频探测层（重构阶段2 自 MediaProcessor 迁出）：
 * 显示尺寸（按旋转换算）与源帧率，读不到返回 null 由调用方兜底。
 */
object SourceProbe {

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
            retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
            )?.toFloatOrNull()?.takeIf { it > 0f }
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
