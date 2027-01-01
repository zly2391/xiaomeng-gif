package com.example.gifconverter.editor

import android.content.Context
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.gifconverter.Logger
import com.example.gifconverter.R

/**
 * 自定义裁剪Activity - 使用轻量级实现
 * 不依赖任何第三方裁剪库
 */
class CropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_VIDEO_URI = "video_uri"
        const val EXTRA_CROP_LEFT = "crop_left"
        const val EXTRA_CROP_TOP = "crop_top"
        const val EXTRA_CROP_RIGHT = "crop_right"
        const val EXTRA_CROP_BOTTOM = "crop_bottom"
        const val EXTRA_HAS_INITIAL_CROP = "has_initial_crop"
        // 回传未应用的旋转角，供调用方/日志核对坐标系（E-I11，待真机验证）
        const val EXTRA_ROTATION_DEGREES = "rotation_degrees"

        /**
         * [initialCrop] 为已有归一化裁剪 [left, top, right, bottom]，
         * 重开裁剪页时传回，避免永远全幅重做、确认即覆盖旧裁剪。
         */
        fun newIntent(context: Context, videoUri: Uri, initialCrop: FloatArray? = null): Intent {
            return Intent(context, CropActivity::class.java).apply {
                putExtra(EXTRA_VIDEO_URI, videoUri)
                if (initialCrop != null && initialCrop.size >= 4 &&
                    initialCrop.all { it.isFinite() }
                ) {
                    putExtra(EXTRA_HAS_INITIAL_CROP, true)
                    putExtra(EXTRA_CROP_LEFT, initialCrop[0])
                    putExtra(EXTRA_CROP_TOP, initialCrop[1])
                    putExtra(EXTRA_CROP_RIGHT, initialCrop[2])
                    putExtra(EXTRA_CROP_BOTTOM, initialCrop[3])
                }
            }
        }

        // onSaveInstanceState keys（旋转/进程重建恢复）
        private const val STATE_VIDEO_URI = "state_video_uri"
        private const val STATE_CROP_RECT = "state_crop_rect"
        private const val STATE_ASPECT_RATIO = "state_aspect_ratio"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_WAS_PLAYING = "state_was_playing"
        private const val STATE_VIDEO_WIDTH = "state_video_width"
        private const val STATE_VIDEO_HEIGHT = "state_video_height"
    }

    // 视图
    private lateinit var surfaceView: android.view.SurfaceView
    private lateinit var cropView: CropView
    private lateinit var btnClose: ImageButton
    private lateinit var btnSave: View
    private lateinit var btnPlayPause: ImageButton

    // 视频播放器
    private var exoPlayer: ExoPlayer? = null
    private var isPlaying = false
    private var videoUri: Uri? = null
    // 视频原始尺寸，用于按比例摆放预览，避免拉伸
    private var videoWidth = 0
    private var videoHeight = 0
    // 恢复的播放位置（首次 STATE_READY 时 seek 一次后清掉）
    private var pendingRestorePositionMs = -1L
    // STATE_READY 时是否自动播放：首次进入保持既有自动播放；
    // 恢复时按旋转前状态，用户手动暂停后缓冲恢复也不再自动播放
    private var autoPlayOnReady = true
    // onPause 暂停前是否在播（onSaveInstanceState 在 onPause 之后调用）
    private var wasPlayingBeforePause = false
    // Intent 传入的已有裁剪（归一化），无恢复状态时作为初始框
    private var pendingInitialCrop: FloatArray? = null
    // ExoPlayer 报告的未应用旋转角；显示尺寸按它交换宽高（E-I11）
    private var unappliedRotationDegrees = 0
    // 播放器出错页内重建决策（上限防死循环，与编辑页同一策略）
    private val rebuildPolicy = PlayerRebuildPolicy()
    // 日志统一走 Logger（阶段6，不再直用 android.util.Log）
    private val logger: Logger by lazy { Logger.getInstance(applicationContext) }

    // 宽高比按钮
    private lateinit var btnAspectFree: com.google.android.material.button.MaterialButton
    private lateinit var btnAspect1x1: com.google.android.material.button.MaterialButton
    private lateinit var btnAspect4x3: com.google.android.material.button.MaterialButton
    private lateinit var btnAspect16x9: com.google.android.material.button.MaterialButton
    private lateinit var btnAspect9x16: com.google.android.material.button.MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_crop)

        parseIntentData()
        if (videoUri == null) {
            savedInstanceState?.getString(STATE_VIDEO_URI)?.let { videoUri = Uri.parse(it) }
        }
        if (videoUri == null) {
            showToast("视频未加载")
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        initViews()
        setupListeners()
        // 恢复优先于默认初始化：先设宽高比再设裁剪框，避免 setAspectRatio 重置恢复的框
        if (savedInstanceState != null) {
            restoreState(savedInstanceState)
        } else {
            // 无恢复状态时用调用方传入的已有裁剪作初始框
            pendingInitialCrop?.let { rect ->
                cropView.setNormalizedCropRect(rect[0], rect[1], rect[2], rect[3])
            }
        }
        setupSurfaceHolder()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_VIDEO_URI, videoUri?.toString())
        if (::cropView.isInitialized) {
            cropView.peekNormalizedCropRect()?.let { outState.putFloatArray(STATE_CROP_RECT, it) }
            outState.putString(STATE_ASPECT_RATIO, cropView.getCurrentAspectRatio().name)
        }
        val positionMs = exoPlayer?.currentPosition
            ?: pendingRestorePositionMs.coerceAtLeast(0L)
        outState.putLong(STATE_POSITION_MS, positionMs)
        outState.putBoolean(STATE_WAS_PLAYING, isPlaying || wasPlayingBeforePause)
        outState.putInt(STATE_VIDEO_WIDTH, videoWidth)
        outState.putInt(STATE_VIDEO_HEIGHT, videoHeight)
    }

    private fun restoreState(savedInstanceState: Bundle) {
        videoWidth = savedInstanceState.getInt(STATE_VIDEO_WIDTH, 0)
        videoHeight = savedInstanceState.getInt(STATE_VIDEO_HEIGHT, 0)
        val aspectRatio = savedInstanceState.getString(STATE_ASPECT_RATIO)
            ?.let { name -> runCatching { CropView.AspectRatio.valueOf(name) }.getOrNull() }
            ?: CropView.AspectRatio.FREE
        cropView.setAspectRatio(aspectRatio)
        updateAspectRatioButtons(aspectRatio)
        savedInstanceState.getFloatArray(STATE_CROP_RECT)?.let { rect ->
            if (rect.size >= 4) {
                cropView.setNormalizedCropRect(rect[0], rect[1], rect[2], rect[3])
            }
        }
        pendingRestorePositionMs =
            savedInstanceState.getLong(STATE_POSITION_MS, -1L).coerceAtLeast(-1L)
        autoPlayOnReady = savedInstanceState.getBoolean(STATE_WAS_PLAYING, true)
        updateSaveEnabled()
    }

    override fun onResume() {
        super.onResume()
        wasPlayingBeforePause = false
        updateSaveEnabled()
        // 出错释放后切后台往返也能恢复（旧代码只有 surfaceCreated 一条路）
        if (videoUri != null && exoPlayer == null &&
            ::surfaceView.isInitialized && surfaceView.holder.surface.isValid
        ) {
            prepareVideo()
        }
    }

    override fun onPause() {
        wasPlayingBeforePause = isPlaying
        super.onPause()
        pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseVideo()
    }

    private fun parseIntentData() {
        videoUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_VIDEO_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_VIDEO_URI)
        }
        if (intent.getBooleanExtra(EXTRA_HAS_INITIAL_CROP, false)) {
            val left = intent.getFloatExtra(EXTRA_CROP_LEFT, 0f)
            val top = intent.getFloatExtra(EXTRA_CROP_TOP, 0f)
            val right = intent.getFloatExtra(EXTRA_CROP_RIGHT, 1f)
            val bottom = intent.getFloatExtra(EXTRA_CROP_BOTTOM, 1f)
            // 校验有限性/范围/最小尺寸，非法初始裁剪忽略（回退全幅）
            if (listOf(left, top, right, bottom).all { it.isFinite() } &&
                left >= 0f && top >= 0f && right <= 1f && bottom <= 1f &&
                right - left >= 0.005f && bottom - top >= 0.005f
            ) {
                pendingInitialCrop = floatArrayOf(left, top, right, bottom)
            }
        }
    }

    private fun initViews() {
        surfaceView = findViewById(R.id.surface_view)
        cropView = findViewById(R.id.crop_view)
        btnClose = findViewById(R.id.btn_close)
        btnSave = findViewById(R.id.btn_save)
        btnPlayPause = findViewById(R.id.btn_play_pause)

        // 初始化宽高比按钮
        btnAspectFree = findViewById(R.id.btn_aspect_free)
        btnAspect1x1 = findViewById(R.id.btn_aspect_1_1)
        btnAspect4x3 = findViewById(R.id.btn_aspect_4_3)
        btnAspect16x9 = findViewById(R.id.btn_aspect_16_9)
        btnAspect9x16 = findViewById(R.id.btn_aspect_9_16)

        // 设置初始宽高比
        cropView.setAspectRatio(CropView.AspectRatio.FREE)
        updateAspectRatioButtons(CropView.AspectRatio.FREE)

        // 未就绪前禁用保存，避免把全幅裁剪当成功持久化
        updateSaveEnabled()
        // 裁剪层自身尺寸就绪后刷新保存按钮（容器监听触发时子 View 可能尚未布局）
        cropView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateSaveEnabled()
        }

        // 容器尺寸变化（旋转/分屏）时重新按视频比例摆放预览
        (surfaceView.parent as? View)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyVideoAspectRatio()
            updateSaveEnabled()
        }
    }

    private fun updateSaveEnabled() {
        if (::btnSave.isInitialized && ::cropView.isInitialized) {
            btnSave.isEnabled = cropView.isReady()
        }
    }

    /**
     * 按视频真实比例居中摆放 SurfaceView 和 CropView，避免画面被拉伸
     */
    private fun applyVideoAspectRatio() {
        val container = surfaceView.parent as? View ?: return
        val availableWidth = container.width - container.paddingLeft - container.paddingRight
        val availableHeight = container.height - container.paddingTop - container.paddingBottom
        if (availableWidth <= 0 || availableHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) {
            return
        }

        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val containerAspect = availableWidth.toFloat() / availableHeight.toFloat()

        val targetWidth: Int
        val targetHeight: Int
        if (videoAspect > containerAspect) {
            // 视频更宽：宽度撑满，上下留黑边
            targetWidth = availableWidth
            targetHeight = (availableWidth / videoAspect).toInt()
        } else {
            // 视频更高：高度撑满，左右留黑边
            targetHeight = availableHeight
            targetWidth = (availableHeight * videoAspect).toInt()
        }
        if (targetWidth <= 0 || targetHeight <= 0) return

        listOf<View>(surfaceView, cropView).forEach { view ->
            val params = view.layoutParams
            if (params.width != targetWidth || params.height != targetHeight) {
                params.width = targetWidth
                params.height = targetHeight
                view.layoutParams = params
            }
        }
    }

    private fun setupListeners() {
        // 关闭按钮
        btnClose.setOnClickListener { finish() }

        // 保存按钮
        btnSave.setOnClickListener { confirmCrop() }

        // 播放/暂停按钮
        btnPlayPause.setOnClickListener { togglePlayback() }

        // 宽高比按钮
        btnAspectFree.setOnClickListener {
            cropView.setAspectRatio(CropView.AspectRatio.FREE)
            updateAspectRatioButtons(CropView.AspectRatio.FREE)
        }

        btnAspect1x1.setOnClickListener {
            cropView.setAspectRatio(CropView.AspectRatio.ASPECT_1_1)
            updateAspectRatioButtons(CropView.AspectRatio.ASPECT_1_1)
        }

        btnAspect4x3.setOnClickListener {
            cropView.setAspectRatio(CropView.AspectRatio.ASPECT_4_3)
            updateAspectRatioButtons(CropView.AspectRatio.ASPECT_4_3)
        }

        btnAspect16x9.setOnClickListener {
            cropView.setAspectRatio(CropView.AspectRatio.ASPECT_16_9)
            updateAspectRatioButtons(CropView.AspectRatio.ASPECT_16_9)
        }

        btnAspect9x16.setOnClickListener {
            cropView.setAspectRatio(CropView.AspectRatio.ASPECT_9_16)
            updateAspectRatioButtons(CropView.AspectRatio.ASPECT_9_16)
        }
    }

    private fun updateAspectRatioButtons(selectedRatio: CropView.AspectRatio) {
        val defaultColor = ContextCompat.getColor(this, R.color.editor_text_secondary)
        val selectedColor = ContextCompat.getColor(this, R.color.editor_accent)

        btnAspectFree.setTextColor(if (selectedRatio == CropView.AspectRatio.FREE) selectedColor else defaultColor)
        btnAspect1x1.setTextColor(if (selectedRatio == CropView.AspectRatio.ASPECT_1_1) selectedColor else defaultColor)
        btnAspect4x3.setTextColor(if (selectedRatio == CropView.AspectRatio.ASPECT_4_3) selectedColor else defaultColor)
        btnAspect16x9.setTextColor(if (selectedRatio == CropView.AspectRatio.ASPECT_16_9) selectedColor else defaultColor)
        btnAspect9x16.setTextColor(if (selectedRatio == CropView.AspectRatio.ASPECT_9_16) selectedColor else defaultColor)

        // 更新边框颜色
        btnAspectFree.strokeColor = android.content.res.ColorStateList.valueOf(
            if (selectedRatio == CropView.AspectRatio.FREE) selectedColor else defaultColor
        )
        btnAspect1x1.strokeColor = android.content.res.ColorStateList.valueOf(
            if (selectedRatio == CropView.AspectRatio.ASPECT_1_1) selectedColor else defaultColor
        )
        btnAspect4x3.strokeColor = android.content.res.ColorStateList.valueOf(
            if (selectedRatio == CropView.AspectRatio.ASPECT_4_3) selectedColor else defaultColor
        )
        btnAspect16x9.strokeColor = android.content.res.ColorStateList.valueOf(
            if (selectedRatio == CropView.AspectRatio.ASPECT_16_9) selectedColor else defaultColor
        )
        btnAspect9x16.strokeColor = android.content.res.ColorStateList.valueOf(
            if (selectedRatio == CropView.AspectRatio.ASPECT_9_16) selectedColor else defaultColor
        )
    }

    private fun setupSurfaceHolder() {
        surfaceView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                if (videoUri != null && exoPlayer == null) {
                    prepareVideo()
                }
            }

            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                // Surface 大小改变时，可以调整视频宽高比
            }

            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {}
        })
    }

    private fun prepareVideo() {
        val uri = videoUri ?: return

        try {
            releaseVideo()

            val player = ExoPlayer.Builder(this).build()
            player.setVideoSurfaceView(surfaceView)
            player.volume = 0f
            player.repeatMode = Player.REPEAT_MODE_ONE

            val mediaItem = MediaItem.fromUri(uri)
            player.setMediaItem(mediaItem)
            player.prepare()

            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_IDLE -> {}
                        Player.STATE_BUFFERING -> {}
                        Player.STATE_READY -> {
                            rebuildPolicy.onReady()
                            val videoSize = player.videoSize
                            if (videoSize.width > 0 && videoSize.height > 0) {
                                // E-I11（部分修复，待真机验证）：竖拍视频带
                                // unappliedRotationDegrees，显示宽高需按 90/270 度交换，
                                // 否则预览框与画面转置、归一化裁剪坐标与下游不一致。
                                // 下游 ffmpeg 默认 autorotate 后再 crop，iw/ih 为
                                // 显示方向，故裁剪坐标按显示方向归一化与之对齐；
                                // 但 ExoPlayer Surface 实际呈现方向需真机核对，
                                // 若画面本身已旋转填充，交换可能需调整。
                                unappliedRotationDegrees = videoSize.unappliedRotationDegrees
                                val rotated = unappliedRotationDegrees == 90 ||
                                    unappliedRotationDegrees == 270
                                videoWidth = if (rotated) videoSize.height else videoSize.width
                                videoHeight = if (rotated) videoSize.width else videoSize.height
                                if (rotated) {
                                    logger.i(
                                        "CropActivity",
                                        "视频带旋转 $unappliedRotationDegrees 度，" +
                                            "显示尺寸按 ${videoWidth}x$videoHeight 计算"
                                    )
                                }
                                // 先按比例摆放预览，再让裁剪层按同一区域计算坐标；
                                // setVideoSize 重复回调只映射已有裁剪框，不重置
                                applyVideoAspectRatio()
                                cropView.setVideoSize(videoWidth, videoHeight)
                            }
                            // 恢复的播放位置只 seek 一次，后续缓冲恢复不跳回
                            if (pendingRestorePositionMs >= 0) {
                                player.seekTo(pendingRestorePositionMs)
                                pendingRestorePositionMs = -1L
                            }
                            if (autoPlayOnReady) {
                                player.play()
                                isPlaying = true
                            } else {
                                player.pause()
                                isPlaying = false
                            }
                            updatePlayPauseButton()
                            updateSaveEnabled()
                        }
                        Player.STATE_ENDED -> {
                            player.seekTo(0)
                            player.play()
                        }
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    // 页内重建（重要③同类）：保留位置与播放意图，
                    // 图标复位，重建次数设上限防死循环
                    val positionMs = exoPlayer?.currentPosition ?: 0L
                    val wasPlayWhenReady = exoPlayer?.playWhenReady == true
                    releaseVideo()
                    updatePlayPauseButton()
                    updateSaveEnabled()
                    if (rebuildPolicy.onError(
                            android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        pendingRestorePositionMs = positionMs
                        autoPlayOnReady = wasPlayWhenReady
                        showToast("视频播放出错，正在恢复…")
                        surfaceView.post {
                            if (surfaceView.holder.surface.isValid) {
                                prepareVideo()
                            }
                        }
                    } else {
                        showToast("视频播放出错: ${error.message}，请退出重试")
                    }
                }
            })

            exoPlayer = player
        } catch (e: Exception) {
            logger.e("CropActivity", "视频操作失败", e)
            showToast("无法加载视频: ${e.message}")
        }
    }

    private fun togglePlayback() {
        if (exoPlayer == null) {
            // 出错重建耗尽后点播放可手动再试一次（重置计数）
            rebuildPolicy.onReady()
            if (surfaceView.holder.surface.isValid) prepareVideo()
            return
        }
        exoPlayer?.let { player ->
            if (isPlaying) {
                pause()
            } else {
                play()
            }
        }
    }

    private fun play() {
        autoPlayOnReady = true
        exoPlayer?.let { player ->
            try {
                player.play()
                isPlaying = true
                updatePlayPauseButton()
            } catch (e: Exception) {
                logger.e("CropActivity", "视频操作失败", e)
                showToast("播放失败")
            }
        }
    }

    private fun pause() {
        autoPlayOnReady = false
        exoPlayer?.let { player ->
            try {
                player.pause()
                isPlaying = false
                updatePlayPauseButton()
            } catch (e: Exception) {
                logger.e("CropActivity", "视频操作失败", e)
            }
        }
    }

    private fun updatePlayPauseButton() {
        btnPlayPause.setImageResource(
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun releaseVideo() {
        exoPlayer?.let { player ->
            try {
                player.stop()
                player.release()
            } catch (e: Exception) {
                logger.e("CropActivity", "视频操作失败", e)
            } finally {
                exoPlayer = null
                isPlaying = false
            }
        }
    }

    private fun confirmCrop() {
        if (videoUri == null) {
            showToast("视频未加载")
            return
        }
        // 未就绪时拦截：不持久化全幅裁剪、不回 RESULT_OK，留在本页等待加载
        val cropRect = cropView.getNormalizedCropRect() ?: run {
            showToast("视频尚未加载完成，请稍后再保存")
            return
        }

        val left = cropRect[0]
        val top = cropRect[1]
        val right = cropRect[2]
        val bottom = cropRect[3]

        // 确保裁剪区域有效（有限性/范围/最小尺寸）
        if (!listOf(left, top, right, bottom).all { it.isFinite() } ||
            left < 0f || top < 0f || right > 1f || bottom > 1f ||
            right - left < 0.005f || bottom - top < 0.005f
        ) {
            showToast("裁剪区域无效")
            return
        }

        // 裁剪只经结果回传编辑页确认后生效（阶段3 口径统一）：
        // 不再旁路持久化 pendingCrop，避免文字预览（编辑页确认值）
        // 与导出（旁路值）口径不一致；编辑页返回键同样保存回传。
        val resultIntent = Intent().apply {
            putExtra(EXTRA_CROP_LEFT, left)
            putExtra(EXTRA_CROP_TOP, top)
            putExtra(EXTRA_CROP_RIGHT, right)
            putExtra(EXTRA_CROP_BOTTOM, bottom)
            putExtra(EXTRA_VIDEO_URI, videoUri)
            putExtra(EXTRA_ROTATION_DEGREES, unappliedRotationDegrees)
        }
        setResult(RESULT_OK, resultIntent)
        finish()
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}