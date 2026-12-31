package com.example.gifconverter.editor

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ScrubbingModeParameters
import androidx.media3.exoplayer.SeekParameters
import com.example.gifconverter.Logger

/**
 * 播放器出错页内重建决策（纯逻辑）：窗口内最多自动重建
 * [maxAttempts] 次，成功 READY 后清零。防损坏文件/解码器
 * 持续出错时无限重建死循环耗电。
 */
class PlayerRebuildPolicy(
    private val maxAttempts: Int = 3,
    private val windowMs: Long = 30_000L
) {
    private var attempts = 0
    private var firstErrorAtMs = Long.MIN_VALUE

    /** 出错时调用：返回是否允许自动重建。 */
    fun onError(nowMs: Long): Boolean {
        if (firstErrorAtMs == Long.MIN_VALUE || nowMs - firstErrorAtMs > windowMs) {
            firstErrorAtMs = nowMs
            attempts = 0
        }
        if (attempts >= maxAttempts) return false
        attempts++
        return true
    }

    /** 成功就绪后清零，下一次出错重新计数。 */
    fun onReady() {
        attempts = 0
        firstErrorAtMs = Long.MIN_VALUE
    }

    val attemptCount: Int get() = attempts
}

/**
 * 编辑页播放器控制（自 VideoEditorActivity 迁出，阶段3）：
 * prepare/监听/release/toggle/seek/合成位置/播放列表增量重建/
 * scrubbing 胶水。调用顺序与迁出前逐字一致，先搬后改；
 * 唯一行为变化是 onPlayerError 页内重建（重要③）：
 * 保留合成位置与播放意图、复位播放图标、重建次数设上限，
 * 不再只 release 后点播放无反应、只能切后台/退出重进。
 *
 * Activity 只经 [Callbacks] 接收图标/宽高比/位置刷新等 UI 事件。
 */
class EditorPlayerController(
    private val context: Context,
    private val surfaceView: SurfaceView,
    private val clipManager: VideoClipManager,
    private val logger: Logger,
    private val handler: Handler,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** 播放状态变化：Activity 更新图标与时间线 tick。 */
        fun onPlayingChanged(isPlaying: Boolean)

        /** STATE_READY：Activity 按视频尺寸调整预览宽高比。 */
        fun onVideoSizeReady(player: ExoPlayer)

        /** 首次就绪定位完成：Activity 同步时间线与时间显示。 */
        fun onFirstReady(positionMs: Long)

        /** 位置被 play/pause 改动：Activity 同步时间线（force 重绘）。 */
        fun onPositionChanged(positionMs: Long)

        fun onToast(message: String)

        /** scrubbing 容差计算用：当前时间线缩放与密度。 */
        fun timelinePixelsPerMs(): Float?
        fun density(): Float

        /** 拖动会话被异常取消：Activity 复位 isDragging。 */
        fun onScrubbingCancelled()
    }

    private var exoPlayer: ExoPlayer? = null
    val player: ExoPlayer? get() = exoPlayer
    val isPrepared: Boolean get() = exoPlayer != null

    var isPlaying = false
        private set
    var currentPositionMs = 0L

    // 首次准备标志：首次 STATE_READY 时定位到 currentPositionMs
    var isFirstPrepared = true
    // 恢复/重建后首次就绪是否自动播放
    var restoreAutoPlay = false

    private val scrubSession = ScrubSession()
    private var scrubBufferingCount = 0
    // 已应用到播放器的片段区间：增量 diff 的旧列表（空=未应用，走整表）
    private var appliedSpans: List<SegmentSpan> = emptyList()
    private val rebuildPolicy = PlayerRebuildPolicy()
    private var lastUri: Uri? = null

    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError") // Kotlin @OptIn 已标注，lint 不识别故抑制
    fun prepare(uri: Uri) {
        if (!surfaceView.holder.surface.isValid) {
            logger.w("VideoEditor", "Surface 未准备好，等待...")
            return
        }
        try {
            release()
            lastUri = uri
            logger.i("VideoEditor", "开始准备视频: $uri")

            exoPlayer = ExoPlayer.Builder(context).build().apply {
                setVideoSurfaceView(surfaceView)
                logger.d("VideoEditor", "SurfaceView 已设置")
                volume = 0f
                // 显式精确 seek；拖动时由 scrubbing 容差覆盖，松手恢复精确
                setSeekParameters(SeekParameters.EXACT)
                configureScrubbingParameters(this)
                setMediaItems(buildMediaItems(uri))
                appliedSpans = currentSpans()
                logger.d(
                    "VideoEditor",
                    "MediaItems 已设置: ${clipManager.getSegments().size} 个片段"
                )
                prepare()
                logger.d("VideoEditor", "开始加载视频")
                addListener(playerListener)
            }
        } catch (e: Exception) {
            logger.e("VideoEditor", "无法加载视频", e)
            callbacks.onToast("无法加载视频: ${e.message}")
            release()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            this@EditorPlayerController.isPlaying = isPlaying
            callbacks.onPlayingChanged(isPlaying)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_IDLE -> logger.d("VideoEditor", "播放器空闲")
                Player.STATE_BUFFERING -> {
                    if (scrubSession.isActive) scrubBufferingCount++
                    logger.d("VideoEditor", "视频缓冲中...")
                }
                Player.STATE_READY -> {
                    rebuildPolicy.onReady()
                    val player = exoPlayer ?: return
                    logger.i(
                        "VideoEditor",
                        "视频准备完成，视频大小: " +
                            "${player.videoSize.width}x${player.videoSize.height}"
                    )
                    callbacks.onVideoSizeReady(player)
                    // 只有第一次准备时才定位：首次进入为 0，
                    // 旋转/重建恢复时为保存的播放位置
                    if (isFirstPrepared) {
                        currentPositionMs = currentPositionMs.coerceIn(
                            0L, clipManager.getCompositionDurationMs()
                        )
                        seekToComposition(currentPositionMs)
                        callbacks.onFirstReady(currentPositionMs)
                        player.playWhenReady = restoreAutoPlay
                        restoreAutoPlay = false
                        isFirstPrepared = false
                        logger.i("VideoEditor", "视频已定位到 ${currentPositionMs}ms")
                    }
                }
                Player.STATE_ENDED -> {
                    logger.i("VideoEditor", "视频播放完成")
                    if (exoPlayer?.playWhenReady == true) {
                        seekToComposition(0L)
                        play()
                    }
                }
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            logger.e("VideoEditor", "视频播放出错", Exception(error.message))
            // 页内重建（重要③）：先记合成位置与播放意图，释放后
            // 按上限决策重建；图标立即复位，不再卡在暂停图标无反应
            val positionMs = compositionPosition()
            val wasPlayWhenReady = exoPlayer?.playWhenReady == true
            release()
            callbacks.onPlayingChanged(false)
            val uri = lastUri
            if (uri != null && rebuildPolicy.onError(SystemClock.elapsedRealtime())) {
                currentPositionMs = positionMs
                isFirstPrepared = true
                restoreAutoPlay = wasPlayWhenReady
                callbacks.onToast("视频播放出错，正在恢复…")
                logger.i(
                    "VideoEditor",
                    "播放器页内重建: 第 ${rebuildPolicy.attemptCount} 次, 位置=${positionMs}ms"
                )
                // 投递到下一帧重建，避免在错误回调内重入 prepare
                handler.post {
                    if (surfaceView.holder.surface.isValid) {
                        prepare(uri)
                    }
                }
            } else {
                callbacks.onToast("视频播放出错: ${error.message}，请退出重试")
            }
        }
    }

    fun release() {
        cancelScrubbing("releaseVideo")
        appliedSpans = emptyList()
        exoPlayer?.let { player ->
            try {
                player.stop()
                player.release()
            } catch (e: Exception) {
                logger.e("VideoEditorActivity", "视频操作异常", e)
            } finally {
                exoPlayer = null
                isPlaying = false
            }
        }
    }

    /** Surface 销毁/onStop：只暂停不释放，配置变更可快速恢复。 */
    fun pausePlayerOnly(resetIcon: Boolean = false) {
        exoPlayer?.pause()
        if (resetIcon) {
            isPlaying = false
            callbacks.onPlayingChanged(false)
        }
    }

    fun togglePlayback() {
        if (isPlaying) pause() else play()
    }

    fun play() {
        exoPlayer?.let { player ->
            try {
                val compDuration = clipManager.getCompositionDurationMs()
                val currentPos = compositionPosition()
                if (currentPos >= compDuration - 100) {
                    seekToComposition(0L)
                    currentPositionMs = 0L
                } else {
                    currentPositionMs = currentPos
                    callbacks.onPositionChanged(currentPositionMs)
                }
                player.play()
                isPlaying = true
                callbacks.onPlayingChanged(true)
            } catch (e: Exception) {
                logger.e("VideoEditorActivity", "视频操作异常", e)
                callbacks.onToast("播放失败")
            }
        }
    }

    fun pause() {
        exoPlayer?.let { player ->
            try {
                player.pause()
                currentPositionMs = compositionPosition()
                callbacks.onPositionChanged(currentPositionMs)
                isPlaying = false
                callbacks.onPlayingChanged(false)
            } catch (e: Exception) {
                logger.e("VideoEditorActivity", "视频操作异常", e)
            }
        }
    }

    /** 拖动开始：开 scrubbing mode（状态机见 ScrubbingState）。 */
    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError")
    fun beginScrubbing() {
        val player = exoPlayer ?: return
        if (!scrubSession.start(isPlaying)) return
        scrubBufferingCount = 0
        configureScrubbingParameters(player)
        player.setScrubbingModeEnabled(true)
        logger.i(
            "VideoEditor",
            "scrubbing 开始: 位置=${currentPositionMs}ms, " +
                "拖动前播放=${scrubSession.wasPlayingBeforeDrag}"
        )
    }

    /** 拖动中 seek 前记录：返回是否应真正 seek（状态机合并判定）。 */
    fun recordScrubSeek(): Boolean = scrubSession.recordSeek()

    /** 拖动正常结束：关 scrubbing，返回是否恢复播放。 */
    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError")
    fun endScrubbing(): Boolean {
        if (!scrubSession.isActive) return false
        val resumePlaying = scrubSession.finish()
        exoPlayer?.setScrubbingModeEnabled(false)
        logger.i(
            "VideoEditor",
            "scrubbing 关闭: 拖动 seek=${scrubSession.seekCount} 次, " +
                "BUFFERING=$scrubBufferingCount 次"
        )
        return resumePlaying
    }

    /** 异常路径关 scrubbing（旋转/退出/释放/重建），不恢复播放。 */
    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError")
    fun cancelScrubbing(reason: String) {
        if (!scrubSession.isActive) return
        scrubSession.cancel()
        callbacks.onScrubbingCancelled()
        exoPlayer?.setScrubbingModeEnabled(false)
        logger.i("VideoEditor", "scrubbing 取消($reason): BUFFERING=$scrubBufferingCount 次")
    }

    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError")
    private fun configureScrubbingParameters(player: ExoPlayer) {
        val pixelsPerMs = callbacks.timelinePixelsPerMs()
        val tolerance = if (pixelsPerMs != null) {
            scrubbingFractionalTolerance(
                toleranceDp = SCRUBBING_TOLERANCE_DP,
                density = callbacks.density(),
                pixelsPerMs = pixelsPerMs,
                compositionDurationMs = clipManager.getCompositionDurationMs()
            )
        } else {
            null
        }
        player.scrubbingModeParameters = ScrubbingModeParameters.DEFAULT.buildUpon()
            .setAllowSkippingMediaCodecFlush(true)
            .setAllowSkippingKeyFrameReset(true)
            .setShouldIncreaseCodecOperatingRate(true)
            .setShouldEnableDynamicScheduling(true)
            .setUseDecodeOnlyFlag(true)
            .setFractionalSeekTolerance(tolerance, tolerance)
            .build()
    }

    fun currentSpans(): List<SegmentSpan> =
        clipManager.getSegments().map { SegmentSpan(it.startTime, it.endTime) }

    private fun buildMediaItems(uri: Uri): List<MediaItem> =
        buildMediaItems(uri, currentSpans())

    private fun buildMediaItems(uri: Uri, spans: List<SegmentSpan>): List<MediaItem> {
        if (spans.isEmpty()) {
            return listOf(MediaItem.fromUri(uri))
        }
        return spans.map { span ->
            MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(span.startMs.coerceAtLeast(0L))
                        .setEndPositionMs(span.endMs)
                        .build()
                )
                .build()
        }
    }

    /** 合成时间轴位置 → 对应片段内的播放位置 */
    fun seekToComposition(compositionMs: Long) {
        val player = exoPlayer ?: return
        val segments = clipManager.getSegments()
        if (segments.isEmpty()) return
        var acc = 0L
        for ((index, segment) in segments.withIndex()) {
            val length = segment.endTime - segment.startTime
            if (compositionMs < acc + length || index == segments.lastIndex) {
                player.seekTo(index, (compositionMs - acc).coerceIn(0L, length))
                return
            }
            acc += length
        }
    }

    /** 当前播放器位置 → 合成时间轴位置 */
    fun compositionPosition(): Long {
        val player = exoPlayer ?: return currentPositionMs
        val segments = clipManager.getSegments()
        if (segments.isEmpty()) return 0L
        val index = player.currentMediaItemIndex.coerceIn(0, segments.lastIndex)
        val segment = segments[index]
        val offset = player.currentPosition.coerceIn(
            0L, segment.endTime - segment.startTime
        )
        return clipManager.getCompositionStart(index) + offset
    }

    /**
     * 片段增删后增量更新播放列表（add/remove/replace，不调 prepare，
     * 解码器不 flush 无闪烁）；旧列表未知或不一致时整表兜底。
     * 保持当前合成位置与播放/暂停状态（playWhenReady 不动）。
     */
    fun rebuildMediaItems(uri: Uri?) {
        cancelScrubbing("rebuildMediaItems")
        val player = exoPlayer ?: return
        if (uri == null) return
        val newSpans = currentSpans()
        if (newSpans.isEmpty()) return

        val oldCurrentIndex = player.currentMediaItemIndex
        val op = if (appliedSpans.isEmpty() ||
            player.mediaItemCount != appliedSpans.size
        ) {
            PlaylistOp.FullRebuild
        } else {
            computePlaylistDiff(appliedSpans, newSpans)
        }

        when (op) {
            is PlaylistOp.None -> {
                logger.d("VideoEditor", "片段未变化，播放列表不动")
                return
            }
            is PlaylistOp.FullRebuild -> {
                logger.i(
                    "VideoEditor",
                    "播放列表整表重建（兜底）: ${appliedSpans.size} -> ${newSpans.size} 段"
                )
                val (targetIndex, targetPos) = compositionTarget(newSpans)
                player.setMediaItems(buildMediaItems(uri, newSpans), targetIndex, targetPos)
                player.prepare()
            }
            is PlaylistOp.Add -> {
                logger.i("VideoEditor", "播放列表增量 Add: index=${op.index} +${op.spans.size} 段")
                player.addMediaItems(op.index, buildMediaItems(uri, op.spans))
                reseekAfterPlaylistOp(player, newSpans, oldCurrentIndex, op.index, op.index)
            }
            is PlaylistOp.Remove -> {
                logger.i(
                    "VideoEditor",
                    "播放列表增量 Remove: [${op.fromIndex}, ${op.toIndex})"
                )
                player.removeMediaItems(op.fromIndex, op.toIndex)
                reseekAfterPlaylistOp(
                    player, newSpans, oldCurrentIndex, op.fromIndex, op.toIndex
                )
            }
            is PlaylistOp.Replace -> {
                logger.i(
                    "VideoEditor",
                    "播放列表增量 Replace: [${op.fromIndex}, ${op.toIndex}) -> ${op.spans.size} 段"
                )
                player.replaceMediaItems(
                    op.fromIndex, op.toIndex, buildMediaItems(uri, op.spans)
                )
                reseekAfterPlaylistOp(
                    player, newSpans, oldCurrentIndex, op.fromIndex, op.toIndex
                )
            }
        }
        appliedSpans = newSpans
    }

    private fun compositionTarget(spans: List<SegmentSpan>): Pair<Int, Long> {
        val prefix = segmentPrefixSums(spans)
        return compositionToSegment(prefix, currentPositionMs) ?: (0 to 0L)
    }

    /**
     * 增量操作后校准位置：播放中且当前片段不在被动区间内不 seek；
     * 当前片段被删/替换或暂停位置不一致时 seek 校准。
     */
    private fun reseekAfterPlaylistOp(
        player: ExoPlayer,
        newSpans: List<SegmentSpan>,
        oldCurrentIndex: Int,
        affectedFrom: Int,
        affectedTo: Int
    ) {
        val (targetIndex, targetPos) = compositionTarget(newSpans)
        if (player.playWhenReady && oldCurrentIndex !in affectedFrom until affectedTo) {
            return
        }
        if (!player.playWhenReady &&
            player.currentMediaItemIndex == targetIndex &&
            kotlin.math.abs(player.currentPosition - targetPos) <= 1L
        ) {
            return
        }
        player.seekTo(targetIndex, targetPos)
    }
}
