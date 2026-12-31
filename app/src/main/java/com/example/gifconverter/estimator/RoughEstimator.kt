package com.example.gifconverter.estimator

import android.content.Context
import android.net.Uri
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import java.util.Locale

// 阶段6下半自 MainActivity 迁出（只搬不改语义）：即时粗估与大小格式化。
/**
 * 即时粗估输出体积（校准公式见 SampleEstimator.roughEstimateBytes）：
 * 帧数 = 生效帧率 × 片段总时长，speed 不计入（只改播放帧间隔），
 * autoFps 计入源帧率整除后的生效值。阻塞 IO，须在 IO 线程调用。
 */
internal fun estimateGifSizeBlocking(
    context: Context,
    logger: Logger,
    uri: Uri,
    ffmpegConfig: AppConfig.FFmpegConfig,
    gifskiConfig: AppConfig.GifskiConfig,
    durationMs: Long
): Long {
    var srcWidth = 0
    var srcHeight = 0
    val retriever = android.media.MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        srcWidth = retriever.extractMetadata(
            android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
        )?.toIntOrNull() ?: 0
        srcHeight = retriever.extractMetadata(
            android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
        )?.toIntOrNull() ?: 0
        // 元数据宽高是编码尺寸，90/270 度旋转时换算成显示尺寸，
        // 与 MediaProcessor 的源宽上限口径一致
        val rotation = retriever.extractMetadata(
            android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
        )?.toIntOrNull() ?: 0
        if (rotation % 180 != 0) {
            val tmp = srcWidth; srcWidth = srcHeight; srcHeight = tmp
        }
    } catch (e: Exception) {
        logger.w("MainActivity", "读取视频尺寸失败，按 16:9 估算", e)
    } finally {
        runCatching { retriever.release() }
    }

    // 输出宽度与转换链路共用同一解析：设置宽度为最大输出宽度，
    // 不超过裁剪后源可见宽度（小源不放大），原视频分辨率模式按源宽
    val widthResolution = AppConfig.resolveOutputWidth(
        ffmpegConfig,
        srcWidth.takeIf { it > 0 },
        srcHeight.takeIf { it > 0 }
    )
    val outWidth = widthResolution.effectiveWidth
    val visibleW = widthResolution.visibleSourceWidth ?: 0
    val visibleH = widthResolution.visibleSourceHeight ?: 0
    val ratio = if (visibleW > 0 && visibleH > 0) {
        visibleW.toFloat() / visibleH
    } else when (ffmpegConfig.aspectRatio) {
        AppConfig.FFmpegConfig.AspectRatio.AUTO ->
            if (srcWidth > 0 && srcHeight > 0) srcWidth.toFloat() / srcHeight else 16f / 9f
        AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9 -> 16f / 9f
        AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 -> 4f / 3f
        AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 -> 1f
        AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 -> 9f / 16f
        AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 -> 3f / 4f
    }
    val outHeight = (outWidth / ratio).toInt().coerceAtLeast(1)
    // 手动帧率也要封顶源帧率（与转换入口一致），故无条件读源帧率
    val sourceFps = readSourceFps(context, logger, uri)
    val effectiveFps = SampleEstimator.effectiveFps(ffmpegConfig, sourceFps)
    val frameCount = SampleEstimator.frameCount(durationMs, effectiveFps)
    return SampleEstimator.roughEstimateBytes(outWidth, outHeight, frameCount, gifskiConfig)
}

/**
 * 读取源帧率（粗估 autoFps 用）：优先 MediaExtractor 轨道格式，
 * 其次捕获帧率元数据，与 MediaProcessor 转换入口口径一致。
 * 阻塞 IO，须在 IO 线程调用；读不到返回 null（回退默认帧率）。
 */
private fun readSourceFps(context: Context, logger: Logger, uri: Uri): Float? {
    val extractor = android.media.MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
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
        logger.w("MainActivity", "MediaExtractor 读取源帧率失败，尝试元数据", e)
    } finally {
        runCatching { extractor.release() }
    }
    val retriever = android.media.MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        retriever.extractMetadata(
            android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
        )?.toFloatOrNull()?.takeIf { it > 0f }
    } catch (e: Exception) {
        logger.w("MainActivity", "读取源帧率失败，回退默认帧率", e)
        null
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}


