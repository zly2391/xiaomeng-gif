package com.example.gifconverter

import android.Manifest
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.ConversionResult
import com.example.gifconverter.converter.ConversionStage
import com.example.gifconverter.converter.SettingsManager
import com.example.gifconverter.converter.VideoConverter
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.estimator.SampleEstimator
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.VideoEditorActivity
import com.example.gifconverter.exception.AppException
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var logger: Logger
    private lateinit var binaryManager: BinaryManager
    private lateinit var settingsManager: SettingsManager
    private lateinit var videoConverter: VideoConverter

    private lateinit var toolbar: androidx.appcompat.widget.Toolbar
    private lateinit var emptyState: LinearLayout
    private lateinit var progressOverlay: FrameLayout

    private lateinit var btnSelectVideo: MaterialButton
    private lateinit var btnConvert: MaterialButton
    private var isConverting = false

    // 体积预估：粗估即时显示，抽样预估用户点按钮触发（不随参数变化自动跑）
    private lateinit var estimateRow: LinearLayout
    private lateinit var tvSizeEstimate: TextView
    private lateinit var btnEstimate: MaterialButton
    private var isEstimating = false
    private var estimateJob: Job? = null
    private val estimateCache = SampleEstimator.EstimateCache()
    // 刷新序号：参数/选片变化后旧的异步粗估结果不得覆盖新显示
    private var estimateGeneration = 0
    // 抽样用的源视频副本缓存（同一选片重复预估不重拷），temp_video_ 前缀
    // 与既有过期清理规则一致；正式转换仍走自己的复制路径
    private var estimateTempVideo: File? = null
    private var estimateTempVideoUri: String? = null
    // EstimateCache 内部字段私有，无法读回 key/bytes/exact 做状态保存与
    // 重选回滚，故在主页镜像最近一次抽样缓存（put/clear 必须走下方 helper）
    private var estimateCacheKey: String? = null
    private var estimateCacheBytes = 0L
    private var estimateCacheExact = false
    private lateinit var tvProgress: TextView
    private lateinit var tvProgressDetail: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnCancelConversion: MaterialButton

    // 正式转换不在 Activity 作用域跑：见文件末尾 ConversionHolder
    // （application 作用域持有者），Activity 重建后接回进度/结果

    private companion object {
        const val REQUEST_WRITE_EXTERNAL_STORAGE = 1001
        // 抽样预估总超时：样本约 2 秒，60 秒足够慢速设备；超时回退粗估
        const val SAMPLE_ESTIMATE_TIMEOUT_MS = 60_000L
        // onSaveInstanceState 前缀：state_ 当前选片，pending_ 重选未确认前的旧选片
        const val STATE_PREFIX = "state_"
        const val PENDING_PREFIX = "pending_"
        const val KEY_PENDING_NEW_URI = "pending_new_uri"
        const val KEY_PENDING_NEW_DURATION = "pending_new_duration"
        const val KEY_PENDING_CROP_EXISTED = "pending_crop_existed_at_pick"
    }

    private var videoUri: Uri? = null
    private var videoDuration = 0

    private var segmentStart = 0
    private var segmentEnd = 0
    // 编辑器返回的片段（毫秒，按时间轴顺序）
    private var segments: List<TimeRange> = emptyList()

    private var cropLeft = 0f
    private var cropTop = 0f
    private var cropRight = 1f
    private var cropBottom = 1f
    // 剪辑页回传的文字叠加（单次编辑内容，不进设置持久化）
    private var textOverlay = TextOverlayConfig()

    // 重选未确认状态：选片回调只登记待确认新视频并保存选片前快照，
    // 不覆盖现有选片/片段/裁剪/文字/预估；编辑器确认才成套提交，
    // 取消则按快照完整回滚（首次选片快照为空状态，回滚后仍为空）
    private var pendingReselectSnapshot: MainSelectionSnapshot? = null
    private var pendingNewVideoUri: Uri? = null
    private var pendingNewVideoDuration = 0
    // 选片时新 Uri 是否已有 pendingCrop：区分编辑器内新设裁剪与
    // 重选同一视频时残留的旧裁剪（后者提交时须清，前者须保留）
    private var pendingCropExistedAtPick = false

    private fun putEstimateCache(key: String, bytes: Long, exact: Boolean) {
        estimateCache.put(key, bytes, exact)
        estimateCacheKey = key
        estimateCacheBytes = bytes
        estimateCacheExact = exact
    }

    private fun clearEstimateCache() {
        estimateCache.clear()
        estimateCacheKey = null
        estimateCacheBytes = 0L
        estimateCacheExact = false
    }

    private val videoPickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            try {
                val pickedUri = it.data?.data
                if (pickedUri == null) {
                    showToast("未选择视频")
                    return@registerForActivityResult
                }
                // 持久化URI权限，方便以后访问（授权与本次 Intent 绑定，
                // 须立即取；即使之后编辑器取消回滚，多留一份读授权无害）
                try {
                    contentResolver.takePersistableUriPermission(
                        pickedUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    logger.d("MainActivity", "URI权限已持久化")
                } catch (e: Exception) {
                    logger.w("MainActivity", "无法持久化URI权限", e)
                }
                // 不立即覆盖现有状态：先存选片前快照，新视频打开编辑器，
                // 编辑器确认才提交（见 commitEditorResult），取消完整回滚。
                // pendingCrop 同理不在此刻清除，避免取消后旧视频裁剪被清掉；
                // 推迟到编辑器确认提交时清（且防误删编辑器内新设的裁剪）。
                pendingReselectSnapshot = captureSelectionSnapshot()
                pendingNewVideoUri = pickedUri
                pendingNewVideoDuration = 0
                pendingCropExistedAtPick =
                    settingsManager.getPendingCrop(pickedUri.toString()) != null
                openTrimActivity(pickedUri)
            } catch (e: Exception) {
                logger.e("MainActivity", "处理视频选择失败", e)
                showToast("选择视频失败，请重试")
            }
        }
        // 选片器本身取消：现有状态从未被改动，无需回滚
    }

    private val trimLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        when (resolveEditorReturnAction(
            hasPendingReselect = pendingReselectSnapshot != null,
            editorConfirmed = result.resultCode == RESULT_OK
        )) {
            EditorReturnAction.COMMIT_NEW_SELECTION -> {
                val data = result.data
                if (data == null) {
                    logger.w("MainActivity", "编辑器确认但无回传数据，回滚选片前状态")
                    rollbackPendingReselect()
                    showToast("无法打开视频，请重试")
                } else {
                    commitEditorResult(data)
                }
            }
            EditorReturnAction.ROLLBACK_PREVIOUS_SELECTION -> {
                logger.i("MainActivity", "编辑器取消，回滚选片前状态")
                rollbackPendingReselect()
            }
            EditorReturnAction.KEEP_CURRENT_SELECTION -> {
                // 无待确认重选（如进程重建后快照已失）：不改动当前状态
                logger.w("MainActivity", "编辑器返回但无待确认重选，保持当前状态")
            }
        }
    }

    /** 当前选片全套状态快照（segments 深拷贝，TimeRange 字段可变） */
    private fun captureSelectionSnapshot(): MainSelectionSnapshot = MainSelectionSnapshot(
        videoUriString = videoUri?.toString(),
        videoDuration = videoDuration,
        segmentStart = segmentStart,
        segmentEnd = segmentEnd,
        segments = segments.map { TimeRange(it.start, it.end) },
        cropLeft = cropLeft,
        cropTop = cropTop,
        cropRight = cropRight,
        cropBottom = cropBottom,
        textOverlay = textOverlay,
        estimateKey = estimateCacheKey,
        estimateBytes = estimateCacheBytes,
        estimateExact = estimateCacheExact
    )

    /** 把快照成套写回主页状态（含抽样预估缓存镜像），不触碰 pendingCrop */
    private fun applySelectionSnapshot(snapshot: MainSelectionSnapshot) {
        videoUri = snapshot.videoUriString?.let { Uri.parse(it) }
        videoDuration = snapshot.videoDuration
        segmentStart = snapshot.segmentStart
        segmentEnd = snapshot.segmentEnd
        segments = snapshot.segments.map { TimeRange(it.start, it.end) }
        cropLeft = snapshot.cropLeft
        cropTop = snapshot.cropTop
        cropRight = snapshot.cropRight
        cropBottom = snapshot.cropBottom
        textOverlay = snapshot.textOverlay.sanitized()
        clearEstimateCache()
        val key = snapshot.estimateKey
        if (key != null && snapshot.estimateBytes > 0L) {
            putEstimateCache(key, snapshot.estimateBytes, snapshot.estimateExact)
        }
        estimateGeneration++
    }

    /**
     * 编辑器确认：成套提交新视频状态。此刻才清旧预估缓存/抽样副本与
     * 旧 pendingCrop——但若用户在编辑器内已为新视频设了裁剪
     * （pendingCrop 归属新 Uri），不得误删，故先判归属再清。
     */
    private fun commitEditorResult(data: Intent) {
        val editorUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableExtra(VideoEditorActivity.EXTRA_VIDEO_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableExtra<Uri>(VideoEditorActivity.EXTRA_VIDEO_URI)
        }
        val newUri = editorUri ?: pendingNewVideoUri
        val newDuration = pendingNewVideoDuration
        val cropExistedAtPick = pendingCropExistedAtPick
        pendingReselectSnapshot = null
        pendingNewVideoUri = null
        pendingNewVideoDuration = 0
        pendingCropExistedAtPick = false

        // 新视频：清除上一次的体积预估，避免串用（推迟到确认提交才清）
        clearEstimateCache()
        deleteEstimateTempVideo()
        estimateGeneration++
        val editorSetPendingCrop = !cropExistedAtPick && newUri != null &&
            settingsManager.getPendingCrop(newUri.toString()) != null
        if (!editorSetPendingCrop) {
            settingsManager.clearPendingCrop()
        }

        videoUri = newUri
        videoDuration = newDuration
        segmentStart = data.getIntExtra(VideoEditorActivity.EXTRA_START_TIME, 0)
        segmentEnd = data.getIntExtra(VideoEditorActivity.EXTRA_END_TIME, newDuration)
        segments = parseSegmentArray(data.getLongArrayExtra(VideoEditorActivity.EXTRA_SEGMENTS))

        cropLeft = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_LEFT, 0f)
        cropTop = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_TOP, 0f)
        cropRight = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_RIGHT, 1f)
        cropBottom = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_BOTTOM, 1f)
        textOverlay = TextOverlayConfig(
            text = data.getStringExtra(VideoEditorActivity.EXTRA_TEXT) ?: "",
            colorArgb = data.getIntExtra(
                VideoEditorActivity.EXTRA_TEXT_COLOR, TextOverlayConfig().colorArgb
            ),
            strokeEnabled = data.getBooleanExtra(
                VideoEditorActivity.EXTRA_TEXT_STROKE_ENABLED, true
            ),
            strokeColorArgb = data.getIntExtra(
                VideoEditorActivity.EXTRA_TEXT_STROKE_COLOR,
                TextOverlayConfig().strokeColorArgb
            ),
            bold = data.getBooleanExtra(VideoEditorActivity.EXTRA_TEXT_BOLD, true),
            sizePercent = data.getFloatExtra(
                VideoEditorActivity.EXTRA_TEXT_SIZE_PERCENT,
                TextOverlayConfig.DEFAULT_SIZE_PERCENT
            ),
            posX = data.getFloatExtra(VideoEditorActivity.EXTRA_TEXT_POS_X, 0.5f),
            posY = data.getFloatExtra(VideoEditorActivity.EXTRA_TEXT_POS_Y, 0.92f),
            opacity = data.getFloatExtra(VideoEditorActivity.EXTRA_TEXT_OPACITY, 1f)
        ).sanitized()
        if (textOverlay.isActive) {
            logger.i(
                "MainActivity",
                "剪辑文字: 颜色=${TextOverlayConfig.hexOf(textOverlay.colorArgb)} " +
                    "字号=${textOverlay.sizePercent}% 位置=" +
                    "${textOverlay.posX},${textOverlay.posY}"
            )
        }

        if (newUri != null && newDuration <= 0) {
            // 打开编辑器前时长没读到：后台补读，读到再钳制片段并刷新
            lifecycleScope.launch {
                val duration = withContext(Dispatchers.IO) { getVideoDuration(newUri) }
                if (videoUri == newUri) {
                    videoDuration = duration
                    if (segmentEnd <= segmentStart || segmentEnd > duration) {
                        segmentEnd = duration
                    }
                    updateUI()
                }
            }
        }
        updateUI()
    }

    /**
     * 编辑器取消/打开失败：完整回滚选片前状态并刷新。
     * 若用户在编辑器内为新视频设过裁剪，pendingCrop 已被改指向新 Uri，
     * 旧视频的 pendingCrop 随之丢失；用快照裁剪值恢复一份等价的
     * pendingCrop（currentConfigs 以 pendingCrop 优先，值与快照一致）。
     * 抽样副本文件未被删除，回滚后仍与旧选片对应，可继续复用。
     */
    private fun rollbackPendingReselect() {
        val snapshot = pendingReselectSnapshot
        pendingReselectSnapshot = null
        pendingNewVideoUri = null
        pendingNewVideoDuration = 0
        pendingCropExistedAtPick = false
        if (snapshot == null) {
            updateUI()
            return
        }
        applySelectionSnapshot(snapshot)
        val oldUri = snapshot.videoUriString
        if (oldUri != null && settingsManager.getPendingCrop(oldUri) == null) {
            settingsManager.savePendingCrop(
                oldUri,
                snapshot.cropLeft, snapshot.cropTop,
                snapshot.cropRight, snapshot.cropBottom
            )
        }
        updateUI()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        setupWindow()
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.bottom_bar).applyBottomSystemBarPadding()

        // 一律用 applicationContext 构造，避免长生命周期对象持有 Activity
        logger = Logger.getInstance(applicationContext)
        binaryManager = BinaryManager(applicationContext)
        settingsManager = SettingsManager(applicationContext)
        videoConverter = VideoConverter(applicationContext)

        logger.i("MainActivity", "应用启动")
        logger.d("BinaryManager", binaryManager.getBinaryInfo())

        // 在初始化 binaryManager 之后再清理文件
        cleanupOldFiles()

        initViews()
        setupListeners()

        // 旋转已由 configChanges 避免重建；进程重建/其他配置变化靠这里恢复
        // 选片全套状态（含重选未确认快照），再接回转换持有者进度/结果
        if (savedInstanceState != null) {
            restoreSavedState(savedInstanceState)
        }
        updateUI()
        observeConversionHolder()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        writeSnapshotToBundle(outState, STATE_PREFIX, captureSelectionSnapshot())
        pendingReselectSnapshot?.let { snapshot ->
            writeSnapshotToBundle(outState, PENDING_PREFIX, snapshot)
            outState.putString(KEY_PENDING_NEW_URI, pendingNewVideoUri?.toString())
            outState.putInt(KEY_PENDING_NEW_DURATION, pendingNewVideoDuration)
            outState.putBoolean(
                KEY_PENDING_CROP_EXISTED, pendingCropExistedAtPick
            )
        }
    }

    private fun restoreSavedState(savedInstanceState: Bundle) {
        readSnapshotFromBundle(savedInstanceState, STATE_PREFIX)?.let { snapshot ->
            applySelectionSnapshot(snapshot)
            logger.i(
                "MainActivity",
                "已恢复选片状态: uri=${snapshot.videoUriString != null} " +
                    "片段=${snapshot.segments.size} 时长=${snapshot.videoDuration}s"
            )
        }
        pendingReselectSnapshot =
            readSnapshotFromBundle(savedInstanceState, PENDING_PREFIX)
        if (pendingReselectSnapshot != null) {
            pendingNewVideoUri =
                savedInstanceState.getString(KEY_PENDING_NEW_URI)?.let { Uri.parse(it) }
            pendingNewVideoDuration =
                savedInstanceState.getInt(KEY_PENDING_NEW_DURATION, 0)
            pendingCropExistedAtPick =
                savedInstanceState.getBoolean(KEY_PENDING_CROP_EXISTED, false)
        }
    }

    /** 快照全部字段落 Bundle：Uri/时长/起止/片段/裁剪四值/文字全字段/预估缓存 */
    private fun writeSnapshotToBundle(
        bundle: Bundle,
        prefix: String,
        snapshot: MainSelectionSnapshot
    ) {
        bundle.putBoolean(prefix + "has_snapshot", true)
        bundle.putString(prefix + "video_uri", snapshot.videoUriString)
        bundle.putInt(prefix + "video_duration", snapshot.videoDuration)
        bundle.putInt(prefix + "segment_start", snapshot.segmentStart)
        bundle.putInt(prefix + "segment_end", snapshot.segmentEnd)
        bundle.putLongArray(prefix + "segments", flattenSegments(snapshot.segments))
        bundle.putFloat(prefix + "crop_left", snapshot.cropLeft)
        bundle.putFloat(prefix + "crop_top", snapshot.cropTop)
        bundle.putFloat(prefix + "crop_right", snapshot.cropRight)
        bundle.putFloat(prefix + "crop_bottom", snapshot.cropBottom)
        val text = snapshot.textOverlay
        bundle.putString(prefix + "text", text.text)
        bundle.putInt(prefix + "text_color", text.colorArgb)
        bundle.putBoolean(prefix + "text_stroke_enabled", text.strokeEnabled)
        bundle.putInt(prefix + "text_stroke_color", text.strokeColorArgb)
        bundle.putBoolean(prefix + "text_bold", text.bold)
        bundle.putFloat(prefix + "text_size_percent", text.sizePercent)
        bundle.putFloat(prefix + "text_pos_x", text.posX)
        bundle.putFloat(prefix + "text_pos_y", text.posY)
        bundle.putFloat(prefix + "text_opacity", text.opacity)
        bundle.putString(prefix + "estimate_key", snapshot.estimateKey)
        bundle.putLong(prefix + "estimate_bytes", snapshot.estimateBytes)
        bundle.putBoolean(prefix + "estimate_exact", snapshot.estimateExact)
    }

    private fun readSnapshotFromBundle(
        bundle: Bundle,
        prefix: String
    ): MainSelectionSnapshot? {
        if (!bundle.getBoolean(prefix + "has_snapshot", false)) return null
        val defaults = TextOverlayConfig()
        return MainSelectionSnapshot(
            videoUriString = bundle.getString(prefix + "video_uri"),
            videoDuration = bundle.getInt(prefix + "video_duration", 0),
            segmentStart = bundle.getInt(prefix + "segment_start", 0),
            segmentEnd = bundle.getInt(prefix + "segment_end", 0),
            segments = parseSegmentArray(bundle.getLongArray(prefix + "segments")),
            cropLeft = bundle.getFloat(prefix + "crop_left", 0f),
            cropTop = bundle.getFloat(prefix + "crop_top", 0f),
            cropRight = bundle.getFloat(prefix + "crop_right", 1f),
            cropBottom = bundle.getFloat(prefix + "crop_bottom", 1f),
            textOverlay = TextOverlayConfig(
                text = bundle.getString(prefix + "text") ?: "",
                colorArgb = bundle.getInt(prefix + "text_color", defaults.colorArgb),
                strokeEnabled = bundle.getBoolean(prefix + "text_stroke_enabled", true),
                strokeColorArgb = bundle.getInt(
                    prefix + "text_stroke_color", defaults.strokeColorArgb
                ),
                bold = bundle.getBoolean(prefix + "text_bold", true),
                sizePercent = bundle.getFloat(
                    prefix + "text_size_percent", defaults.sizePercent
                ),
                posX = bundle.getFloat(prefix + "text_pos_x", defaults.posX),
                posY = bundle.getFloat(prefix + "text_pos_y", defaults.posY),
                opacity = bundle.getFloat(prefix + "text_opacity", defaults.opacity)
            ).sanitized(),
            estimateKey = bundle.getString(prefix + "estimate_key"),
            estimateBytes = bundle.getLong(prefix + "estimate_bytes", 0L),
            estimateExact = bundle.getBoolean(prefix + "estimate_exact", false)
        )
    }

    /**
     * 接回 application 作用域转换持有者：Running 恢复进度遮罩，
     * Finished 先原子消费（只消费一次）再弹窗/提示，重建不重复弹。
     */
    private fun observeConversionHolder() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ConversionHolder.state.collect { state ->
                    when (state) {
                        is ConversionHolder.State.Idle -> {
                            if (isConverting) {
                                isConverting = false
                                progressOverlay.visibility = View.GONE
                            }
                        }
                        is ConversionHolder.State.Running -> {
                            isConverting = true
                            progressOverlay.visibility = View.VISIBLE
                            progressBar.isIndeterminate = false
                            progressBar.progress = state.percent
                            tvProgress.text = state.title
                            tvProgressDetail.text = state.detail
                        }
                        is ConversionHolder.State.Finished -> {
                            if (ConversionHolder.consumeFinished(state.id)) {
                                handleConversionOutcome(state.outcome)
                            }
                        }
                    }
                }
            }
        }
    }

    /** 转换结局：成功清选片（保持现有体验），失败/取消/导出失败保留可重试 */
    private fun handleConversionOutcome(outcome: ConversionHolder.Outcome) {
        if (shouldClearSelectionOnOutcome(outcome.kind)) {
            finishConversionClearingSelection()
        } else {
            finishConversionPreservingSelection()
        }
        when (outcome) {
            is ConversionHolder.Outcome.Success ->
                showConversionSuccessDialog(outcome.gifUri, outcome.fileSize)
            is ConversionHolder.Outcome.ExportFailed ->
                showToast("转换完成，但保存失败，可直接重试")
            is ConversionHolder.Outcome.Error ->
                showToast("转换失败: ${outcome.message}")
            is ConversionHolder.Outcome.Cancelled ->
                showToast("已取消转换")
            is ConversionHolder.Outcome.ExceptionFailure -> {
                logger.e("MainActivity", "转换过程异常", outcome.error as? Exception)
                AppException.handle(this, outcome.error)
            }
        }
    }

    /** 成功清理：遮罩/标志/预估缓存/抽样副本/选片全清，回到空状态 */
    private fun finishConversionClearingSelection() {
        progressOverlay.visibility = View.GONE
        isConverting = false
        clearEstimateCache()
        deleteEstimateTempVideo()
        estimateGeneration++
        videoUri = null
        videoDuration = 0
        segmentStart = 0
        segmentEnd = 0
        segments = emptyList()
        cropLeft = 0f
        cropTop = 0f
        cropRight = 1f
        cropBottom = 1f
        textOverlay = TextOverlayConfig()
        updateUI()
    }

    /** 失败/取消/导出失败：只清遮罩与转换标志，选片/片段/文字/预估保留重试 */
    private fun finishConversionPreservingSelection() {
        progressOverlay.visibility = View.GONE
        isConverting = false
        updateUI()
    }
    
    override fun onResume() {
        super.onResume()
        // 从设置页返回时参数可能已变：缓存键不符则旧抽样结果自动失效，
        // 这里重算粗估显示；抽样本身不自动跑，等用户点按钮
        if (::btnEstimate.isInitialized && videoUri != null &&
            !isConverting && !ConversionHolder.isRunning) {
            refreshEstimateDisplay()
        }
    }

    private fun setupWindow() {
        val window = window
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
    }

    private fun cleanupOldFiles() {
        deleteDirectory(filesDir.resolve("lid"))
        deleteDirectory(cacheDir.resolve("bin"))

        // 清理上次转换遗留的临时视频/GIF（超过一天）
        val expireTime = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        cacheDir.listFiles { file ->
            file.isFile && (file.name.startsWith("temp_video_") || file.name.startsWith("temp_gif_"))
        }?.forEach { file ->
            if (file.lastModified() < expireTime && file.delete()) {
                logger.i("MainActivity", "已清理临时文件: ${file.name}")
            }
        }
        
        // 清理旧的自定义FFmpeg文件（Android 14+ 不再支持自定义FFmpeg）
        filesDir.listFiles { _, name -> 
            name.startsWith("ffmpeg_custom_") 
        }?.forEach { file ->
            if (file.delete()) {
                logger.i("MainActivity", "已清理旧的自定义FFmpeg文件: ${file.absolutePath}")
            }
        }
    }
    
    private fun deleteDirectory(dir: File) {
        if (dir.exists() && dir.isDirectory) {
            dir.deleteRecursively()
            logger.i("MainActivity", "已清理目录: ${dir.absolutePath}")
        }
    }

    private fun initViews() {
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowHomeEnabled(false)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)

        emptyState = findViewById(R.id.empty_state)
        progressOverlay = findViewById(R.id.progress_overlay)

        btnSelectVideo = findViewById(R.id.btn_select_video)
        btnConvert = findViewById(R.id.btn_convert)
        estimateRow = findViewById(R.id.estimate_row)
        tvSizeEstimate = findViewById(R.id.tv_size_estimate)
        btnEstimate = findViewById(R.id.btn_estimate)
        tvProgress = findViewById(R.id.tv_progress)
        tvProgressDetail = findViewById(R.id.tv_progress_detail)
        progressBar = findViewById(R.id.progress_bar)
        btnCancelConversion = findViewById(R.id.btn_cancel_conversion)
    }

    private fun setupListeners() {
        btnSelectVideo.setOnClickListener { selectVideo() }
        btnConvert.setOnClickListener { convertToGif() }
        btnEstimate.setOnClickListener {
            if (isEstimating) {
                logger.i("MainActivity", "用户取消抽样预估")
                estimateJob?.cancel()
                videoConverter.cancelConversion()
            } else {
                startSampleEstimate()
            }
        }
        val btnSettings = toolbar.findViewById<android.widget.ImageButton>(R.id.btn_settings)
        btnSettings.setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
        btnCancelConversion.setOnClickListener {
            logger.i("MainActivity", "用户取消转换")
            // 持有者内部同时 job cancel + 其 VideoConverter.cancelConversion()
            ConversionHolder.cancel()
        }
    }

    private fun openTrimActivity(uri: Uri) {
        lifecycleScope.launch {
            try {
                val duration = withContext(Dispatchers.IO) {
                    getVideoDuration(uri)
                }
                // 待确认新视频时长：编辑器确认提交时直接用，不再异步补读
                if (pendingNewVideoUri == uri) {
                    pendingNewVideoDuration = duration
                }
                val intent = VideoEditorActivity.newIntent(
                    this@MainActivity,
                    uri,
                    0,
                    duration
                )
                trimLauncher.launch(intent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e("MainActivity", "打开视频编辑器失败", e)
                // 编辑器没打开成：与编辑器取消同等处理，完整回滚旧状态
                rollbackPendingReselect()
                showToast("无法打开视频，请重试")
            }
        }
    }

    /**
     * 按是否有选片切换可见性，避免空状态/转换按钮/预估行矛盾同显：
     * 无选片只显空状态；有选片显转换按钮，预估行由
     * refreshEstimateDisplay 按片段是否有效决定。
     */
    private fun updateUI() {
        if (videoDuration > 0) {
            segmentEnd = minOf(segmentEnd, videoDuration)
        }
        val hasVideo = videoUri != null
        emptyState.visibility = if (hasVideo) View.GONE else View.VISIBLE
        btnSelectVideo.visibility = View.VISIBLE
        btnConvert.visibility = if (hasVideo) View.VISIBLE else View.GONE
        refreshEstimateDisplay()
    }

    /** 当前生效片段（源时间轴毫秒）：编辑器片段优先，否则起止时间单片段 */
    private fun effectiveSegments(): List<TimeRange> = when {
        segments.isNotEmpty() -> segments
        segmentEnd > segmentStart -> listOf(
            TimeRange(segmentStart.toLong() * 1000L, segmentEnd.toLong() * 1000L)
        )
        else -> emptyList()
    }

    private fun totalDurationMs(): Long =
        effectiveSegments().sumOf { it.end - it.start }

    /** 当前生效配置：裁剪区域以裁剪页保存值优先（与正式转换同一口径） */
    private fun currentConfigs(): Pair<AppConfig.FFmpegConfig, AppConfig.GifskiConfig> {
        val appConfig = settingsManager.getAppConfig()
        val pendingCrop = videoUri?.let { settingsManager.getPendingCrop(it.toString()) }
        val effectiveCrop = pendingCrop ?: floatArrayOf(cropLeft, cropTop, cropRight, cropBottom)
        val ffmpegConfig = appConfig.ffmpeg.copy(
            cropLeft = effectiveCrop[0],
            cropTop = effectiveCrop[1],
            cropRight = effectiveCrop[2],
            cropBottom = effectiveCrop[3]
        )
        return ffmpegConfig to appConfig.gifski
    }

    private fun estimateLabel(bytes: Long, sampled: Boolean, exact: Boolean): String = when {
        exact -> "预计 ${formatSize(bytes)}（整片样本，基本确切）"
        sampled -> "预计约 ${formatSize(bytes)}（抽样推算）"
        else -> "预计约 ${formatSize(bytes)}（粗估，点「抽样预估」更准）"
    }

    /**
     * 刷新预估显示：有同键抽样缓存直接显示抽样结果，否则异步算粗估。
     * 参数/片段/选片变化后键不符，旧抽样结果不会再显示。
     */
    private fun refreshEstimateDisplay() {
        val uri = videoUri
        if (uri == null || effectiveSegments().isEmpty()) {
            estimateRow.visibility = View.GONE
            return
        }
        estimateRow.visibility = View.VISIBLE
        if (isEstimating) return
        val (ffmpegConfig, gifskiConfig) = currentConfigs()
        val key = SampleEstimator.cacheKey(
            uri.toString(), effectiveSegments(), ffmpegConfig, gifskiConfig, textOverlay
        )
        val cached = estimateCache.get(key)
        if (cached != null) {
            tvSizeEstimate.text = estimateLabel(cached.first, sampled = true, exact = cached.second)
            return
        }
        val generation = ++estimateGeneration
        val durationMs = totalDurationMs()
        tvSizeEstimate.text = "正在估算大小…"
        lifecycleScope.launch {
            val rough = withContext(Dispatchers.IO) {
                estimateGifSize(uri, ffmpegConfig, gifskiConfig, durationMs)
            }
            if (generation == estimateGeneration && !isEstimating && videoUri == uri) {
                tvSizeEstimate.text = estimateLabel(rough, sampled = false, exact = false)
            }
        }
    }

    private fun deleteEstimateTempVideo() {
        estimateTempVideo?.delete()
        estimateTempVideo = null
        estimateTempVideoUri = null
    }

    /** 抽样入口：同键命中缓存不重跑；否则真转样本推算，可取消、60 秒超时 */
    private fun startSampleEstimate() {
        if (isConverting || ConversionHolder.isRunning) {
            showToast("正在转换中，请稍候...")
            return
        }
        val uri = videoUri
        if (uri == null || effectiveSegments().isEmpty()) {
            showToast("请先选择视频")
            return
        }
        val (ffmpegConfig, gifskiConfig) = currentConfigs()
        val segmentsSnapshot = effectiveSegments()
        val key = SampleEstimator.cacheKey(
            uri.toString(), segmentsSnapshot, ffmpegConfig, gifskiConfig, textOverlay
        )
        estimateCache.get(key)?.let { cached ->
            logger.i("MainActivity", "抽样预估命中缓存，预计 ${cached.first} bytes，不重跑样本")
            tvSizeEstimate.text = estimateLabel(cached.first, sampled = true, exact = cached.second)
            return
        }

        isEstimating = true
        estimateGeneration++
        btnEstimate.text = getString(R.string.btn_cancel_estimate)
        btnConvert.isEnabled = false
        btnSelectVideo.isEnabled = false
        tvSizeEstimate.text = "正在抽样预估…（真转约 2 秒样本）"

        var refreshAfter = false
        estimateJob = lifecycleScope.launch {
            try {
                val result = runSampleEstimate(uri, segmentsSnapshot, ffmpegConfig, gifskiConfig)
                if (result != null) {
                    putEstimateCache(key, result.first, result.second)
                    tvSizeEstimate.text =
                        estimateLabel(result.first, sampled = true, exact = result.second)
                } else {
                    // 抽样失败/超时：回退粗估并明确标注
                    val rough = withContext(Dispatchers.IO) {
                        estimateGifSize(uri, ffmpegConfig, gifskiConfig, totalDurationMs())
                    }
                    tvSizeEstimate.text =
                        "抽样预估失败，预计约 ${formatSize(rough)}（粗估）"
                    showToast("抽样预估失败，已显示粗估")
                }
            } catch (e: CancellationException) {
                refreshAfter = true
                showToast("已取消抽样预估")
                throw e
            } catch (e: Exception) {
                logger.e("MainActivity", "抽样预估异常，回退粗估", e)
                refreshAfter = true
            } finally {
                isEstimating = false
                estimateJob = null
                btnEstimate.text = getString(R.string.btn_sample_estimate)
                btnConvert.isEnabled = true
                btnSelectVideo.isEnabled = true
                if (refreshAfter) refreshEstimateDisplay()
            }
        }
    }

    /**
     * 真转抽样窗口到临时文件（不存相册）并外推预计大小。
     * 参数与正式转换完全相同（同一配置对象、同一管线），
     * 只是片段换成抽样窗口、超时更短。失败/超时返回 null，
     * 取消抛 CancellationException；临时样本文件必清理。
     * @return 预计字节数 to 是否整片样本
     */
    private suspend fun runSampleEstimate(
        uri: Uri,
        segmentsSnapshot: List<TimeRange>,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig
    ): Pair<Long, Boolean>? {
        val plan = SampleEstimator.planWindows(segmentsSnapshot)
        if (plan.windows.isEmpty()) return null
        val totalMs = segmentsSnapshot.sumOf { it.end - it.start }
        val sampleGif = File(cacheDir, "temp_gif_sample_${System.currentTimeMillis()}.gif")
        try {
            val videoPath = withContext(Dispatchers.IO) { ensureEstimateTempVideo(uri) }
            val sourceFps = withContext(Dispatchers.IO) {
                videoConverter.readSourceFps(videoPath)
            }
            val effectiveFps = SampleEstimator.effectiveFps(ffmpegConfig, sourceFps)
            // 逐片段帧数口径与正式转换命令一致（阶段2），不再总时长一次取整
            val totalFrames = SampleEstimator.frameCountForSegments(
                segmentsSnapshot, effectiveFps
            )
            val sampleFrames = SampleEstimator.frameCountForSegments(
                plan.windows, effectiveFps
            )
            logger.i(
                "MainActivity",
                "抽样预估开始: 窗口=${plan.windows} 整片样本=${plan.exact} " +
                    "总时长=${totalMs}ms 样本时长=${plan.sampleDurationMs}ms " +
                    "源帧率=${sourceFps ?: "未知"} 生效帧率=$effectiveFps " +
                    "总帧数=$totalFrames 样本帧数=$sampleFrames " +
                    "最大宽=${ffmpegConfig.resolution} 原分辨率=${ffmpegConfig.useOriginalResolution} " +
                    "缩放=${ffmpegConfig.scaleAlgorithm} 抖动=${ffmpegConfig.zscaleDither} " +
                    "quality=${gifskiConfig.quality} motion=${gifskiConfig.motionQuality} " +
                    "lossy=${gifskiConfig.lossyQuality} fast=${gifskiConfig.fastMode} " +
                    "speed=${gifskiConfig.speed}"
            )
            var errorMessage: String? = null
            var succeeded = false
            val completed = withTimeoutOrNull(SAMPLE_ESTIMATE_TIMEOUT_MS) {
                videoConverter.convert(
                    inputPath = videoPath,
                    outputPath = sampleGif.absolutePath,
                    startTime = 0,
                    duration = ((plan.sampleDurationMs + 999) / 1000)
                        .toInt().coerceAtLeast(1),
                    ffmpegConfig = ffmpegConfig,
                    gifskiConfig = gifskiConfig,
                    segments = plan.windows,
                    textOverlay = textOverlay,
                    timeoutMs = SAMPLE_ESTIMATE_TIMEOUT_MS
                ).collect { result ->
                    when (result) {
                        is ConversionResult.Success -> succeeded = true
                        is ConversionResult.Error -> errorMessage = result.message
                        is ConversionResult.Progress -> Unit
                    }
                }
                true
            }
            if (completed == null) {
                // 超时：结束子进程，不让样本转换拖住后续正式转换
                videoConverter.cancelConversion()
                logger.w(
                    "MainActivity",
                    "抽样预估超时（${SAMPLE_ESTIMATE_TIMEOUT_MS / 1000}秒），回退粗估"
                )
                return null
            }
            if (!succeeded || !sampleGif.isFile || sampleGif.length() <= 0L) {
                logger.w("MainActivity", "抽样预估失败: ${errorMessage ?: "样本文件无效"}，回退粗估")
                return null
            }
            val sampleBytes = sampleGif.length()
            val estimated = if (plan.exact) {
                sampleBytes
            } else {
                SampleEstimator.extrapolateBytes(sampleBytes, sampleFrames, totalFrames)
            }
            val rough = withContext(Dispatchers.IO) {
                estimateGifSize(uri, ffmpegConfig, gifskiConfig, totalMs)
            }
            logger.i(
                "MainActivity",
                "抽样预估完成: 样本字节=$sampleBytes 样本帧数=$sampleFrames " +
                    "总帧数=$totalFrames 预计大小=$estimated bytes " +
                    "（${formatSize(estimated)}，整片样本=${plan.exact}），粗估对照=$rough bytes"
            )
            return estimated to plan.exact
        } finally {
            if (sampleGif.exists() && !sampleGif.delete()) {
                logger.w("MainActivity", "删除抽样临时文件失败: ${sampleGif.name}")
            }
        }
    }

    /** 抽样用源视频副本：同一选片复用，换片重拷；阻塞 IO，须在 IO 线程调用 */
    private fun ensureEstimateTempVideo(uri: Uri): String {
        val existing = estimateTempVideo
        if (existing != null && existing.isFile && existing.length() > 0L &&
            estimateTempVideoUri == uri.toString()
        ) {
            return existing.absolutePath
        }
        deleteEstimateTempVideo()
        val tempFile = File(cacheDir, "temp_video_estimate_${System.currentTimeMillis()}.mp4")
        contentResolver.openInputStream(uri)?.use { input ->
            tempFile.outputStream().use { output -> input.copyTo(output, 8192) }
        } ?: throw AppException.FileException("无法打开视频输入流")
        estimateTempVideo = tempFile
        estimateTempVideoUri = uri.toString()
        logger.d("MainActivity", "抽样源视频副本就绪: ${tempFile.name}")
        return tempFile.absolutePath
    }

    private fun formatTime(seconds: Int): String {
        val mins = seconds / 60
        val secs = seconds % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun getVideoDuration(uri: Uri): Int {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val durationStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            ((durationStr?.toLong() ?: 0) / 1000).toInt()
        } catch (e: Exception) {
            logger.e("MediaMetadataRetriever", "获取时长失败", e)
            0
        } finally {
            retriever.release()
        }
    }

    private fun selectVideo() {
        if (isConverting || ConversionHolder.isRunning) {
            showToast("正在转换中，请稍候...")
            return
        }
        // 通过系统文件选择器（SAF）选片，无需申请任何存储权限
        openVideoPicker()
    }

    private fun convertToGif() {
        if (isConverting || ConversionHolder.isRunning) {
            showToast("正在转换中，请稍候...")
            return
        }
        if (isEstimating) {
            showToast("正在抽样预估，请先取消或等待完成")
            return
        }

        val sourceUri = videoUri
        if (sourceUri == null) {
            showToast("请先选择视频")
            return
        }

        val duration = if (segments.isNotEmpty()) {
            // 片段是毫秒，VideoConverter 的 duration 语义是秒
            (segments.sumOf { it.end - it.start } / 1000L).toInt().coerceAtLeast(1)
        } else {
            segmentEnd - segmentStart
        }
        if (duration <= 0) {
            showToast("片段时间无效")
            return
        }

        // Android 9 及以下保存到公共 Pictures/小萌GIF 需要旧式存储权限，
        // 转换开始前请求（Manifest 已声明 maxSdkVersion=28，Android 10+ 不受影响）。
        // 用户拒绝时导出会明确记日志并回退应用目录，不静默失败。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_WRITE_EXTERNAL_STORAGE
            )
        }

        val (ffmpegConfig, gifskiConfig) = currentConfigs()

        logger.progress("开始转换", "片段: ${segments.size} 个, 最大输出宽度: ${ffmpegConfig.resolution}")
        logger.i(
            "MainActivity",
            "裁剪区域: left=${ffmpegConfig.cropLeft} top=${ffmpegConfig.cropTop} " +
                "right=${ffmpegConfig.cropRight} bottom=${ffmpegConfig.cropBottom}"
        )

        // 有同键抽样缓存把推算值带给持有者，否则持有者在 IO 线程算粗估；
        // 转换+导出全程在 application 作用域持有者跑，Activity 重建不取消
        val estimateKey = SampleEstimator.cacheKey(
            sourceUri.toString(), effectiveSegments(), ffmpegConfig, gifskiConfig, textOverlay
        )
        val cachedEstimate = estimateCache.get(estimateKey)
        val started = ConversionHolder.start(
            applicationContext,
            ConversionHolder.Request(
                sourceUri = sourceUri,
                segmentStart = segmentStart,
                duration = duration,
                segments = segments.map { TimeRange(it.start, it.end) },
                ffmpegConfig = ffmpegConfig,
                gifskiConfig = gifskiConfig,
                textOverlay = textOverlay,
                cachedEstimateBytes = cachedEstimate?.first,
                cachedEstimateExact = cachedEstimate?.second ?: false,
                totalDurationMs = totalDurationMs()
            )
        )
        if (!started) {
            showToast("正在转换中，请稍候...")
            return
        }
        isConverting = true
        progressOverlay.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        tvProgress.text = "正在准备..."
        tvProgressDetail.text = "正在复制视频文件..."
    }

    /** 粗估入口（阻塞 IO，须在 IO 线程调用）：实现抽到顶层供转换持有者共用 */
    private fun estimateGifSize(
        uri: Uri,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        durationMs: Long
    ): Long = estimateGifSizeBlocking(
        applicationContext, logger, uri, ffmpegConfig, gifskiConfig, durationMs
    )

    private fun showConversionSuccessDialog(gifUri: Uri, fileSize: Long) {
        val builder = AlertDialog.Builder(this)
            .setTitle("转换成功")
            .setMessage("文件大小: ${fileSize / 1024}KB\n文件已保存")
            .setNegativeButton("完成", null)

        builder.setNeutralButton("查看") { _, _ -> openGif(gifUri) }
        // 导出已统一为 content://（MediaStore/SAF/FileProvider），恒提供分享；
        // 仅 FileProvider 覆盖不到的自定义目录回退 file:// 时不提供
        // （file:// 在 Android 7+ 跨应用分享会抛 FileUriExposedException）
        if (gifUri.scheme == "content") {
            builder.setPositiveButton("分享") { _, _ -> shareGif(gifUri) }
        }
        builder.show()
    }

    private fun shareGif(gifUri: Uri) {
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/gif"
                putExtra(Intent.EXTRA_STREAM, gifUri)
                // ClipData + 授权标志缺一不可：仅 EXTRA_STREAM 时
                // 部分接收方拿不到 content:// 读授权
                clipData = ClipData.newRawUri("GIF", gifUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "分享 GIF").apply {
                clipData = ClipData.newRawUri("GIF", gifUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(chooser)
        } catch (e: Exception) {
            logger.e("MainActivity", "分享 GIF 失败", e)
            showToast("分享失败: ${e.message}")
        }
    }

    private fun openGif(gifUri: Uri) {
        try {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(gifUri, "image/gif")
                clipData = ClipData.newRawUri("GIF", gifUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(viewIntent)
        } catch (e: Exception) {
            logger.e("MainActivity", "打开 GIF 失败", e)
            showToast("没有可以查看该文件的应用")
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun openVideoPicker() {
        logger.i("MainActivity", "正在打开视频选择器...")
        
        val items = arrayOf("选择视频", "浏览文件")
        
        AlertDialog.Builder(this)
            .setTitle("选择视频来源")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openMediaPicker()
                    1 -> openDocumentPicker()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
    
    private fun openMediaPicker() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "video/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            videoPickerLauncher.launch(Intent.createChooser(intent, "选择视频"))
            logger.i("MainActivity", "视频选择器已启动")
        } catch (e: Exception) {
            logger.e("MainActivity", "启动视频选择器失败", e)
            showToast("启动视频选择器失败: ${e.message}")
        }
    }
    
    private fun openDocumentPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "video/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            videoPickerLauncher.launch(intent)
            logger.i("MainActivity", "文件选择器已启动")
        } catch (e: Exception) {
            logger.e("MainActivity", "启动文件选择器失败", e)
            showToast("启动文件选择器失败: ${e.message}")
        }
    }

}

/**
 * 导出 GIF（顶层函数，转换持有者在 IO 线程调用，不持有 Activity）：
 * - 设置了自定义目录时只写该目录，失败明确报错返回 null，
 *   不静默改存相册/应用私有目录（用户以为保存在所选目录）；
 * - 未设置时 Android 10+ 写 MediaStore 相册（Pictures/小萌GIF），
 *   Android 9 及以下写公共 Pictures/小萌GIF 并触发媒体扫描，
 *   公共目录不可写（如未授予存储权限）时明确记日志后回退应用外部目录。
 * @return 导出成功的 Uri，失败返回 null
 */
internal fun exportGifToDestination(
    context: Context,
    settingsManager: SettingsManager,
    logger: Logger,
    sourceFile: File,
    displayName: String
): Uri? {
    if (!sourceFile.exists() || sourceFile.length() == 0L) {
        logger.e("MainActivity", "待导出的 GIF 文件无效")
        return null
    }
    if (settingsManager.hasCustomExportPath()) {
        val treeUri = settingsManager.getExportTreeUri()
        val saved = when {
            treeUri != null -> writeGifToTreeUri(context, settingsManager, logger, sourceFile, treeUri, displayName)
            settingsManager.getExportDisplayPath().startsWith("content://") -> {
                // 只剩 content:// 展示路径、树授权已丢失：明确报错提示重选，
                // 绝不静默改写到应用私有目录
                logger.e(
                    "MainActivity",
                    "自定义导出目录授权已失效，请在设置中重新选择导出目录"
                )
                null
            }
            else -> try {
                writeGifToDirectory(
                    context, logger, sourceFile,
                    File(settingsManager.getExportPath()), displayName
                )
            } catch (e: IllegalStateException) {
                logger.e("MainActivity", "自定义导出目录不可用: ${e.message}", e)
                null
            }
        }
        if (saved == null) {
            logger.e("MainActivity", "保存到自定义导出目录失败，未改存其他位置")
        }
        return saved
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val saved = saveGifToMediaStore(context, logger, sourceFile, displayName)
        if (saved != null) {
            return saved
        }
        logger.e("MainActivity", "保存到系统相册失败，回退应用外部目录")
    } else {
        // Android 9 及以下：RELATIVE_PATH 不可用，写公共 Pictures/小萌GIF
        // 并由 writeGifToDirectory 触发媒体扫描进相册；
        // 需要 WRITE_EXTERNAL_STORAGE（maxSdkVersion=28，转换前已请求）
        @Suppress("DEPRECATION")
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "小萌GIF"
        )
        val saved = writeGifToDirectory(context, logger, sourceFile, publicDir, displayName)
        if (saved != null) {
            return saved
        }
        logger.e(
            "MainActivity",
            "保存到公共 Pictures/小萌GIF 失败（可能未授予存储权限），回退应用外部目录"
        )
    }
    return writeGifToDirectory(
        context, logger, sourceFile,
        context.getExternalFilesDir("exports") ?: context.filesDir, displayName
    )
}

/**
 * 通过 SAF 目录授权写入 GIF：Android 10+ 分区存储下唯一可靠的用户目录写入口。
 * createDocument 需要文档 URI，须先由树 URI 构建，不能直接传树 URI。
 */
private fun writeGifToTreeUri(
    context: Context,
    settingsManager: SettingsManager,
    logger: Logger,
    sourceFile: File,
    treeUri: Uri,
    displayName: String
): Uri? {
    return try {
        if (!settingsManager.hasPersistedExportPermission()) {
            // 持久化授权不在时同进程临时授权可能仍可用，继续尝试写入，
            // 失败会在下方明确报错，而不是静默换目录
            logger.w("MainActivity", "自定义导出目录无持久化写授权，尝试以当前授权写入")
        }
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, DocumentsContract.getTreeDocumentId(treeUri)
        )
        val docUri = DocumentsContract.createDocument(
            context.contentResolver, parentDocUri, "image/gif", displayName
        ) ?: return null
        context.contentResolver.openOutputStream(docUri)?.use { output ->
            sourceFile.inputStream().use { it.copyTo(output) }
        } ?: return null
        logger.i("MainActivity", "GIF 已保存到自定义目录")
        docUri
    } catch (e: Exception) {
        logger.e("MainActivity", "写入自定义目录失败，请在设置中重新选择导出目录", e)
        null
    }
}

private fun writeGifToDirectory(
    context: Context,
    logger: Logger,
    sourceFile: File,
    dir: File,
    displayName: String
): Uri? {
    return try {
        if (!dir.exists() && !dir.mkdirs()) {
            logger.e("MainActivity", "无法创建导出目录: ${dir.name}")
            return null
        }
        if (!dir.isDirectory || !dir.canWrite()) {
            logger.e("MainActivity", "导出目录不可写: ${dir.name}")
            return null
        }
        val target = File(dir, displayName)
        sourceFile.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("image/gif"), null)
        logger.i("MainActivity", "GIF 已保存: ${target.name}")
        // 对外一律给 FileProvider content://（authority 与 Manifest
        // ${applicationId}.fileprovider 对应，运行时 packageName 即 applicationId），
        // 避免 file:// 跨应用打开/分享抛 FileUriExposedException；
        // 自定义目录不在 file_paths 覆盖范围时回退 file:// 并明确记日志
        try {
            FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", target
            )
        } catch (e: Exception) {
            logger.w(
                "MainActivity",
                "FileProvider 无法覆盖导出路径，回退 file Uri: ${target.name}", e
            )
            Uri.fromFile(target)
        }
    } catch (e: Exception) {
        logger.e("MainActivity", "写入目录失败: ${dir.name}", e)
        null
    }
}

private fun saveGifToMediaStore(
    context: Context,
    logger: Logger,
    sourceFile: File,
    displayName: String
): Uri? {
    return try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/小萌GIF")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = context.contentResolver.insert(collection, values) ?: return null
        context.contentResolver.openOutputStream(itemUri)?.use { output ->
            sourceFile.inputStream().use { it.copyTo(output) }
        } ?: return null
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        context.contentResolver.update(itemUri, values, null, null)
        logger.i("MainActivity", "GIF 已保存到相册: $itemUri")
        itemUri
    } catch (e: Exception) {
        logger.e("MainActivity", "保存到相册失败", e)
        null
    }
}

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
    val sourceFps = if (ffmpegConfig.autoFpsFromSource) readSourceFps(context, logger, uri) else null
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


/**
 * 主页选片全套状态快照：重选回滚与 onSaveInstanceState 共用同一结构。
 * segments 须为深拷贝（TimeRange 字段可变），由 capture/apply 两侧保证。
 */
internal data class MainSelectionSnapshot(
    val videoUriString: String?,
    val videoDuration: Int,
    val segmentStart: Int,
    val segmentEnd: Int,
    val segments: List<TimeRange>,
    val cropLeft: Float,
    val cropTop: Float,
    val cropRight: Float,
    val cropBottom: Float,
    val textOverlay: TextOverlayConfig,
    val estimateKey: String?,
    val estimateBytes: Long,
    val estimateExact: Boolean
)

/** 片段列表扁平化为 [start0, end0, start1, end1, ...]（Bundle/编辑器回传同格式） */
internal fun flattenSegments(segments: List<TimeRange>): LongArray {
    val result = LongArray(segments.size * 2)
    segments.forEachIndexed { index, range ->
        result[index * 2] = range.start
        result[index * 2 + 1] = range.end
    }
    return result
}

/** 解析扁平片段数组；奇数尾巴与 end<=start 的无效区间丢弃 */
internal fun parseSegmentArray(array: LongArray?): List<TimeRange> {
    if (array == null || array.size < 2) return emptyList()
    val result = mutableListOf<TimeRange>()
    var index = 0
    while (index + 1 < array.size) {
        val start = array[index]
        val end = array[index + 1]
        if (end > start) {
            result.add(TimeRange(start, end))
        }
        index += 2
    }
    return result
}

/** 编辑器返回后主页该做什么（纯判定，可单测） */
internal enum class EditorReturnAction {
    COMMIT_NEW_SELECTION,
    ROLLBACK_PREVIOUS_SELECTION,
    KEEP_CURRENT_SELECTION
}

/**
 * 编辑器确认才提交新选片；取消且有选片前快照则完整回滚
 * （首次选片快照为空状态，回滚后仍为空）；无快照的取消不改动当前状态。
 */
internal fun resolveEditorReturnAction(
    hasPendingReselect: Boolean,
    editorConfirmed: Boolean
): EditorReturnAction = when {
    editorConfirmed -> EditorReturnAction.COMMIT_NEW_SELECTION
    hasPendingReselect -> EditorReturnAction.ROLLBACK_PREVIOUS_SELECTION
    else -> EditorReturnAction.KEEP_CURRENT_SELECTION
}

/** 转换结局分类（纯判定，可单测） */
internal enum class ConversionOutcomeKind {
    SUCCESS,
    EXPORT_FAILED,
    ERROR,
    CANCELLED,
    EXCEPTION
}

/** 只有成功才清选片；失败/取消/导出失败保留选片可直接重试 */
internal fun shouldClearSelectionOnOutcome(kind: ConversionOutcomeKind): Boolean =
    kind == ConversionOutcomeKind.SUCCESS

internal fun conversionStageText(stage: ConversionStage): String = when (stage) {
    ConversionStage.VALIDATION -> "正在校验参数..."
    ConversionStage.PREPARATION -> "正在准备转换..."
    ConversionStage.FRAME_EXTRACTION -> "正在提取画面..."
    ConversionStage.GIF_GENERATION -> "正在生成 GIF..."
    ConversionStage.CLEANUP -> "正在清理..."
    ConversionStage.COMPLETED -> "转换完成"
}

/**
 * application 作用域的转换持有者：正式转换+导出在这里跑，
 * 不随 Activity 旋转/重建取消；Activity 通过 [state] 接回进度，
 * 结局用 [consumeFinished] 原子消费、只处理一次（成功弹窗/失败提示）。
 * 进程被杀时持有者随进程消失，选片靠 onSaveInstanceState 恢复后可重试。
 * 内部组件一律 applicationContext 构造，不持有 Activity。
 * 注意与抽样预估的 VideoConverter 是两个实例（取消互不影响），
 * 主页已用 isConverting/isEstimating 保证两者不同时跑。
 */
internal object ConversionHolder {

    sealed interface State {
        object Idle : State
        data class Running(
            val title: String,
            val detail: String,
            val percent: Int
        ) : State

        data class Finished(val id: Long, val outcome: Outcome) : State
    }

    sealed interface Outcome {
        val kind: ConversionOutcomeKind

        data class Success(val gifUri: Uri, val fileSize: Long) : Outcome {
            override val kind = ConversionOutcomeKind.SUCCESS
        }

        data class ExportFailed(val fileSize: Long) : Outcome {
            override val kind = ConversionOutcomeKind.EXPORT_FAILED
        }

        data class Error(val message: String) : Outcome {
            override val kind = ConversionOutcomeKind.ERROR
        }

        object Cancelled : Outcome {
            override val kind = ConversionOutcomeKind.CANCELLED
        }

        data class ExceptionFailure(val error: Throwable) : Outcome {
            override val kind = ConversionOutcomeKind.EXCEPTION
        }
    }

    data class Request(
        val sourceUri: Uri,
        val segmentStart: Int,
        val duration: Int,
        val segments: List<TimeRange>,
        val ffmpegConfig: AppConfig.FFmpegConfig,
        val gifskiConfig: AppConfig.GifskiConfig,
        val textOverlay: TextOverlayConfig,
        // 同键抽样缓存推算值；null 时持有者在 IO 线程算粗估
        val cachedEstimateBytes: Long?,
        val cachedEstimateExact: Boolean,
        val totalDurationMs: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var converter: VideoConverter? = null
    private var nextFinishedId = 0L

    val isRunning: Boolean get() = _state.value is State.Running

    /**
     * 已在转换中、或上一结局尚未被 Activity 消费时返回 false
     * （防新转换覆盖未弹窗/未提示的结局）；否则登记 Running 并启动。
     */
    @Synchronized
    fun start(context: Context, request: Request): Boolean {
        if (_state.value !is State.Idle) return false
        val appContext = context.applicationContext
        val logger = Logger.getInstance(appContext)
        val videoConverter = converter
            ?: VideoConverter(appContext).also { converter = it }
        val settingsManager = SettingsManager(appContext)
        _state.value = State.Running("正在准备...", "正在复制视频文件...", 0)
        job = scope.launch {
            runConversion(appContext, logger, settingsManager, videoConverter, request)
        }
        return true
    }

    /** 取消按钮入口：job cancel + 结束 FFmpeg/Gifski 子进程，两路都做 */
    @Synchronized
    fun cancel() {
        job?.cancel()
        converter?.cancelConversion()
    }

    /** 结局只消费一次：id 仍为当前 Finished 才置 Idle 并返回 true */
    @Synchronized
    fun consumeFinished(id: Long): Boolean {
        val current = _state.value
        if (current is State.Finished && current.id == id) {
            _state.value = State.Idle
            job = null
            return true
        }
        return false
    }

    @Synchronized
    private fun finish(outcome: Outcome) {
        _state.value = State.Finished(++nextFinishedId, outcome)
    }

    private fun updateRunning(
        title: String? = null,
        detail: String? = null,
        percent: Int? = null
    ) {
        _state.update { current ->
            if (current is State.Running) {
                current.copy(
                    title = title ?: current.title,
                    detail = detail ?: current.detail,
                    percent = percent ?: current.percent
                )
            } else {
                current
            }
        }
    }

    private suspend fun runConversion(
        appContext: Context,
        logger: Logger,
        settingsManager: SettingsManager,
        videoConverter: VideoConverter,
        request: Request
    ) {
        val outputName = "gif_${System.currentTimeMillis()}.gif"
        val tempGif = File(
            appContext.cacheDir, "temp_gif_${System.currentTimeMillis()}.gif"
        )
        var tempVideo: File? = null
        var outcomeDelivered = false
        fun finishOnce(outcome: Outcome) {
            if (!outcomeDelivered) {
                outcomeDelivered = true
                finish(outcome)
            }
        }
        try {
            // 转换开始前给出体积预估，避免用户对结果大小完全没预期
            val cachedBytes = request.cachedEstimateBytes
            val sizeEstimate = cachedBytes ?: withContext(Dispatchers.IO) {
                estimateGifSizeBlocking(
                    appContext, logger, request.sourceUri,
                    request.ffmpegConfig, request.gifskiConfig,
                    request.totalDurationMs
                )
            }
            val estimateKind = when {
                cachedBytes != null && request.cachedEstimateExact -> "整片样本"
                cachedBytes != null -> "抽样推算"
                else -> "粗估"
            }
            logger.i(
                "MainActivity",
                "转换前预计大小: $sizeEstimate bytes" +
                    "（${formatSize(sizeEstimate)}，$estimateKind）"
            )
            updateRunning(
                detail = "预计输出约 ${formatSize(sizeEstimate)}" +
                    "（$estimateKind），正在复制视频文件..."
            )
            val videoPath = withContext(Dispatchers.IO) {
                val tempFile = File(
                    appContext.cacheDir,
                    "temp_video_${System.currentTimeMillis()}.mp4"
                )
                tempVideo = tempFile
                appContext.contentResolver.openInputStream(request.sourceUri)
                    ?.use { input ->
                        tempFile.outputStream().use { output ->
                            input.copyTo(output, 8192)
                        }
                    } ?: throw AppException.FileException("无法打开视频输入流")
                logger.d("MainActivity", "文件复制完成: ${tempFile.name}")
                tempFile.absolutePath
            }
            videoConverter.convert(
                inputPath = videoPath,
                outputPath = tempGif.absolutePath,
                startTime = request.segmentStart,
                duration = request.duration,
                ffmpegConfig = request.ffmpegConfig,
                gifskiConfig = request.gifskiConfig,
                segments = request.segments,
                textOverlay = request.textOverlay,
                onProgress = { progress ->
                    val percent = (progress * 100).toInt().coerceIn(0, 100)
                    updateRunning(
                        detail = "正在生成 GIF... $percent%",
                        percent = percent
                    )
                }
            ).collect { result ->
                when (result) {
                    is ConversionResult.Progress -> updateRunning(
                        title = conversionStageText(result.stage),
                        detail = result.detail
                    )
                    is ConversionResult.Success -> {
                        // 预估 vs 实际对照日志，便于真机核对抽样/粗估误差
                        val errorPercent = if (sizeEstimate > 0) {
                            (result.fileSize - sizeEstimate) * 100.0 / sizeEstimate
                        } else {
                            0.0
                        }
                        logger.i(
                            "MainActivity",
                            "预计大小对照: 预计=$sizeEstimate bytes（$estimateKind），" +
                                "实际=${result.fileSize} bytes，" +
                                "误差=${String.format(Locale.US, "%+.1f%%", errorPercent)}"
                        )
                        // 导出复制在 IO 线程，不阻塞主线程；文案明确正在保存
                        updateRunning(
                            title = "正在保存…",
                            detail = "正在保存…",
                            percent = 100
                        )
                        val savedUri = withContext(Dispatchers.IO) {
                            exportGifToDestination(
                                appContext, settingsManager, logger,
                                tempGif, outputName
                            )
                        }
                        if (savedUri != null) {
                            finishOnce(Outcome.Success(savedUri, result.fileSize))
                        } else {
                            finishOnce(Outcome.ExportFailed(result.fileSize))
                        }
                    }
                    is ConversionResult.Error ->
                        finishOnce(Outcome.Error(result.message))
                }
            }
            if (!outcomeDelivered) {
                // Flow 正常结束却没给 Success/Error：按失败处理，保留选片重试
                finishOnce(Outcome.Error("转换未完成"))
            }
        } catch (e: CancellationException) {
            // 导出已成功交付后再被取消（如保存中点取消但文件已落盘）不覆盖结局
            finishOnce(Outcome.Cancelled)
        } catch (e: AppException) {
            finishOnce(Outcome.ExceptionFailure(e))
        } catch (e: Exception) {
            // 用户主动取消时子进程被结束，这里把异常还原为取消语义
            if (!currentCoroutineContext().isActive) {
                finishOnce(Outcome.Cancelled)
            } else {
                finishOnce(Outcome.ExceptionFailure(e))
            }
        } finally {
            // 临时文件两路结局都清；选片清/留由 Activity 按结局决定
            tempGif.delete()
            tempVideo?.delete()
        }
    }
}
