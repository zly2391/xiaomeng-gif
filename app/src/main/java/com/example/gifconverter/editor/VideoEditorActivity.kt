package com.example.gifconverter.editor

import android.content.Context
import android.content.Intent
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
import androidx.media3.exoplayer.ExoPlayer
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
        // 起止时间毫秒（阶段6 G29 整秒回传改毫秒，与片段同口径）
        const val EXTRA_START_TIME_MS = "start_time_ms"
        const val EXTRA_END_TIME_MS = "end_time_ms"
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
        // 文字对话框打开中旋转：保存打开前配置，恢复后重开对话框，
        // 取消仍恢复打开前值（旧代码旋转后对话框消失、实时改动
        // 已生效且取消语义丢失）
        private const val STATE_TEXT_DIALOG_OPEN = "state_text_dialog_open"
        private const val STATE_TEXT_BEFORE_PREFIX = "state_text_before_"

        fun newIntent(
            context: Context,
            videoUri: Uri,
            startTimeMs: Long = 0L,
            endTimeMs: Long = 0L
        ): Intent {
            return Intent(context, VideoEditorActivity::class.java).apply {
                putExtra(EXTRA_VIDEO_URI, videoUri)
                putExtra(EXTRA_START_TIME_MS, startTimeMs)
                putExtra(EXTRA_END_TIME_MS, endTimeMs)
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

    // 播放器控制独立为 EditorPlayerController（阶段3），Activity 只装配
    private lateinit var playerController: EditorPlayerController
    private val isPlaying: Boolean
        get() = if (::playerController.isInitialized) {
            playerController.isPlaying
        } else {
            false
        }
    private var currentPositionMs: Long
        get() = if (::playerController.isInitialized) {
            playerController.currentPositionMs
        } else {
            0L
        }
        set(value) {
            if (::playerController.isInitialized) {
                playerController.currentPositionMs = value
            }
        }

    private var videoUri: Uri? = null

    private val clipManager = VideoClipManager()
    private lateinit var logger: Logger

    private var cropLeft = 0f
    private var cropTop = 0f
    private var cropRight = 1f
    private var cropBottom = 1f

    // 剪辑文字叠加配置（预览实时叠加，保存随结果回传主页烧进 GIF）
    private var textConfig = TextOverlayConfig()
    // 文字对话框打开前的配置（对话框打开期间非空，取消时恢复）
    private var textDialogBefore: TextOverlayConfig? = null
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
    private var isFullscreen = false
    // 帧表（帧时间戳+平均帧时长）：吸附/步进/帧号逻辑见 FrameTable
    private val frameTable = FrameTable()
    
    // 打开编辑器时传入的剪辑范围，加载视频信息后需要恢复（避免被 initWithVideo 覆盖）
    private var pendingStartMs: Long = 0L
    private var pendingEndMs: Long = 0L
    // 视频信息（时长/片段模型）是否已加载完成；完成前禁止 prepare 与保存，
    // 避免 Surface 先就绪时预览退化为整段、与片段模型不一致
    private var isVideoInfoLoaded = false
    // 待恢复的编辑状态（loadVideoInfo 成功后应用，优先于 Intent 传入范围）
    private var pendingRestoreState: Bundle? = null
    // 恢复时旋转前是否在播经 playerController.restoreAutoPlay 传递
    // 旋转恢复的时间线缩放（setupTimelineView 时应用，先于缩略图加载定档）
    private var pendingTimelineZoom: Float? = null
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
        val positionMs = if (playerController.isPrepared) {
            playerController.compositionPosition()
        } else {
            currentPositionMs
        }
        outState.putLong(STATE_POSITION_MS, positionMs)
        outState.putBoolean(STATE_WAS_PLAYING, isPlaying || wasPlayingBeforePause)
        outState.putFloat(EXTRA_CROP_LEFT, cropLeft)
        outState.putFloat(EXTRA_CROP_TOP, cropTop)
        outState.putFloat(EXTRA_CROP_RIGHT, cropRight)
        outState.putFloat(EXTRA_CROP_BOTTOM, cropBottom)
        outState.putBoolean(STATE_IS_FULLSCREEN, isFullscreen)
        outState.putString(EXTRA_TEXT, textConfig.sanitized().text)
        textDialogBefore?.let { before ->
            outState.putBoolean(STATE_TEXT_DIALOG_OPEN, true)
            outState.putString(STATE_TEXT_BEFORE_PREFIX + "text", before.text)
            outState.putInt(STATE_TEXT_BEFORE_PREFIX + "color", before.colorArgb)
            outState.putBoolean(
                STATE_TEXT_BEFORE_PREFIX + "stroke", before.strokeEnabled
            )
            outState.putInt(
                STATE_TEXT_BEFORE_PREFIX + "stroke_color", before.strokeColorArgb
            )
            outState.putBoolean(STATE_TEXT_BEFORE_PREFIX + "bold", before.bold)
            outState.putFloat(
                STATE_TEXT_BEFORE_PREFIX + "size", before.sizePercent
            )
            outState.putFloat(STATE_TEXT_BEFORE_PREFIX + "x", before.posX)
            outState.putFloat(STATE_TEXT_BEFORE_PREFIX + "y", before.posY)
            outState.putFloat(
                STATE_TEXT_BEFORE_PREFIX + "opacity", before.opacity
            )
        }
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
        playerController.restoreAutoPlay =
            savedInstanceState.getBoolean(STATE_WAS_PLAYING, false)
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
        if (savedInstanceState.getBoolean(STATE_TEXT_DIALOG_OPEN, false)) {
            val before = TextOverlayConfig(
                text = savedInstanceState.getString(
                    STATE_TEXT_BEFORE_PREFIX + "text"
                ) ?: "",
                colorArgb = savedInstanceState.getInt(
                    STATE_TEXT_BEFORE_PREFIX + "color",
                    TextOverlayConfig().colorArgb
                ),
                strokeEnabled = savedInstanceState.getBoolean(
                    STATE_TEXT_BEFORE_PREFIX + "stroke", true
                ),
                strokeColorArgb = savedInstanceState.getInt(
                    STATE_TEXT_BEFORE_PREFIX + "stroke_color",
                    TextOverlayConfig().strokeColorArgb
                ),
                bold = savedInstanceState.getBoolean(
                    STATE_TEXT_BEFORE_PREFIX + "bold", true
                ),
                sizePercent = savedInstanceState.getFloat(
                    STATE_TEXT_BEFORE_PREFIX + "size",
                    TextOverlayConfig.DEFAULT_SIZE_PERCENT
                ),
                posX = savedInstanceState.getFloat(
                    STATE_TEXT_BEFORE_PREFIX + "x", 0.5f
                ),
                posY = savedInstanceState.getFloat(
                    STATE_TEXT_BEFORE_PREFIX + "y", 0.92f
                ),
                opacity = savedInstanceState.getFloat(
                    STATE_TEXT_BEFORE_PREFIX + "opacity", 1f
                )
            ).sanitized()
            // 恢复后重开对话框继续编辑，取消仍恢复打开前配置
            textOverlayView.post { openTextEditor(before) }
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
        if (isVideoInfoLoaded && !playerController.isPrepared && videoUri != null &&
            surfaceView.holder.surface.isValid
        ) {
            prepareVideo()
        }
    }

    override fun onPause() {
        // 拖动中切后台/旋转：先关 scrubbing，避免解码器保持高工作速率
        playerController.cancelScrubbing("onPause")
        wasPlayingBeforePause = isPlaying
        // 恢复后尚未首次就绪就切到后台：取消自动播放，避免后台出声/播放
        if (playerController.isFirstPrepared) {
            playerController.restoreAutoPlay = false
        }
        super.onPause()
        // 暂停播放并保存当前位置
        playerController.pause()
    }

    override fun onStop() {
        super.onStop()
        playerController.cancelScrubbing("onStop")
        // 停止播放但保留播放器实例（配置变更时可快速恢复）
        playerController.pausePlayerOnly(resetIcon = true)
        handler.removeCallbacks(updateTimelineRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::playerController.isInitialized) {
            handler.removeCallbacks(updateTimelineRunnable)
            playerController.release()
        }
        handler.removeCallbacksAndMessages(null)
    }

    private fun setupWindow() {
        val window = window
        // 常亮仅播放期间（阶段6 S11）：onPlayingChanged 里开关，
        // 不再进编辑页就常亮耗电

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
        
        pendingStartMs = intent.getLongExtra(EXTRA_START_TIME_MS, 0L)
            .coerceAtLeast(0L)
        pendingEndMs = intent.getLongExtra(EXTRA_END_TIME_MS, 0L)
            .coerceAtLeast(0L)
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
        playerController = EditorPlayerController(
            context = this,
            surfaceView = surfaceView,
            clipManager = clipManager,
            logger = logger,
            handler = handler,
            callbacks = object : EditorPlayerController.Callbacks {
                override fun onPlayingChanged(isPlaying: Boolean) {
                    runOnUiThread {
                        if (isPlaying) {
                            window.addFlags(
                                android.view.WindowManager.LayoutParams
                                    .FLAG_KEEP_SCREEN_ON
                            )
                        } else {
                            window.clearFlags(
                                android.view.WindowManager.LayoutParams
                                    .FLAG_KEEP_SCREEN_ON
                            )
                        }
                        btnPlayPause.setImageResource(
                            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                        )
                    }
                    handler.removeCallbacks(updateTimelineRunnable)
                    if (isPlaying) {
                        handler.post(updateTimelineRunnable)
                    }
                }

                override fun onVideoSizeReady(player: ExoPlayer) {
                    runOnUiThread { adjustVideoAspectRatioForPlayer(player) }
                }

                override fun onFirstReady(positionMs: Long) {
                    timelineView.setCurrentPosition(positionMs, forceRedraw = true)
                    updateTimeDisplay(force = true)
                }

                override fun onPositionChanged(positionMs: Long) {
                    timelineView.setCurrentPosition(positionMs, forceRedraw = true)
                }

                override fun onToast(message: String) {
                    runOnUiThread { showToast(message) }
                }

                override fun timelinePixelsPerMs(): Float? =
                    if (::timelineView.isInitialized) {
                        timelineView.currentPixelsPerMs
                    } else {
                        null
                    }

                override fun density(): Float =
                    resources.displayMetrics.density

                override fun onScrubbingCancelled() {
                    isDragging = false
                }
            }
        )

        // 视频信息加载完成前禁用保存，避免回传空片段假成功
        updateSaveEnabled()

        // 全屏/退出全屏会改变预览容器尺寸，重新按视频比例摆放画面
        videoWrapper.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                playerController.player?.let { adjustVideoAspectRatioForPlayer(it) }
                updateTextOverlayFrame()
            }
        }
        
        // 添加 SurfaceHolder 回调，确保 Surface 准备好后再初始化 ExoPlayer
        surfaceView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                // Surface 创建时，如果视频信息已加载且 ExoPlayer 未初始化，准备视频；
                // 未加载完成时不 prepare，loadVideoInfo 完成后会触发准备
                if (isVideoInfoLoaded && videoUri != null && !playerController.isPrepared) {
                    prepareVideo()
                }
            }

            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                // Surface 大小改变时调整视频宽高比
                playerController.player?.let { adjustVideoAspectRatioForPlayer(it) }
            }

            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                // Surface 销毁时暂停播放
                playerController.pausePlayerOnly()
            }
        })
    }

    private fun setupListeners() {
        btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        btnPlayPause.setOnClickListener { playerController.togglePlayback() }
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
                if (isDragging && playerController.isPrepared &&
                    playerController.recordScrubSeek()
                ) {
                    playerController.seekToComposition(currentPositionMs)
                }
            }

            override fun onDraggingStart() {
                isDragging = true
                handler.removeCallbacks(updateTimelineRunnable)
                playerController.beginScrubbing()
            }

            override fun onDraggingEnd() {
                isDragging = false

                // 松手后对齐到真实帧，保证预览帧与导出帧一致
                currentPositionMs = snapCompositionToFrame(currentPositionMs)
                timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
                updateTimeDisplay(force = true)

                // 先关 scrubbing 再做最终精确 seek（拖动容差不影响落点帧），
                // 拖动前在播的恢复播放、暂停的保持暂停
                val resumePlaying = playerController.endScrubbing()
                playerController.player?.let { player ->
                    playerController.seekToComposition(currentPositionMs)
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
                playerController.seekToComposition(currentPositionMs)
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
        val uri = videoUri ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val info = FrameTable.probeVideoInfo(this@VideoEditorActivity, uri)
                val durationMs = info.durationMs
                // 帧表扫描可能多达 12 万帧，不阻塞打开编辑器：
                // 先完成 UI 初始化，之后再异步补帧表
                withContext(Dispatchers.Main) {
                    if (isDestroyed || isFinishing) return@withContext
                    frameTable.frameDurationMs = info.frameDurationMs
                    // 恢复的编辑状态优先；无恢复状态或恢复数据非法时，
                    // 按传入的剪辑范围建首片段（而非 0..duration）
                    val restoreBundle = pendingRestoreState
                    pendingRestoreState = null
                    val restored = restoreBundle != null && clipManager.restoreState(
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
                            logger.w(
                                "VideoEditorActivity",
                                "保存的编辑状态非法，回退到传入剪辑范围"
                            )
                        }
                        clipManager.initWithVideo(
                            durationMs, pendingStartMs, pendingEndMs
                        )
                        currentPositionMs = 0L
                        playerController.restoreAutoPlay = false
                    }
                    currentPositionMs = currentPositionMs.coerceIn(
                        0L, clipManager.getCompositionDurationMs()
                    )
                    isVideoInfoLoaded = true
                    updateSaveEnabled()
                    updateUndoRedoButtons()
                    updateTimeDisplay(force = true)
                    setupTimelineView()
                    timelineView.setCurrentPosition(
                        currentPositionMs, forceRedraw = true
                    )

                    // 片段模型已就绪后再准备预览，保证预览与模型一致；
                    // 若播放器已存在（异常时序），无条件按片段重建播放列表
                    if (!playerController.isPrepared &&
                        surfaceView.holder.surface.isValid
                    ) {
                        prepareVideo()
                    } else if (playerController.isPrepared) {
                        playerController.rebuildMediaItems(videoUri)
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
            }
        }
    }

    private fun setupTimelineView() {
        // 先恢复缩放再加载缩略图，首档即按恢复档位解码不浪费
        pendingTimelineZoom?.let { timelineView.setPixelsPerMs(it) }
        pendingTimelineZoom = null
        // 先给片段再加载缩略图，首轮可见区中心按恢复位置的源时间，
        // 不再恒为 0（恢复到后段时首屏图最后才解）
        updateTimelineSegments()
        videoUri?.let {
            timelineView.setVideoUri(
                it, clipManager.videoDurationMs,
                initialPositionMs = currentPositionMs,
                initialCenterSourceMs = clipManager.compositionToSource(currentPositionMs)
            )
        }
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
        playerController.prepare(uri)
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
    private fun openTextEditor(beforeOverride: TextOverlayConfig? = null) {
        val before = beforeOverride ?: textConfig
        textDialogBefore = before
        TextEditDialog.show(
            context = this,
            initial = before,
            onLiveChange = { updated ->
                textConfig = updated
                textOverlayView.setConfig(updated)
                updateTextOverlayFrame()
            },
            onConfirm = { confirmed ->
                textDialogBefore = null
                textConfig = confirmed
                textOverlayView.setConfig(confirmed)
                if (confirmed.isActive) {
                    showToast("文字已设置，可拖动位置、双指缩放大小")
                }
            },
            onCancel = {
                textDialogBefore = null
                textConfig = before
                textOverlayView.setConfig(before)
            }
        )
    }

    /** 把合成时间对齐到源视频的帧边界，保证预览停下的帧就是导出会取的帧 */
    private fun snapCompositionToFrame(compositionMs: Long): Long =
        frameTable.snapComposition(clipManager.getSegments(), compositionMs)

    /**
     * UI 就绪后异步补帧表：扫描期间检查取消，CancellationException 单独
     * rethrow 不吞；Activity 已销毁时不操作 View。
     */
    private fun loadFrameTimestampsAsync(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val frames = FrameTable.loadTimestamps(
                    this@VideoEditorActivity, uri,
                    frameTable.frameDurationMs, logger
                ) { isActive }
                withContext(Dispatchers.Main) {
                    if (!isActive || isDestroyed || isFinishing) return@withContext
                    frameTable.timestampsMs = frames
                    updateTimeDisplay(force = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w("VideoEditorActivity", "异步读取帧时间戳失败，退回平均帧率", e)
            }
        }
    }

    private fun updateTimelinePosition() {
        if (playerController.isPrepared) {
            try {
                currentPositionMs = playerController.compositionPosition()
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
        tvFrameInfo.text = frameTable.frameInfoText(
            clipManager.compositionToSource(currentPositionMs)
        )
    }

    /** 单帧步进：优先用真实帧时间戳，跨片段时自动跳过被删除的区间 */
    private fun stepFrame(direction: Int) {
        if (clipManager.getSegments().isEmpty()) return
        playerController.pause()
        val target = frameTable.stepTargetComposition(
            segments = clipManager.getSegments(),
            compositionMs = currentPositionMs,
            direction = direction,
            videoDurationMs = clipManager.videoDurationMs,
            compositionToSource = clipManager::compositionToSource
        ) ?: return
        if (target == currentPositionMs) return
        // 钳到总时长-1：步进到末尾恰等于总时长会触发 ENDED 回绕
        currentPositionMs = clampPlayheadMs(
            target, clipManager.getCompositionDurationMs()
        )
        playerController.seekToComposition(currentPositionMs)
        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
        updateTimeDisplay(force = true)
    }

    private fun formatTime(ms: Long): String = formatEditorTime(ms)

    private fun splitVideo() {
        // currentPositionMs 为合成时间，按所在片段换算后分割
        // 先对齐到帧，再分割，避免切点落在两帧之间
        currentPositionMs = snapCompositionToFrame(currentPositionMs)
        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
        updateTimeDisplay(force = true)
        // 不在此 seek：分割后 rebuildMediaItems 会按 currentPositionMs 定位

        if (clipManager.getSegments().size >= VideoClipManager.MAX_SEGMENTS) {
            showToast("片段数已达上限（${VideoClipManager.MAX_SEGMENTS} 段），无法继续分割")
            return
        }
        val success = clipManager.splitAtComposition(currentPositionMs)
        if (success) {
            playerController.rebuildMediaItems(videoUri)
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
        currentPositionMs = clampPlayheadMs(
            currentPositionMs, clipManager.getCompositionDurationMs()
        )
        timelineView.setCurrentPosition(currentPositionMs, forceRedraw = true)
        updateTimeDisplay(force = true)
    }

    /**
     * 片段表变更前记下旧片段表与播放头合成位置，变更后把同一源画面
     * 重映射到新合成位置：删播放头前片段时位置平移、画面不跳；
     * 播放中位置取播放器实时值，暂停取已同步的 currentPositionMs。
     */
    private fun capturePlayheadForRemap(): Pair<List<SegmentSpan>, Long> {
        val position = if (playerController.isPrepared) {
            playerController.compositionPosition()
        } else {
            currentPositionMs
        }
        return playerController.currentSpans() to position
    }

    private fun applyPlayheadRemap(captured: Pair<List<SegmentSpan>, Long>) {
        currentPositionMs = remapCompositionPosition(
            captured.first, playerController.currentSpans(), captured.second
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
            playerController.rebuildMediaItems(videoUri)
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
            playerController.rebuildMediaItems(videoUri)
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
            playerController.rebuildMediaItems(videoUri)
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
            putExtra(EXTRA_START_TIME_MS, trimRange.start)
            putExtra(EXTRA_END_TIME_MS, trimRange.end)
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