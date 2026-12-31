package com.example.gifconverter.processor

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.gifconverter.Logger

/**
 * 源视频探测层（重构阶段2 自 MediaProcessor 迁出，阶段6 S5 合并）：
 * 一次探测返回显示尺寸/时长/帧率（文件版）或再加 MIME/可读/
 * 大小/mtime 指纹（Uri 版），调用方不再各开 retriever 重复探测。
 * 读不到的字段为 null/0，由调用方兜底。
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

    /** 文件探测结果：显示尺寸（旋转换算后）、时长、源帧率。 */
    data class FileProbe(
        val displayWidth: Int?,
        val displayHeight: Int?,
        val durationMs: Long,
        val sourceFps: Float?
    )

    /**
     * Uri 探测结果（选片校验/粗估/缓存键指纹共用一次探测）：
     * [fingerprint] = 大小+mtime，同 Uri 换内容时变化（G4）。
     */
    data class UriProbe(
        val displayWidth: Int?,
        val displayHeight: Int?,
        val durationMs: Long,
        val sourceFps: Float?,
        val mimeType: String?,
        val readable: Boolean,
        val sizeBytes: Long?,
        val lastModifiedMs: Long?
    ) {
        val fingerprint: String
            get() = "${sizeBytes ?: -1}:${lastModifiedMs ?: -1}"
    }

    /**
     * 选片校验（纯函数，阶段6 S15）：MIME 非视频、不可读、时长
     * 读不到/为 0 时返回可直接展示的错误，null 表示可进编辑器。
     * MIME 为 null 但时长可读时放行（部分 provider 不报 MIME，
     * 轨道探测已能读时长说明是可解码媒体）。
     */
    fun validatePickedVideo(
        mimeType: String?,
        readable: Boolean,
        durationMs: Long
    ): String? = when {
        !readable -> "无法读取所选文件，请重新选择"
        mimeType != null && !mimeType.startsWith("video/") ->
            "所选文件不是视频，请重新选择"
        durationMs <= 0L -> "无法读取视频时长，文件可能已损坏或格式不受支持"
        else -> null
    }

    /** 一次探测文件：retriever 取尺寸/旋转/时长/捕获帧率，extractor 取轨道帧率。 */
    fun probeFile(inputPath: String, logger: Logger): FileProbe {
        var width: Int? = null
        var height: Int? = null
        var durationMs = 0L
        var captureFps: Float? = null
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(inputPath)
            val w = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull()
            val h = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull()
            if (w != null && h != null && w > 0 && h > 0) {
                val rotation = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                )?.toIntOrNull() ?: 0
                if (rotation % 180 != 0) {
                    width = h; height = w
                } else {
                    width = w; height = h
                }
            }
            durationMs = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            captureFps = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
            )?.toFloatOrNull()
        } catch (e: Exception) {
            logger.w("MediaProcessor", "源视频探测失败（尺寸/时长回退）", e)
        } finally {
            runCatching { retriever.release() }
        }
        val trackFps = readTrackFps(logger) { extractor ->
            extractor.setDataSource(inputPath)
        }
        return FileProbe(
            displayWidth = width,
            displayHeight = height,
            durationMs = durationMs,
            sourceFps = resolveSourceFps(trackFps, captureFps)
        )
    }

    /** 一次探测 Uri：元数据+轨道帧率+MIME+可读+大小/mtime。阻塞 IO。 */
    fun probeUri(context: Context, uri: Uri, logger: Logger): UriProbe {
        var width: Int? = null
        var height: Int? = null
        var durationMs = 0L
        var captureFps: Float? = null
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull()
            val h = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull()
            if (w != null && h != null && w > 0 && h > 0) {
                val rotation = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                )?.toIntOrNull() ?: 0
                if (rotation % 180 != 0) {
                    width = h; height = w
                } else {
                    width = w; height = h
                }
            }
            durationMs = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            captureFps = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
            )?.toFloatOrNull()
        } catch (e: Exception) {
            logger.w("SourceProbe", "Uri 视频探测失败（尺寸/时长回退）", e)
        } finally {
            runCatching { retriever.release() }
        }
        var trackMime: String? = null
        val trackFps = readTrackFps(logger, onVideoMime = { trackMime = it }) {
            extractor -> extractor.setDataSource(context, uri, null)
        }
        val resolver = context.contentResolver
        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
            ?: trackMime
        val readable = runCatching {
            resolver.openInputStream(uri)?.use { it.read() >= 0 } ?: false
        }.getOrDefault(false)
        var sizeBytes: Long? = null
        var lastModifiedMs: Long? = null
        runCatching {
            resolver.query(
                uri,
                arrayOf(
                    OpenableColumns.SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    if (!cursor.isNull(0)) sizeBytes = cursor.getLong(0)
                    if (!cursor.isNull(1)) lastModifiedMs = cursor.getLong(1)
                }
            }
        }
        return UriProbe(
            displayWidth = width,
            displayHeight = height,
            durationMs = durationMs,
            sourceFps = resolveSourceFps(trackFps, captureFps),
            mimeType = mimeType,
            readable = readable,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs
        )
    }

    private fun readTrackFps(
        logger: Logger,
        onVideoMime: ((String) -> Unit)? = null,
        setSource: (android.media.MediaExtractor) -> Unit
    ): Float? {
        val extractor = android.media.MediaExtractor()
        try {
            setSource(extractor)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME)
                    ?: continue
                if (!mime.startsWith("video/")) continue
                onVideoMime?.invoke(mime)
                if (format.containsKey(android.media.MediaFormat.KEY_FRAME_RATE)) {
                    val fps = format.getInteger(
                        android.media.MediaFormat.KEY_FRAME_RATE
                    )
                    if (fps > 0) return fps.toFloat()
                }
            }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "MediaExtractor 读取轨道帧率失败", e)
        } finally {
            runCatching { extractor.release() }
        }
        return null
    }

    /** 读取源视频显示尺寸（委托一次探测，保留旧入口）。 */
    fun readSourceVideoSize(inputPath: String, logger: Logger): Pair<Int, Int>? {
        val probe = probeFile(inputPath, logger)
        val w = probe.displayWidth
        val h = probe.displayHeight
        return if (w != null && h != null) w to h else null
    }

    /** 读取源帧率（委托一次探测，保留旧入口）。 */
    fun readSourceFps(inputPath: String, logger: Logger): Float? =
        probeFile(inputPath, logger).sourceFps

    /** 读取视频时长毫秒（委托一次探测，保留旧入口）。 */
    fun readDurationMs(inputPath: String, logger: Logger): Long =
        probeFile(inputPath, logger).durationMs
}
