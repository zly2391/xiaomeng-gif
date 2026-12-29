package com.example.gifconverter.editor

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ScrubbingModeParameters
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale


class VideoEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_VIDEO_URI = "video_uri"
        const val EXTRA_START_TIME = "start_time"
        const val EXTRA_END_TIME = "end_time"
        const val EXTRA_SAVE_AND_CONVERT = "save_and_convert"
        // 片段列表，格式为 [start0, end0, start1, end1, ...]（毫秒）
        const val EXTRA_SEGMENTS = "segments"
        const val EXTRA_CROP_LEFT = "crop_left"
        const val EXTRA_CROP_TOP = "crop_top"
        const val EXTRA_CROP_RIGHT = "crop_right"
        const val EXTRA_CROP_BOTTOM = "crop_bottom"
        // 剪辑文字叠加（单次编辑内容，随结果回传，不进设置持久化）
        const val EXTRA_TEXT = "text_overlay_text"
        const val EXTRA_TEXT_COLOR = "text_overlay_color"
        const val EXTRA_TEXT_STROKE_ENABLED = "text_overlay_stroke_enabled"
        const val EXTRA_TEXT_STROKE_COLOR = "text_overlay_stroke_color"
        const val EXTRA_TEXT_BOLD = "text_overlay_bold"
        const val EXTRA_TEXT_SIZE_PERCENT = "text_overlay_size_percent"
        const val EXTRA_TEXT_POS_X = "text_overlay_pos_x"
        const val EXTRA_TEXT_POS_Y = "text_overlay_pos_y"
        const val EXTRA_TEXT_OPACITY = "text_overlay_opacity"

        // onSaveInstanceState keys（旋转/进程重建恢复）
        private const val STATE_VIDEO_URI = "state_video_uri"
        private const val STATE_SEGMENTS = "state_segments"
        private const val STATE_SELECTED_INDEX = "state_selected_index"
        private const val STATE_TRIM_START = "state_trim_start"
        private const val STATE_TRIM_END = "state_trim_end"
        private const val STATE_UNDO_STACK = "state_undo_stack"
        private const val STATE_REDO_STACK = "state_redo_stack"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_WAS_PLAYING = "state_was_playing"
        private const val STATE_PENDING_START = "state_pending_start"
        private const val STATE_PENDING_END = "state_pending_end"
        private const val STATE_IS_FULLSCREEN = "state_is_fullscreen"
        private const val STATE_TIMELINE_ZOOM = "state_timeline_zoom"

        fun newIntent(
            context: Context,
            videoUri: Uri,
            startTime: Int = 0,
            endTime: Int = 0
        ): Intent {
            return Intent(context, VideoEditorActivity::class.java).apply {
                putExtra(EXTRA_VIDEO_URI, videoUri)
                putExtra(EXTRA_START_TIME, startTime)
                putExtra(EXTRA_END_TIME, endTime)
            }
        }
    }

    private lateinit var surfaceView: SurfaceView
    private lateinit var videoWrapper: RelativeLayout
    private lateinit var btnBack: ImageButton
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnUndo: ImageButton
    private lateinit var btnRedo: ImageButton
    private lateinit var btnSplit: ImageButton
    private lateinit var btnDelete: ImageButton
    private lateinit var btnCropTool: ImageButton
    private lateinit var btnTextTool: ImageButton
    private lateinit var textOverlayView: TextOverlayView
    private lateinit var btnFullscreen: ImageButton
    private lateinit var btnPrevFrame: ImageButton
    private lateinit var btnNextFrame: ImageButton
    private lateinit var tvFrameInfo: TextView
    private lateinit var tvSave: TextView
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var timelineView: TimelineView

    // 使用 ExoPlayer 替代 MediaPlayer
    private var exoPlayer: ExoPlayer? = null
    private var isPlaying = false
    private var currentPositionMs = 0L

    private var videoUri: Uri? = null

    private val clipManager = VideoClipManager()
    private lateinit var logger: Logger

    private var cropLeft = 0f
    private var cropTop = 0f
    private var cropRight = 1f
    private var cropBottom = 1f

    // 剪辑文字叠加配置（预览实时叠加，保存随结果回传主页烧进 GIF）
    private var textConfig = TextOverlayConfig()
    // 源视频显示尺寸（旋转换算后），文字预览可见区映射用
    private var videoDisplayWidth = 0
    private var videoDisplayHeight = 0
    // 设置页宽高比（导出裁剪口径之一），首次用时读
    private var settingsAspectRatio: Float? = null

    private val cropActivityLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.let {
                val left = it.getFloatExtra(CropActivity.EXTRA_CROP_LEFT, 0f)
                val top = it.getFloatExtra(CropActivity.EXTRA_CROP_TOP, 0f)
                val right = it.getFloatExtra(CropActivity.EXTRA_CROP_RIGHT, 1f)
                val bottom = it.getFloatExtra(CropActivity.EXTRA_CROP_BOTTOM, 1f)
                // 回传值校验：有限性、[0,1] 范围、最小宽高比例；非法则保留旧裁剪
                if (!isValidCrop(left, top, right, bottom)) {
                    logger.w(
                        "VideoEditorActivity",
                        "忽略非法裁剪回传: $left,$top,$right,$bottom"
                    )
                    showToast("裁剪区域无效，已保留原设置")
                    return@let
                }
                cropLeft = left
                cropTop = top
                cropRight = right
                cropBottom = bottom
                // E-I11：记录旋转角便于真机核对坐标系（暂不改导出坐标）
                val rotation = it.getIntExtra(CropActivity.EXTRA_ROTATION_DEGREES, 0)
                if (rotation != 0) {
                    logger.i("VideoEditorActivity", "裁剪回传旋转角: $rotation 度（待真机验证坐标对齐）")
                }
                val widthPercent = ((cropRight - cropLeft) * 100).toInt()
                val heightPercent = ((cropBottom - cropTop) * 100).toInt()
                showToast("裁剪区域已设置: 宽 ${widthPercent}% × 高 ${heightPercent}%")
                updateTextOverlayFrame()
            }
        }
    }

    private fun isValidCrop(left: Float, top: Float, right: Float, bottom: Float): Boolean =
        listOf(left, top, right, bottom).all { it.isFinite() } &&
            left >= 0f && top >= 0f && right <= 1f && bottom <= 1f &&
            right - left >= 0.005f && bottom - top >= 0.005f

    private val handler = Handler(Looper.getMainLooper())
    private var isDragging = false
    // 拖动会话状态机：与 ExoPlayer scrubbing mode 同步开关（见 ScrubbingState.kt）
    private val scrubSession = ScrubSession()
    // 本次拖动中 STATE_BUFFERING 次数，真机对比 scrubbing 前后 seek 往返
    private var scrubBufferingCount = 0
    private var isFullscreen = false
    // 源视频单帧时长（毫秒），用于把拖动/分割位置对齐到真实帧
    private var frameDurationMs = 33L
    // 源视频每帧起始时间（毫秒，相对视频开头升序），优先用于帧对齐
    private var frameTimestampsMs = LongArray(0)
    private val maxFrameSamples = 120_000
    
    // 打开编辑器时传入的剪辑范围，加载视频信息后需要恢复（避免被 initWithVideo 覆盖）
    private var pendingStartMs: Long = 0L
    private var pendingEndMs: Long = 0L
    private var isFirstPrepared = true  // 标志：是否是第一次准备视频
    // 视频信息（时长/片段模型）是否已加载完成；完成前禁止 prepare 与保存，
    // 避免 Surface 先就绪时预览退化为整段、与片段模型不一致
    private var isVideoInfoLoaded = false
    // 待恢复的编辑状态（loadVideoInfo 成功后应用，优先于 Intent 传入范围）
    private var pendingRestoreState: Bundle? = null
    // 恢复时旋转前是否在播；首次 STATE_READY 后按此决定是否自动播放
    private var restoreAutoPlay = false
    // 旋转恢复的时间线缩放（setupTimelineView 时应用，先于缩略图加载定档）
    private var pendingTimelineZoom: Float? = null
    // 已应用到播放器的片段区间：增量 diff 的旧列表（空=未应用，走整表）
    private var appliedSpans: List<SegmentSpan> = emptyList()
    // 时间文本节流：播放中 100ms 刷一次，显式操作 force 立即刷
    private val timeTextThrottle = RefreshThrottle(100)
    private var lastDisplayedTotalMs = Long.MIN_VALUE
    // onPause 暂停前是否在播（onSaveInstanceState 在 onPause 之后调用）
    private var wasPlayingBeforePause = false

    // 帧精确同步的更新频率（约60fps）
    private val updateTimelineRunnable = object : Runnable {
        override fun run() {
            if (!isDragging) {
                updateTimelinePosition()
            }
            if (isPlaying) {
                handler.postDelayed(this, 16)
            }
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        logger = Logger.getInstance(this)
        
        setupWindow()
        setContentView(R.layout.activity_video_editor)

        parseIntent()
        if (videoUri == null) {
            savedInstanceState?.getString(STATE_VIDEO_URI)?.let { videoUri = Uri.parse(it) }
        }
        initViews()
        setupListeners()
        // 恢复优先于 Intent 初始化：片段/撤销栈在 loadVideoInfo 成功后应用，
        // 裁剪/位置/全屏立即恢复；savedInstanceState 非空时不重复走默认初始化
        if (savedInstanceState != null) {
            restoreEditorState(savedInstanceState)
        }
        if (videoUri == null) {
            showToast("视频未加载")
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        loadVideoInfo()

        // 用系统返回键退出时同样保存剪辑/裁剪结果，避免编辑白做
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                saveVideo(fromBackPress = true)
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_VIDEO_URI, videoUri?.toString())
        outState.putLong(STATE_PENDING_START, pendingStartMs)
        outState.putLong(STATE_PENDING_END, pendingEndMs)
        // 仅在片段模型已建立时保存编辑状态；加载中旋转则靠 Intent 范围重新初始化
        if (isVideoInfoLoaded && clipManager.getSegments().isNotEmpty()) {
            outState.putLongArray(STATE_SEGMENTS, clipManager.encodeSegments())
            outState.putInt(STATE_SELECTED_INDEX, clipManager.getSelectedSegmentIndex())
            val trimRange = clipManager.getTrimRange()
            outState.putLong(STATE_TRIM_START, trimRange.start)
            outState.putLong(STATE_TRIM_END, trimRange.end)
            outState.putLongArray(STATE_UNDO_STACK, clipManager.encodeUndoStack())
            outState.putLongArray(STATE_REDO_STACK, clipManager.encodeRedoStack())
        }
        val positionMs = if (exoPlayer != null) playerCompositionPosition() else currentPositionMs
        outState.putLong(STATE_POSITION_MS, positionMs)
        outState.putBoolean(STATE_WAS_PLAYING, isPlaying || wasPlayingBeforePause)
        outState.putFloat(EXTRA_CROP_LEFT, cropLeft)
        outState.putFloat(EXTRA_CROP_TOP, cropTop)
        outState.putFloat(EXTRA_CROP_RIGHT, cropRight)
        outState.putFloat(EXTRA_CROP_BOTTOM, cropBottom)
        outState.putBoolean(STATE_IS_FULLSCREEN, isFullscreen)
        outState.putString(EXTRA_TEXT, textConfig.text)
        outState.putInt(EXTRA_TEXT_COLOR, textConfig.colorArgb)
        outState.putBoolean(EXTRA_TEXT_STROKE_ENABLED, textConfig.strokeEnabled)
        outState.putInt(EXTRA_TEXT_STROKE_COLOR, textConfig.strokeColorArgb)
        outState.putBoolean(EXTRA_TEXT_BOLD, textConfig.bold)
        outState.putFloat(EXTRA_TEXT_SIZE_PERCENT, textConfig.sizePercent)
        outState.putFloat(EXTRA_TEXT_POS_X, textConfig.posX)
        outState.putFloat(EXTRA_TEXT_POS_Y, textConfig.posY)
        outState.putFloat(EXTRA_TEXT_OPACITY, textConfig.opacity)
        if (::timelineView.isInitialized) {
            outState.putFloat(STATE_TIMELINE_ZOOM, timelineView.currentPixelsPerMs)
        }
    }

    private fun restoreEditorState(savedInstanceState: Bundle) {
        if (savedInstanceState.containsKey(STATE_PENDING_START)) {
            pendingStartMs = savedInstanceState.getLong(STATE_PENDING_START, pendingStartMs)
            pendingEndMs = savedInstanceState.getLong(STATE_PENDING_END, pendingEndMs)
        }
        // 片段等模型状态等时长加载成功后在 loadVideoInfo 里应用
        if (savedInstanceState.containsKey(STATE_SEGMENTS)) {
            pendingRestoreState = savedInstanceState
        }
        currentPositionMs = savedInstanceState.getLong(STATE_POSITION_MS, 0L).coerceAtLeast(0L)
        restoreAutoPlay = savedInstanceState.getBoolean(STATE_WAS_PLAYING, false)
        val restoredLeft = savedInstanceState.getFloat(EXTRA_CROP_LEFT, cropLeft)
        val restoredTop = savedInstanceState.getFloat(EXTRA_CROP_TOP, cropTop)
        val restoredRight = savedInstanceState.getFloat(EXTRA_CROP_RIGHT, cropRight)
        val restoredBottom = savedInstanceState.getFloat(EXTRA_CROP_BOTTOM, cropBottom)
        if (isValidCrop(restoredLeft, restoredTop, restoredRight, restoredBottom)) {
            cropLeft = restoredLeft
            cropTop = restoredTop
            cropRight = restoredRight
            cropBottom = restoredBottom
        }
        if (savedInstanceState.containsKey(STATE_TIMELINE_ZOOM)) {
            pendingTimelineZoom = savedInstanceState.getFloat(STATE_TIMELINE_ZOOM)
        }
        textConfig = TextOverlayConfig(
            text = savedInstanceState.getString(EXTRA_TEXT) ?: "",
            colorArgb = savedInstanceState.getInt(
                EXTRA_TEXT_COLOR, TextOverlayConfig().colorArgb
            ),
            strokeEnabled = savedInstanceState.getBoolean(EXTRA_TEXT_STROKE_ENABLED, true),
            strokeColorArgb = savedInstanceState.getInt(
                EXTRA_TEXT_STROKE_COLOR, TextOverlayConfig().strokeColorArgb
            ),
            bold = savedInstanceState.getBoolean(EXTRA_TEXT_BOLD, true),
            sizePercent = savedInstanceState.getFloat(
                EXTRA_TEXT_SIZE_PERCENT, TextOverlayConfig.DEFAULT_SIZE_PERCENT
            ),
            posX = savedInstanceState.getFloat(EXTRA_TEXT_POS_X, 0.5f),
            posY = savedInstanceState.getFloat(EXTRA_TEXT_POS_Y, 0.92f),
            opacity = savedInstanceState.getFloat(EXTRA_TEXT_OPACITY, 1f)
        ).sanitized()
        if (::textOverlayView.isInitialized) {
            textOverlayView.setConfig(textConfig)
        }
        if (savedInstanceState.getBoolean(STATE_IS_FULLSCREEN, false)) {
            isFullscreen = true
            applyFullscreenState()
        }
    }

    override fun onResume() {
        super.onResume()
        wasPlayingBeforePause = false

        // 只有当视频信息已加载、SurfaceView 有效且 ExoPlayer 未初始化时才准备视频
        if (isVideoInfoLoaded && exoPlayer == null && videoUri != null &&
            surfaceView.holder.surface.isValid
        ) {
            prepareVideo()
        }
    }

    override fun onPause() {
        // 拖动中切后台/旋转：先关 scrubbing，避免解码器保持高工作速率
        cancelScrubbing("onPause")
        wasPlayingBeforePause = isPlaying
        // 恢复后尚未首次就绪就切到后台：取消自动播放，避免后台出声/播放
        if (isFirstPrepared) {
            restoreAutoPlay = false
        }
        super.onPause()
        // 暂停播放并保存当前位置
        pause()
    }

    override fun onStop() {
        super.onStop()
        cancelScrubbing("onStop")
        // 停止播放但保留播放器实例（配置变更时可快速恢复）
        exoPlayer?.pause()
        isPlaying = false
        btnPlayPause.setImageResource(R.drawable.ic_play)
        handler.removeCallbacks(updateTimelineRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseVideo()
        handler.removeCallbacksAndMessages(null)
    }

    private fun setupWindow() {
        val window = window
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
    }

    private fun parseIntent() {
        videoUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_VIDEO_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(EXTRA_VIDEO_URI)
        }
        
        val startTime = intent.getIntExtra(EXTRA_START_TIME, 0)
        val endTime = intent.getIntExtra(EXTRA_END_TIME, 0)
        pendingStartMs = startTime * 1000L
        pendingEndMs = endTime * 1000L
    }

    private fun initViews() {
        surfaceView = findViewById(R.id.surface_view)
        videoWrapper = findViewById(R.id.video_wrapper)
        btnBack = findViewById(R.id.btn_back)
        btnPlayPause = findViewById(R.id.btn_play_pause)
        btnUndo = findViewById(R.id.btn_undo)
        btnRedo = findViewById(R.id.btn_redo)
        btnSplit = findViewById(R.id.btn_split)
        btnDelete = findViewById(R.id.btn_delete)
        btnCropTool = findViewById(R.id.btn_crop_tool)
        btnTextTool = findViewById(R.id.btn_text_tool)
        textOverlayView = findViewById(R.id.text_overlay_view)
        textOverlayView.setConfig(textConfig)
        textOverlayView.onGestureConfigChanged = { updated ->
            textConfig = updated
        }
        btnFullscreen = findViewById(R.id.btn_fullscreen)
        btnPrevFrame = findViewById(R.id.btn_prev_frame)
        btnNextFrame = findViewById(R.id.btn_next_frame)
        tvFrameInfo = findViewById(R.id.tv_frame_info)
        tvSave = findViewById(R.id.tv_save)
        tvCurrentTime = findViewById(R.id.tv_current_time)
        tvTotalTime = findViewById(R.id.tv_total_time)
        timelineView = findViewById(R.id.timeline_view)

        // 视频信息加载完成前禁用保存，避免回传空片段假成功
        updateSaveEnabled()

        // 全屏/退出全屏会改变预览容器尺寸，重新按视频比例摆放画面
        videoWrapper.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                exoPlayer?.let { adjustVideoAspectRatioForPlayer(it) }
                updateTextOverlayFrame()
            }
        }
        
        // 添加 SurfaceHolder 回调，确保 Surface 准备好后再初始化 ExoPlayer
        surfaceView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                // Surface 创建时，如果视频信息已加载且 ExoPlayer 未初始化，准备视频；
                // 未加载完成时不 prepare，loadVideoInfo 完成后会触发准备
                if (isVideoInfoLoaded && videoUri != null && exoPlayer == null) {
                    prepareVideo()
                }
            }

            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                // Surface 大小改变时调整视频宽高比
                if (exoPlayer != null) {
                    adjustVideoAspectRatioForPlayer(exoPlayer!!)
                }
            }

            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                // Surface 销毁时暂停播放
                exoPlayer?.pause()
            }
        })
    }

    private fun setupListeners() {
        btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        btnPlayPause.setOnClickListener { togglePlayback() }
        btnUndo.setOnClickListener { undo() }
        btnRedo.setOnClickListener { redo() }
        btnSplit.setOnClickListener { splitVideo() }
        btnDelete.setOnClickListener { deleteSelectedSegment() }
        btnCropTool.setOnClickListener { cropVideo() }
        btnTextTool.setOnClickListener { openTextEditor() }
        btnFullscreen.setOnClickListener { toggleFullscreen() }
        btnPrevFrame.setOnClickListener { stepFrame(-1) }
        btnNextFrame.setOnClickListener { stepFrame(1) }
        tvSave.setOnClickListener { saveVideo() }

        timelineView.setOnTimelineChangeListener(object : TimelineView.OnTimelineChangeListener {
            override fun onTimelineScroll(positionMs: Float) {
                currentPositionMs = positionMs.toLong()
                updateTimeDisplay()

                // 拖动中直接 seek（官方 scrubbing 用法）：频繁 seek 由
                // ExoPlayer 内部合并，过时 seek 被丢弃，不再本地防抖延迟
                if (isDragging && exoPlayer != null && scrubSession.recordSeek()) {
                    seekToComposition(currentPositionMs)
                }
            }

            override fun onDraggingStart() {
                isDragging = true
                handler.removeCallbacks(updateTimelineRunnable)
                beginScrubbing()
            }

            override fun onDraggingEnd() {
                isDragging = false

                // 松手后对齐到真实帧，保证预览帧与导出帧一致
                currentPositionMs = snapCompositionToFrame(currentPositionMs)
                timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
                updateTimeDisplay(force = true)

                // 先关 scrubbing 再做最终精确 seek（拖动容差不影响落点帧），
                // 拖动前在播的恢复播放、暂停的保持暂停
                val resumePlaying = endScrubbing()
                exoPlayer?.let { player ->
                    seekToComposition(currentPositionMs)
                    logger.i(
                        "VideoEditor",
                        "scrubbing 结束: 最终定位 ${currentPositionMs}ms, 恢复播放=$resumePlaying"
                    )
                    if (resumePlaying) {
                        player.play()
                        handler.post(updateTimelineRunnable)
                    }
                }
            }

            override fun onSegmentClick(segment: VideoSegment) {
                // 分割后（有多个片段）点击片段即选中；未分割时点击直接定位
                if (clipManager.getSegments().size > 1) {
                    clipManager.selectSegmentById(segment.id)
                    updateTimelineSegments()
                    showToast("已选中第 ${clipManager.getSelectedSegmentIndex() + 1}/${clipManager.getSegments().size} 段: ${formatTime(segment.startTime)} - ${formatTime(segment.endTime)}")
                }
                // 点击位置也做帧对齐，避免停在前一帧/后一帧之间
                currentPositionMs = snapCompositionToFrame(currentPositionMs)
                seekToComposition(currentPositionMs)
                timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
                updateTimeDisplay(force = true)
            }

            override fun onEmptyAreaClick(positionMs: Float) {
                clipManager.selectSegment(-1)
                updateTimelineSegments()
            }
        })
    }

    private fun loadVideoInfo() {
        videoUri?.let { uri ->
            lifecycleScope.launch(Dispatchers.IO) {
                var retriever: MediaMetadataRetriever? = null
                try {
                    retriever = MediaMetadataRetriever()
                    retriever.setDataSource(this@VideoEditorActivity, uri)
                    val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    val durationMs = durationStr?.toLongOrNull() ?: 0L
                    // 时长读不到就明确失败，绝不伪造时长或建 0..0 空片段继续编辑
                    if (durationMs <= 0L) {
                        throw IllegalStateException("无法读取视频时长")
                    }
                    // 读取源视频帧率，把预览/分割位置对齐到帧边界
                    val capturedRate = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                            ?.toFloatOrNull()?.takeIf { it > 0f && it <= 240f }
                    } else {
                        null
                    }
                    // 部分视频没有 capture framerate，用总帧数/时长兜底
                    val frameCountRate = if (capturedRate == null &&
                        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                        durationMs > 0
                    ) {
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                            ?.toFloatOrNull()?.let { it * 1000f / durationMs }?.takeIf { it > 0f && it <= 240f }
                    } else {
                        null
                    }
                    val frameRate = capturedRate ?: frameCountRate
                    val frameDuration = if (frameRate != null) {
                        (1000f / frameRate).toLong().coerceIn(4L, 100L)
                    } else {
                        33L
                    }
                    // 帧表扫描可能多达 12 万帧，不阻塞打开编辑器：
                    // 先完成 UI 初始化，之后再异步补帧表（见 loadFrameTimestampsAsync）
                    withContext(Dispatchers.Main) {
                        if (isDestroyed || isFinishing) return@withContext
                        frameDurationMs = frameDuration
                        // 恢复的编辑状态优先；无恢复状态或恢复数据非法时，
                        // 按传入的剪辑范围建首片段（而非 0..duration）
                        val restoreBundle = pendingRestoreState
                        pendingRestoreState = null
                        val restored = restoreBundle != null && clipManager.restoreState(
                            uri = uri,
                            durationMs = durationMs,
                            segmentTimes = restoreBundle.getLongArray(STATE_SEGMENTS),
                            selectedIndex = restoreBundle.getInt(STATE_SELECTED_INDEX, 0),
                            trimStartMs = restoreBundle.getLong(STATE_TRIM_START, 0L),
                            trimEndMs = restoreBundle.getLong(STATE_TRIM_END, durationMs),
                            undoData = restoreBundle.getLongArray(STATE_UNDO_STACK),
                            redoData = restoreBundle.getLongArray(STATE_REDO_STACK)
                        )
                        if (!restored) {
                            if (restoreBundle != null) {
                                logger.w("VideoEditorActivity", "保存的编辑状态非法，回退到传入剪辑范围")
                            }
                            clipManager.initWithVideo(uri, durationMs, pendingStartMs, pendingEndMs)
                            currentPositionMs = 0L
                            restoreAutoPlay = false
                        }
                        currentPositionMs = currentPositionMs.coerceIn(
                            0L, clipManager.getCompositionDurationMs()
                        )
                        isVideoInfoLoaded = true
                        updateSaveEnabled()
                        updateUndoRedoButtons()
                        updateTimeDisplay(force = true)
                        setupTimelineView()
                        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)

                        // 片段模型已就绪后再准备预览，保证预览与模型一致；
                        // 若播放器已存在（异常时序），无条件按片段重建播放列表
                        if (exoPlayer == null && surfaceView.holder.surface.isValid) {
                            prepareVideo()
                        } else if (exoPlayer != null) {
                            rebuildMediaItems()
                        }
                        loadFrameTimestampsAsync(uri)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.e("VideoEditorActivity", "视频操作异常", e)
                    withContext(Dispatchers.Main) {
                        if (isDestroyed || isFinishing) return@withContext
                        // 加载失败明确提示并退出，不伪造时长继续编辑/保存
                        showToast("无法加载视频信息: ${e.message}")
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                } finally {
                    try {
                        retriever?.release()
                    } catch (e: Exception) {
                        // 忽略释放时的异常
                    }
                }
            }
        }
    }

    private fun setupTimelineView() {
        // 先恢复缩放再加载缩略图，首档即按恢复档位解码不浪费
        pendingTimelineZoom?.let { timelineView.setPixelsPerMs(it) }
        pendingTimelineZoom = null
        videoUri?.let { timelineView.setVideoUri(it, clipManager.videoDurationMs) }
        updateTimelineSegments()
    }

    private fun updateTimelineSegments() {
        val segments = clipManager.getSegments()
        if (segments.isNotEmpty()) {
            val selectedId = if (clipManager.getSelectedSegmentIndex() >= 0 && clipManager.getSelectedSegmentIndex() < segments.size) {
                segments[clipManager.getSelectedSegmentIndex()].id
            } else {
                -1L
            }
            timelineView.setSegments(segments, selectedId)
        }
    }

    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError") // Kotlin @OptIn 已标注，lint 不识别故抑制
    private fun prepareVideo() {
        val uri = videoUri ?: run {
            logger.e("VideoEditor", "视频地址无效")
            return
        }

        // 片段模型未建立前不 prepare，避免预览退化为整段且之后不再重建；
        // loadVideoInfo 完成后会再次触发准备
        if (!isVideoInfoLoaded) {
            logger.d("VideoEditor", "视频信息未加载完成，暂缓准备")
            return
        }
        
        // 检查 Surface 是否有效，surfaceCreated 回调会再次触发准备
        if (!surfaceView.holder.surface.isValid) {
            logger.w("VideoEditor", "Surface 未准备好，等待...")
            return
        }
        
        try {
            releaseVideo()
            logger.i("VideoEditor", "开始准备视频: $uri")
            
            // 创建 ExoPlayer - 使用官方推荐的 Builder 模式
            val playerBuilder = ExoPlayer.Builder(this)
            
            // 创建播放器
            exoPlayer = playerBuilder.build().apply {
                // 设置 SurfaceView - 官方推荐方式
                setVideoSurfaceView(surfaceView)
                logger.d("VideoEditor", "SurfaceView 已设置")
                
                // 设置音量（编辑时静音）
                volume = 0f

                // 显式使用精确 seek，避免停在关键帧而非目标帧；
                // 拖动时由 scrubbing mode 的容差覆盖，松手后恢复精确
                setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
                configureScrubbingParameters(this)
                
                // 准备媒体源 - 每个片段一个裁剪后的 MediaItem，预览效果与分割/删除后的输出一致
                setMediaItems(buildMediaItems(uri))
                appliedSpans = currentSpans()
                logger.d("VideoEditor", "MediaItems 已设置: ${clipManager.getSegments().size} 个片段")
                
                // 准备媒体 - 异步加载
                prepare()
                logger.d("VideoEditor", "开始加载视频")
                
                // 添加播放状态监听
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        this@VideoEditorActivity.isPlaying = isPlaying
                        runOnUiThread {
                            btnPlayPause.setImageResource(
                                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                            )
                        }
                        
                        if (isPlaying) {
                            handler.removeCallbacks(updateTimelineRunnable)
                            handler.post(updateTimelineRunnable)
                        } else {
                            handler.removeCallbacks(updateTimelineRunnable)
                        }
                    }
                    
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_IDLE -> {
                                logger.d("VideoEditor", "播放器空闲")
                            }
                            Player.STATE_BUFFERING -> {
                                if (scrubSession.isActive) scrubBufferingCount++
                                logger.d("VideoEditor", "视频缓冲中...")
                            }
                            Player.STATE_READY -> {
                                logger.i("VideoEditor", "视频准备完成，视频大小: ${videoSize.width}x${videoSize.height}")
                                
                                // 视频准备好后，调整宽高比（按未应用旋转角交换宽高，
                                // 与裁剪页一致；E-I11 待真机验证）
                                runOnUiThread {
                                    exoPlayer?.let { adjustVideoAspectRatioForPlayer(it) }
                                }
                                
                                // 只有第一次准备时才定位：首次进入为 0，
                                // 旋转/重建恢复时为保存的播放位置
                                if (isFirstPrepared) {
                                    currentPositionMs = currentPositionMs.coerceIn(
                                        0L, clipManager.getCompositionDurationMs()
                                    )
                                    seekToComposition(currentPositionMs)
                                    timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
                                    updateTimeDisplay(force = true)
                                    playWhenReady = restoreAutoPlay
                                    restoreAutoPlay = false
                                    isFirstPrepared = false
                                    logger.i("VideoEditor", "视频已定位到 ${currentPositionMs}ms")
                                }
                            }
                            Player.STATE_ENDED -> {
                                logger.i("VideoEditor", "视频播放完成")
                                // playWhenReady 仍为 true 说明是自动播到结尾（用户手动暂停时为 false）
                                if (exoPlayer?.playWhenReady == true) {
                                    seekToComposition(0L)
                                    play()
                                }
                            }
                        }
                    }
                    
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        logger.e("VideoEditor", "视频播放出错", java.lang.Exception(error.message))
                        runOnUiThread {
                            showToast("视频播放出错: ${error.message}")
                        }
                        // 下次重建播放器时重新定位到当前合成位置，避免从 0 开始与时间线不一致
                        isFirstPrepared = true
                        releaseVideo()
                    }
                })
            }
        } catch (e: Exception) {
            logger.e("VideoEditor", "无法加载视频", e)
            runOnUiThread {
                showToast("无法加载视频: ${e.message}")
            }
            releaseVideo()
        }
    }

    /** 按 unappliedRotationDegrees 交换宽高后摆放预览（E-I11，待真机验证） */
    private fun adjustVideoAspectRatioForPlayer(player: ExoPlayer) {
        val size = player.videoSize
        val rotated = size.unappliedRotationDegrees == 90 ||
            size.unappliedRotationDegrees == 270
        if (rotated) {
            adjustVideoAspectRatio(size.height, size.width)
        } else {
            adjustVideoAspectRatio(size.width, size.height)
        }
    }

    private fun adjustVideoAspectRatio(videoWidth: Int, videoHeight: Int) {
        if (videoWidth <= 0 || videoHeight <= 0) return
        videoDisplayWidth = videoWidth
        videoDisplayHeight = videoHeight
        
        val videoAspectRatio = videoWidth.toFloat() / videoHeight.toFloat()
        val containerWidth = videoWrapper.width
        val containerHeight = videoWrapper.height
        
        if (containerWidth <= 0 || containerHeight <= 0) return
        
        val containerAspectRatio = containerWidth.toFloat() / containerHeight.toFloat()
        
        val params = surfaceView.layoutParams as RelativeLayout.LayoutParams

        val newWidth: Int
        val newHeight: Int
        if (videoAspectRatio > containerAspectRatio) {
            // 视频更宽，以宽度为准
            newWidth = ViewGroup.LayoutParams.MATCH_PARENT
            newHeight = (containerWidth / videoAspectRatio).toInt()
        } else {
            // 视频更高，以高度为准
            newWidth = (containerHeight * videoAspectRatio).toInt()
            newHeight = ViewGroup.LayoutParams.MATCH_PARENT
        }

        // 尺寸未变不重赋值：STATE_READY/surfaceChanged 高频回调时
        // 避免无谓 requestLayout 与 Surface 尺寸抖动
        if (params.width == newWidth && params.height == newHeight) {
            updateTextOverlayFrame()
            return
        }
        params.width = newWidth
        params.height = newHeight
        params.addRule(RelativeLayout.CENTER_IN_PARENT)
        surfaceView.layoutParams = params
        // Surface 重新布局后其 left/top 才更新，下一帧再算文字可见区
        surfaceView.post { updateTextOverlayFrame() }
    }

    /**
     * 把导出可见画面（裁剪框优先、否则设置宽高比居中裁）映射到
     * 预览坐标，文字预览按此区域定位，与导出 overlay 同口径。
     */
    private fun updateTextOverlayFrame() {
        if (!::textOverlayView.isInitialized || !::surfaceView.isInitialized) return
        val surfaceWidth = surfaceView.width
        val surfaceHeight = surfaceView.height
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return
        val aspect = settingsAspectRatio ?: run {
            val ratio = try {
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                when (AppConfig.fromPrefs(prefs).ffmpeg.aspectRatio) {
                    AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9 -> 16f / 9f
                    AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 -> 4f / 3f
                    AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 -> 1f
                    AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 -> 9f / 16f
                    AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 -> 3f / 4f
                    AppConfig.FFmpegConfig.AspectRatio.AUTO -> 0f
                }
            } catch (e: Exception) {
                0f
            }
            settingsAspectRatio = ratio
            ratio
        }
        val fractions = TextOverlayConfig.visibleRectFractions(
            cropLeft, cropTop, cropRight, cropBottom,
            aspect, videoDisplayWidth, videoDisplayHeight
        )
        // surfaceView 在 videoWrapper 内居中，wrapper 与叠加层同为容器全尺寸
        val baseLeft = surfaceView.left.toFloat()
        val baseTop = surfaceView.top.toFloat()
        textOverlayView.setFrameRect(
            baseLeft + fractions[0] * surfaceWidth,
            baseTop + fractions[1] * surfaceHeight,
            baseLeft + fractions[2] * surfaceWidth,
            baseTop + fractions[3] * surfaceHeight
        )
        textOverlayView.setConfig(textConfig)
    }

    /** 打开文字编辑对话框：改动实时预览，取消恢复打开前配置 */
    private fun openTextEditor() {
        val before = textConfig
        TextEditDialog.show(
            context = this,
            initial = before,
            onLiveChange = { updated ->
                textConfig = updated
                textOverlayView.setConfig(updated)
                updateTextOverlayFrame()
            },
            onConfirm = { confirmed ->
                textConfig = confirmed
                textOverlayView.setConfig(confirmed)
                if (confirmed.isActive) {
                    showToast("文字已设置，可拖动位置、双指缩放大小")
                }
            },
            onCancel = {
                textConfig = before
                textOverlayView.setConfig(before)
            }
        )
    }

    /**
     * 拖动开始：开 ExoPlayer scrubbing mode（官方用法）。
     * 播放由 scrubbing 抑制（playWhenReady 保持），松手关模式后按
     * 拖动前状态恢复；音频/元数据轨拖动中被禁用属预期行为。
     */
    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError") // Kotlin @OptIn 已标注，lint 不识别故抑制
    private fun beginScrubbing() {
        val player = exoPlayer ?: return
        if (!scrubSession.start(isPlaying)) return
        scrubBufferingCount = 0
        configureScrubbingParameters(player)
        player.setScrubbingModeEnabled(true)
        logger.i(
            "VideoEditor",
            "scrubbing 开始: 位置=${currentPositionMs}ms, 拖动前播放=${scrubSession.wasPlayingBeforeDrag}"
        )
    }

    /** 拖动正常结束：关 scrubbing，返回是否恢复播放。 */
    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError") // Kotlin @OptIn 已标注，lint 不识别故抑制
    private fun endScrubbing(): Boolean {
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
    @SuppressLint("UnsafeOptInUsageError") // Kotlin @OptIn 已标注，lint 不识别故抑制
    private fun cancelScrubbing(reason: String) {
        if (!scrubSession.isActive) return
        scrubSession.cancel()
        isDragging = false
        exoPlayer?.setScrubbingModeEnabled(false)
        logger.i("VideoEditor", "scrubbing 取消($reason): BUFFERING=$scrubBufferingCount 次")
    }

    /**
     * 配置 scrubbing 参数：以官方默认优化为基（跳过解码器 flush、
     * 同 GOP 前向 seek 不回关键帧、提高解码速率、动态调度），
     * 另按时间线缩放设 2dp 触摸容差（见 ScrubbingState.kt）。
     */
    @OptIn(UnstableApi::class)
    @SuppressLint("UnsafeOptInUsageError") // Kotlin @OptIn 已标注，lint 不识别故抑制
    private fun configureScrubbingParameters(player: ExoPlayer) {
        val tolerance = if (::timelineView.isInitialized) {
            scrubbingFractionalTolerance(
                toleranceDp = SCRUBBING_TOLERANCE_DP,
                density = resources.displayMetrics.density,
                pixelsPerMs = timelineView.currentPixelsPerMs,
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

    private fun releaseVideo() {
        handler.removeCallbacks(updateTimelineRunnable)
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
            }
        }
    }

    private fun togglePlayback() {
        if (isPlaying) pause() else play()
    }

    private fun currentSpans(): List<SegmentSpan> =
        clipManager.getSegments().map { SegmentSpan(it.startTime, it.endTime) }

    /** 每个片段一个 MediaItem（带裁剪区间），预览即为最终拼接效果 */
    private fun buildMediaItems(uri: Uri): List<androidx.media3.common.MediaItem> =
        buildMediaItems(uri, currentSpans())

    private fun buildMediaItems(
        uri: Uri,
        spans: List<SegmentSpan>
    ): List<androidx.media3.common.MediaItem> {
        if (spans.isEmpty()) {
            return listOf(androidx.media3.common.MediaItem.fromUri(uri))
        }
        return spans.map { span ->
            androidx.media3.common.MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(span.startMs.coerceAtLeast(0L))
                        .setEndPositionMs(span.endMs)
                        .build()
                )
                .build()
        }
    }

    /** 把合成时间对齐到源视频的帧边界，保证预览停下的帧就是导出会取的帧 */
    private fun snapCompositionToFrame(compositionMs: Long): Long {
        val segments = clipManager.getSegments()
        if (segments.isEmpty()) return compositionMs
        var acc = 0L
        for ((index, segment) in segments.withIndex()) {
            val length = segment.endTime - segment.startTime
            if (compositionMs < acc + length || index == segments.lastIndex) {
                val offset = (compositionMs - acc).coerceIn(0L, length)
                val sourceMs = segment.startTime + offset
                val snappedSource = snapSourceToFrame(sourceMs)
                    .coerceIn(segment.startTime, segment.endTime)
                return acc + (snappedSource - segment.startTime)
            }
            acc += length
        }
        return compositionMs
    }

    /**
     * 源时间 → 最近的帧起始时间：帧表内用真实时间戳；
     * 表外（长视频后段）以表端帧为锚按平均帧时长外推，
     * 不再把位置拉回帧表截断点。
     */
    private fun snapSourceToFrame(sourceMs: Long): Long =
        snapSourceToFrameMs(frameTimestampsMs, sourceMs, frameDurationMs)

    private fun nearestFrameIndex(sourceMs: Long): Int {
        val frames = frameTimestampsMs
        if (frames.isEmpty()) return 0
        val found = java.util.Arrays.binarySearch(frames, sourceMs)
        if (found >= 0) return found
        val insert = -found - 1
        if (insert <= 0) return 0
        if (insert >= frames.size) return frames.lastIndex
        return if (sourceMs - frames[insert - 1] <= frames[insert] - sourceMs) insert - 1 else insert
    }

    /**
     * UI 就绪后异步补帧表：扫描期间检查取消，CancellationException 单独
     * rethrow 不吞；Activity 已销毁时不操作 View。
     */
    private fun loadFrameTimestampsAsync(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val frames = loadFrameTimestamps(uri) { isActive }
                withContext(Dispatchers.Main) {
                    if (!isActive || isDestroyed || isFinishing) return@withContext
                    frameTimestampsMs = frames
                    updateTimeDisplay(force = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w("VideoEditorActivity", "异步读取帧时间戳失败，退回平均帧率", e)
            }
        }
    }

    /** 读取视频轨道每一帧的 PTS，转成相对视频开头的毫秒时间戳（升序） */
    private fun loadFrameTimestamps(uri: Uri, isActiveCheck: () -> Boolean = { true }): LongArray {
        val extractor = android.media.MediaExtractor()
        return try {
            extractor.setDataSource(this, uri, null)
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

            // 长视频按预计帧数定采样步长，使固定大小帧表覆盖完整时长，
            // 而不是只存前 12 万帧、后段吸附/步进跳回截断点；
            // 预计不准时表外位置由平均帧时长外推兜底（snapSourceToFrameMs）。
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
            val stride = frameSampleStride(expectedFrames, maxFrameSamples)

            // E-I12：基准取全部样本的最小 PTS，而非解码序首样本——B 帧时
            // 首样本 PTS 不是最小值，以它为基准会让部分帧时间为负、整体偏移。
            // 与播放器时间基（edit list/start_time）的一致性仍需真机验证。
            val rawPtsUs = ArrayList<Long>()
            var sampleIndex = 0L
            while (rawPtsUs.size < maxFrameSamples) {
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

    /** 合成时间轴位置 → 对应片段内的播放位置 */
    private fun seekToComposition(compositionMs: Long) {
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
    private fun playerCompositionPosition(): Long {
        val player = exoPlayer ?: return currentPositionMs
        val segments = clipManager.getSegments()
        if (segments.isEmpty()) return 0L
        val index = player.currentMediaItemIndex.coerceIn(0, segments.lastIndex)
        val segment = segments[index]
        val offset = player.currentPosition.coerceIn(0L, segment.endTime - segment.startTime)
        return clipManager.getCompositionStart(index) + offset
    }

    /**
     * 片段增删后增量更新播放列表（Media3 add/remove/replace，不调 prepare，
     * 解码器不 flush 无闪烁）；旧列表未知或与播放器不一致时整表兜底。
     * 保持当前合成位置与播放/暂停状态（playWhenReady 不动）。
     */
    private fun rebuildMediaItems() {
        // 片段更新与 scrubbing 不并存：先关拖动会话再换播放列表
        cancelScrubbing("rebuildMediaItems")
        val player = exoPlayer ?: return
        val uri = videoUri ?: return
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
                reseekAfterPlaylistOp(player, newSpans, oldCurrentIndex, op.fromIndex, op.toIndex)
            }
            is PlaylistOp.Replace -> {
                logger.i(
                    "VideoEditor",
                    "播放列表增量 Replace: [${op.fromIndex}, ${op.toIndex}) -> ${op.spans.size} 段"
                )
                player.replaceMediaItems(
                    op.fromIndex, op.toIndex, buildMediaItems(uri, op.spans)
                )
                reseekAfterPlaylistOp(player, newSpans, oldCurrentIndex, op.fromIndex, op.toIndex)
            }
        }
        appliedSpans = newSpans
    }

    /** 当前合成位置在新片段表中的 (下标, 片段内偏移)。 */
    private fun compositionTarget(spans: List<SegmentSpan>): Pair<Int, Long> {
        val prefix = segmentPrefixSums(spans)
        return compositionToSegment(prefix, currentPositionMs) ?: (0 to 0L)
    }

    /**
     * 增量操作后校准位置：播放中且当前片段不在被动区间内不 seek
     * （增删其他片段时当前片段无缝续播，索引平移由播放器处理）；
     * 当前片段被删/替换或暂停位置不一致时 seek 到当前合成位置校准。
     * [affectedFrom, affectedTo) 为旧列表中被动区间（Add 为空区间）。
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

    private fun play() {
        exoPlayer?.let { player ->
            try {
                val compDuration = clipManager.getCompositionDurationMs()
                val currentPos = playerCompositionPosition()

                // 如果到达合成时间轴末尾，跳转到开始位置
                if (currentPos >= compDuration - 100) {
                    seekToComposition(0L)
                    currentPositionMs = 0L
                } else {
                    currentPositionMs = currentPos
                    timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
                }
                
                player.play()
                isPlaying = true
                btnPlayPause.setImageResource(R.drawable.ic_pause)
                handler.removeCallbacks(updateTimelineRunnable)
                handler.post(updateTimelineRunnable)
            } catch (e: Exception) {
                logger.e("VideoEditorActivity", "视频操作异常", e)
                showToast("播放失败")
            }
        }
    }

    private fun pause() {
        exoPlayer?.let { player ->
            try {
                player.pause()
                currentPositionMs = playerCompositionPosition()
                timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
                isPlaying = false
                btnPlayPause.setImageResource(R.drawable.ic_play)
                handler.removeCallbacks(updateTimelineRunnable)
            } catch (e: Exception) {
                logger.e("VideoEditorActivity", "视频操作异常", e)
            }
        }
    }

    private fun updateTimelinePosition() {
        exoPlayer?.let {
            try {
                currentPositionMs = playerCompositionPosition()
                timelineView.setCurrentPosition(currentPositionMs)
                updateTimeDisplay()
            } catch (e: Exception) {
                logger.e("VideoEditorActivity", "视频操作异常", e)
            }
        }
    }

    /**
     * 时间文本刷新：播放/拖动中 100ms 节流，显式操作 force 立即刷；
     * 总时长仅在合成时长变化时设（片段增删后）。
     */
    private fun updateTimeDisplay(force: Boolean = false) {
        val totalMs = clipManager.getCompositionDurationMs()
        if (totalMs != lastDisplayedTotalMs) {
            lastDisplayedTotalMs = totalMs
            tvTotalTime.text = formatTime(totalMs)
        }
        if (!timeTextThrottle.shouldRefresh(SystemClock.elapsedRealtime(), force)) return
        tvCurrentTime.text = formatTime(currentPositionMs)
        updateFrameInfo()
    }

    private fun updateFrameInfo() {
        val frames = frameTimestampsMs
        if (frames.isEmpty()) {
            tvFrameInfo.text = ""
            return
        }
        val sourceMs = clipManager.compositionToSource(currentPositionMs)
        tvFrameInfo.text = if (sourceMs > frames.last()) {
            // 帧表覆盖范围外：按平均帧时长估算帧号，不显示假总数
            val estimated = frames.size +
                (sourceMs - frames.last()) / frameDurationMs.coerceAtLeast(1L)
            "帧 ~$estimated"
        } else {
            "帧 ${nearestFrameIndex(sourceMs) + 1}/${frames.size}"
        }
    }

    /** 单帧步进：优先用真实帧时间戳，跨片段时自动跳过被删除的区间 */
    private fun stepFrame(direction: Int) {
        val segments = clipManager.getSegments()
        if (segments.isEmpty()) return
        pause()

        // 表内走真实帧时间戳，表外（长视频后段）按平均帧时长外推步进，
        // 跨被删除区间时继续步进直到落回保留片段或越出源时长
        var candidateSource = clipManager.compositionToSource(currentPositionMs)
        var targetComp: Long? = null
        var guard = 0
        while (guard++ < 1_000_000) {
            val previousSource = candidateSource
            candidateSource = stepSourceFrameMs(
                frameTimestampsMs, candidateSource, direction, frameDurationMs
            )
            if (candidateSource == previousSource) break
            if (candidateSource < 0L ||
                candidateSource > clipManager.videoDurationMs
            ) {
                break
            }
            val comp = compositionOfSourceFrame(candidateSource)
            if (comp != null) {
                targetComp = comp
                break
            }
        }

        val target = targetComp ?: return
        if (target == currentPositionMs) return
        currentPositionMs = target.coerceIn(0L, clipManager.getCompositionDurationMs())
        seekToComposition(currentPositionMs)
        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
        updateTimeDisplay(force = true)
    }

    /** 源帧时间落在某个片段内时，返回它在合成时间轴上的位置 */
    private fun compositionOfSourceFrame(sourceMs: Long): Long? {
        var acc = 0L
        for (segment in clipManager.getSegments()) {
            if (sourceMs >= segment.startTime && sourceMs <= segment.endTime) {
                return acc + (sourceMs - segment.startTime)
            }
            acc += segment.endTime - segment.startTime
        }
        return null
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val mins = (totalSeconds % 3600) / 60
        val secs = totalSeconds % 60
        val millis = (ms % 1000) / 10
        return String.format(Locale.US, "%02d:%02d.%02d", mins, secs, millis)
    }

    private fun splitVideo() {
        // currentPositionMs 为合成时间，按所在片段换算后分割
        // 先对齐到帧，再分割，避免切点落在两帧之间
        currentPositionMs = snapCompositionToFrame(currentPositionMs)
        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
        updateTimeDisplay(force = true)
        // 不在此 seek：分割后 rebuildMediaItems 会按 currentPositionMs 定位

        val success = clipManager.splitAtComposition(currentPositionMs)
        if (success) {
            rebuildMediaItems()
            updateTimelineSegments()
            updateUndoRedoButtons()
            showToast("已分割视频")
        } else {
            showToast("无法在此位置分割")
        }
    }

    /**
     * 播放头钳制到 [0, 合成总时长-1]：恰等于总时长会触发 ENDED 回绕到开头；
     * 总时长为 0 时归零，避免 coerceIn 空区间崩溃。
     */
    private fun clampPlayheadToComposition() {
        val compDuration = clipManager.getCompositionDurationMs()
        currentPositionMs = if (compDuration <= 0L) {
            0L
        } else {
            currentPositionMs.coerceIn(0L, compDuration - 1L)
        }
        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
        updateTimeDisplay(force = true)
    }

    /**
     * 片段表变更前记下旧片段表与播放头合成位置，变更后把同一源画面
     * 重映射到新合成位置：删播放头前片段时位置平移、画面不跳；
     * 播放中位置取播放器实时值，暂停取已同步的 currentPositionMs。
     */
    private fun capturePlayheadForRemap(): Pair<List<SegmentSpan>, Long> {
        val position = if (exoPlayer != null) {
            playerCompositionPosition()
        } else {
            currentPositionMs
        }
        return currentSpans() to position
    }

    private fun applyPlayheadRemap(captured: Pair<List<SegmentSpan>, Long>) {
        currentPositionMs = remapCompositionPosition(
            captured.first, currentSpans(), captured.second
        )
        clampPlayheadToComposition()
    }

    private fun deleteSelectedSegment() {
        if (clipManager.getSegments().size <= 1) {
            showToast("当前只剩一个片段，无法删除（请先分割）")
            return
        }

        if (clipManager.getSelectedSegmentIndex() < 0) {
            showToast("请先点击选择要删除的片段")
            return
        }

        val captured = capturePlayheadForRemap()
        val success = clipManager.deleteSelectedSegment()
        if (success) {
            applyPlayheadRemap(captured)
            rebuildMediaItems()
            updateTimelineSegments()
            updateUndoRedoButtons()

            showToast("已删除片段")
        }
    }

    private fun cropVideo() {
        if (!isVideoInfoLoaded) {
            showToast("视频尚未加载完成")
            return
        }
        videoUri?.let {
            // 传已有裁剪作初始框，重开裁剪页不再全幅重做
            val intent = CropActivity.newIntent(
                this, it,
                floatArrayOf(cropLeft, cropTop, cropRight, cropBottom)
            )
            cropActivityLauncher.launch(intent)
        } ?: showToast("视频未加载")
    }

    private fun toggleFullscreen() {
        isFullscreen = !isFullscreen
        applyFullscreenState()
    }

    private fun applyFullscreenState() {
        findViewById<View>(R.id.top_toolbar).visibility =
            if (isFullscreen) View.GONE else View.VISIBLE
        findViewById<View>(R.id.editor_panel).visibility =
            if (isFullscreen) View.GONE else View.VISIBLE

        // 全屏时隐藏系统状态栏，退出时恢复
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (isFullscreen) {
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    private fun undo() {
        if (!clipManager.canUndo()) {
            showToast("没有可撤销的操作")
            return
        }

        val captured = capturePlayheadForRemap()
        val success = clipManager.undo()
        if (success) {
            applyPlayheadRemap(captured)
            rebuildMediaItems()
            updateTimelineSegments()
            updateUndoRedoButtons()
            showToast("已撤销")
        }
    }

    private fun redo() {
        if (!clipManager.canRedo()) {
            showToast("没有可重做的操作")
            return
        }

        val captured = capturePlayheadForRemap()
        val success = clipManager.redo()
        if (success) {
            applyPlayheadRemap(captured)
            rebuildMediaItems()
            updateTimelineSegments()
            updateUndoRedoButtons()
            showToast("已重做")
        }
    }

    private fun updateUndoRedoButtons() {
        btnUndo.isEnabled = clipManager.canUndo()
        btnRedo.isEnabled = clipManager.canRedo()
    }

    private fun updateSaveEnabled() {
        if (::tvSave.isInitialized) {
            tvSave.isEnabled = isVideoInfoLoaded
            tvSave.alpha = if (isVideoInfoLoaded) 1f else 0.5f
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun saveVideo(fromBackPress: Boolean = false) {
        // 未加载/无 URI/无片段时绝不回 RESULT_OK 假成功：
        // 点保存留在本页提示；按返回键则以 RESULT_CANCELED 退出，避免困住用户
        if (videoUri == null || !isVideoInfoLoaded || clipManager.getSegments().isEmpty()) {
            if (fromBackPress) {
                setResult(RESULT_CANCELED)
                finish()
            } else {
                showToast("视频尚未加载完成，无法保存")
            }
            return
        }
        val resultIntent = Intent().apply {
            val trimRange = clipManager.getTrimRange()
            putExtra(EXTRA_START_TIME, (trimRange.start / 1000).toInt())
            putExtra(EXTRA_END_TIME, (trimRange.end / 1000).toInt())
            // 按时间轴顺序回传片段，供转换时 trim + concat 使用
            val segments = clipManager.getSegments()
            val segmentArray = LongArray(segments.size * 2)
            segments.forEachIndexed { index, segment ->
                segmentArray[index * 2] = segment.startTime
                segmentArray[index * 2 + 1] = segment.endTime
            }
            putExtra(EXTRA_SEGMENTS, segmentArray)
            putExtra(EXTRA_VIDEO_URI, videoUri)
            putExtra(EXTRA_SAVE_AND_CONVERT, true)
            putExtra(EXTRA_CROP_LEFT, cropLeft)
            putExtra(EXTRA_CROP_TOP, cropTop)
            putExtra(EXTRA_CROP_RIGHT, cropRight)
            putExtra(EXTRA_CROP_BOTTOM, cropBottom)
            val text = textConfig.sanitized()
            putExtra(EXTRA_TEXT, text.text)
            putExtra(EXTRA_TEXT_COLOR, text.colorArgb)
            putExtra(EXTRA_TEXT_STROKE_ENABLED, text.strokeEnabled)
            putExtra(EXTRA_TEXT_STROKE_COLOR, text.strokeColorArgb)
            putExtra(EXTRA_TEXT_BOLD, text.bold)
            putExtra(EXTRA_TEXT_SIZE_PERCENT, text.sizePercent)
            putExtra(EXTRA_TEXT_POS_X, text.posX)
            putExtra(EXTRA_TEXT_POS_Y, text.posY)
            putExtra(EXTRA_TEXT_OPACITY, text.opacity)
        }
        setResult(RESULT_OK, resultIntent)
        showToast("已保存剪辑参数")
        finish()
    }
}