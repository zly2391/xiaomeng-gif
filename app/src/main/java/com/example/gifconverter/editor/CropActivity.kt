package com.example.gifconverter.editor

import android.content.Context
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.gifconverter.R
import com.example.gifconverter.converter.SettingsManager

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

        fun newIntent(context: Context, videoUri: Uri): Intent {
            return Intent(context, CropActivity::class.java).apply {
                putExtra(EXTRA_VIDEO_URI, videoUri)
            }
        }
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
        initViews()
        setupListeners()
        setupSurfaceHolder()
    }

    override fun onPause() {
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

        // 容器尺寸变化（旋转/分屏）时重新按视频比例摆放预览
        (surfaceView.parent as? View)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyVideoAspectRatio()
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
        val defaultColor = ContextCompat.getColor(this, R.color.grey)
        val selectedColor = ContextCompat.getColor(this, R.color.green_dark)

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
                            val videoSize = player.videoSize
                            if (videoSize.width > 0 && videoSize.height > 0) {
                                videoWidth = videoSize.width
                                videoHeight = videoSize.height
                                // 先按比例摆放预览，再让裁剪层按同一区域计算坐标
                                applyVideoAspectRatio()
                                cropView.setVideoSize(videoSize.width, videoSize.height)
                            }
                            player.play()
                            isPlaying = true
                            updatePlayPauseButton()
                        }
                        Player.STATE_ENDED -> {
                            player.seekTo(0)
                            player.play()
                        }
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    showToast("视频播放出错: ${error.message}")
                    releaseVideo()
                }
            })

            exoPlayer = player
        } catch (e: Exception) {
            Log.e("CropActivity", "视频操作失败", e)
            showToast("无法加载视频: ${e.message}")
        }
    }

    private fun togglePlayback() {
        exoPlayer?.let { player ->
            if (isPlaying) {
                pause()
            } else {
                play()
            }
        }
    }

    private fun play() {
        exoPlayer?.let { player ->
            try {
                player.play()
                isPlaying = true
                updatePlayPauseButton()
            } catch (e: Exception) {
                Log.e("CropActivity", "视频操作失败", e)
                showToast("播放失败")
            }
        }
    }

    private fun pause() {
        exoPlayer?.let { player ->
            try {
                player.pause()
                isPlaying = false
                updatePlayPauseButton()
            } catch (e: Exception) {
                Log.e("CropActivity", "视频操作失败", e)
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
                Log.e("CropActivity", "视频操作失败", e)
            } finally {
                exoPlayer = null
                isPlaying = false
            }
        }
    }

    private fun confirmCrop() {
        val cropRect = cropView.getNormalizedCropRect()

        val left = cropRect[0]
        val top = cropRect[1]
        val right = cropRect[2]
        val bottom = cropRect[3]

        // 确保裁剪区域有效
        if (right <= left || bottom <= top) {
            showToast("裁剪区域无效")
            return
        }

        // 立即持久化：即使编辑页没点保存、或用返回键退出，转换时也能取到裁剪区域
        videoUri?.let {
            SettingsManager(this).savePendingCrop(it.toString(), left, top, right, bottom)
        }

        val resultIntent = Intent().apply {
            putExtra(EXTRA_CROP_LEFT, left)
            putExtra(EXTRA_CROP_TOP, top)
            putExtra(EXTRA_CROP_RIGHT, right)
            putExtra(EXTRA_CROP_BOTTOM, bottom)
            putExtra(EXTRA_VIDEO_URI, videoUri)
        }
        setResult(RESULT_OK, resultIntent)
        finish()
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}