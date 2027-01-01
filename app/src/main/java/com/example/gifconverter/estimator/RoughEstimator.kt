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
    // 一次探测尺寸+帧率（阶段6 S5，旧版 retriever 与 readSourceFps
    // 各开一次）；显示尺寸已按旋转换算，与转换源宽上限同口径
    val probe = com.example.gifconverter.processor.SourceProbe.probeUri(
        context, uri, logger
    )
    val srcWidth = probe.displayWidth ?: 0
    val srcHeight = probe.displayHeight ?: 0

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
    // 手动帧率也要封顶源帧率（与转换入口一致），源帧率来自同一次探测
    val sourceFps = probe.sourceFps
    val effectiveFps = SampleEstimator.effectiveFps(ffmpegConfig, sourceFps)
    val frameCount = SampleEstimator.frameCount(durationMs, effectiveFps)
    return SampleEstimator.roughEstimateBytes(
        outWidth, outHeight, frameCount, gifskiConfig, ffmpegConfig
    )
}

internal fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}


