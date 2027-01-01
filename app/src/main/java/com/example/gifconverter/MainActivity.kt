package com.example.gifconverter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.SettingsManager
import com.example.gifconverter.converter.ConversionHolder
import com.example.gifconverter.converter.VideoConverter
import com.example.gifconverter.converter.shouldClearSelectionOnOutcome
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.estimator.SampleEstimateController
import com.example.gifconverter.estimator.SampleEstimator
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.VideoEditorActivity
import com.example.gifconverter.exception.AppException
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    internal lateinit var logger: Logger
    private lateinit var binaryManager: BinaryManager
    private lateinit var settingsManager: SettingsManager
    private lateinit var videoConverter: VideoConverter

    private lateinit var toolbar: androidx.appcompat.widget.Toolbar
    private lateinit var emptyState: LinearLayout
    private lateinit var progressOverlay: FrameLayout

    private lateinit var btnSelectVideo: MaterialButton
    private lateinit var btnConvert: MaterialButton
    internal var isConverting = false

    // 体积预估编排在 SampleEstimateController（阶段6下半迁出）
    private lateinit var estimateRow: LinearLayout
    private lateinit var tvVideoInfo: TextView
    private lateinit var tvSizeEstimate: TextView
    private lateinit var btnEstimate: MaterialButton
    private lateinit var estimateController: SampleEstimateController
    private val isEstimating: Boolean
        get() = ::estimateController.isInitialized &&
            estimateController.isEstimating
    private lateinit var tvProgress: TextView
    private lateinit var tvProgressDetail: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnCancelConversion: MaterialButton

    // 正式转换不在 Activity 作用域跑：见文件末尾 ConversionHolder
    // （application 作用域持有者），Activity 重建后接回进度/结果

    private companion object {
        const val REQUEST_WRITE_EXTERNAL_STORAGE = 1001
        // onSaveInstanceState 前缀：state_ 当前选片，pending_ 重选未确认前的旧选片
        const val STATE_PREFIX = "state_"
        const val PENDING_PREFIX = "pending_"
        const val KEY_PENDING_NEW_URI = "pending_new_uri"
        const val KEY_PENDING_NEW_DURATION = "pending_new_duration"
    }

    private var videoUri: Uri? = null
    // 时长/起止全程毫秒（阶段6 G29/G41）
    private var videoDurationMs = 0L
    private var sourceFingerprint: String? = null
    private var sourceWidth = 0
    private var sourceHeight = 0

    private var segmentStartMs = 0L
    private var segmentEndMs = 0L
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
    private var pendingNewVideoDurationMs = 0L
    private var pendingNewFingerprint: String? = null
    private var pendingNewWidth = 0
    private var pendingNewHeight = 0
    // 本次选片来源是否支持持久化授权（OPEN_DOCUMENT 支持，
    // GET_CONTENT 不支持、强取必抛，阶段6 G36）
    internal var lastPickPersistable = false
    private var pendingNewPersistable = false
    // 设置按钮防连点（G37，另 Manifest singleTop 双保险）
    private var lastSettingsClickMs = 0L
    // API<=28 存储权限等待结果期间挂起的转换（G30）
    private var convertAfterPermission = false
    internal val videoPickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            try {
                val pickedUri = it.data?.data
                if (pickedUri == null) {
                    showToast("未选择视频")
                    return@registerForActivityResult
                }
                // 持久化 URI 权限仅 OPEN_DOCUMENT 来源可取（G36）：
                // GET_CONTENT 强取必抛 SecurityException 被吞、还误导日志。
                // 授权与本次 Intent 绑定须立即取；编辑器取消时释放这份
                // 新授权、确认提交时释放旧选片授权，只保留当前选片一份。
                pendingNewPersistable = lastPickPersistable
                if (lastPickPersistable) {
                    try {
                        contentResolver.takePersistableUriPermission(
                            pickedUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                        logger.d("MainActivity", "URI权限已持久化")
                    } catch (e: Exception) {
                        logger.w("MainActivity", "无法持久化URI权限", e)
                    }
                }
                // 不立即覆盖现有状态：先存选片前快照，新视频打开编辑器，
                // 编辑器确认才提交（见 commitEditorResult），取消完整回滚。
                // 裁剪只认编辑页确认回传（阶段6 已删 pendingCrop 旁路）。
                pendingReselectSnapshot = captureSelectionSnapshot()
                pendingNewVideoUri = pickedUri
                pendingNewVideoDurationMs = 0L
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
        videoDurationMs = videoDurationMs,
        segmentStartMs = segmentStartMs,
        segmentEndMs = segmentEndMs,
        sourceFingerprint = sourceFingerprint,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        segments = segments.map { TimeRange(it.start, it.end) },
        cropLeft = cropLeft,
        cropTop = cropTop,
        cropRight = cropRight,
        cropBottom = cropBottom,
        textOverlay = textOverlay,
        estimateKey = estimateController.mirrorKey,
        estimateBytes = estimateController.mirrorBytes,
        estimateExact = estimateController.mirrorExact
    )

    /** 把快照成套写回主页状态（含抽样预估缓存镜像） */
    private fun applySelectionSnapshot(snapshot: MainSelectionSnapshot) {
        videoUri = snapshot.videoUriString?.let { Uri.parse(it) }
        videoDurationMs = snapshot.videoDurationMs
        segmentStartMs = snapshot.segmentStartMs
        segmentEndMs = snapshot.segmentEndMs
        sourceFingerprint = snapshot.sourceFingerprint
        sourceWidth = snapshot.sourceWidth
        sourceHeight = snapshot.sourceHeight
        segments = snapshot.segments.map { TimeRange(it.start, it.end) }
        cropLeft = snapshot.cropLeft
        cropTop = snapshot.cropTop
        cropRight = snapshot.cropRight
        cropBottom = snapshot.cropBottom
        textOverlay = snapshot.textOverlay.sanitized()
        estimateController.restoreMirror(
            snapshot.estimateKey, snapshot.estimateBytes, snapshot.estimateExact
        )
    }

    /**
     * 编辑器确认：成套提交新视频状态（裁剪取回传值）。此刻才清
     * 旧预估缓存/抽样副本。
     */
    /** 释放一份持久化读授权（不存在/已释放静默忽略，G36 只保留当前选片）。 */
    private fun releasePersistedRead(uri: Uri?) {
        if (uri == null) return
        runCatching {
            if (contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
            ) {
                contentResolver.releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    private fun commitEditorResult(data: Intent) {
        val editorUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableExtra(VideoEditorActivity.EXTRA_VIDEO_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableExtra<Uri>(VideoEditorActivity.EXTRA_VIDEO_URI)
        }
        val newUri = editorUri ?: pendingNewVideoUri
        val newDurationMs = pendingNewVideoDurationMs
        // 提交新选片后释放旧选片授权（G36 不累积）；同 Uri 重选不释放
        if (videoUri != null && videoUri != newUri) {
            releasePersistedRead(videoUri)
        }
        pendingReselectSnapshot = null
        pendingNewVideoUri = null
        pendingNewVideoDurationMs = 0L
        pendingNewPersistable = false

        // 新视频：清除上一次的体积预估，避免串用（推迟到确认提交才清）
        estimateController.resetForNewSelection()

        videoUri = newUri
        videoDurationMs = newDurationMs
        sourceFingerprint = pendingNewFingerprint
        sourceWidth = pendingNewWidth
        sourceHeight = pendingNewHeight
        pendingNewFingerprint = null
        pendingNewWidth = 0
        pendingNewHeight = 0
        segmentStartMs = data.getLongExtra(
            VideoEditorActivity.EXTRA_START_TIME_MS, 0L
        ).coerceAtLeast(0L)
        segmentEndMs = data.getLongExtra(
            VideoEditorActivity.EXTRA_END_TIME_MS, newDurationMs
        ).coerceAtLeast(0L)
        // 回传参数入口清洗（G41）：裁剪有限/范围、片段钳时长/上限
        val sanitizedReturn = sanitizeEditorReturn(
            cropLeft = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_LEFT, 0f),
            cropTop = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_TOP, 0f),
            cropRight = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_RIGHT, 1f),
            cropBottom = data.getFloatExtra(VideoEditorActivity.EXTRA_CROP_BOTTOM, 1f),
            segments = parseSegmentArray(
                data.getLongArrayExtra(VideoEditorActivity.EXTRA_SEGMENTS)
            ),
            durationMs = newDurationMs
        )
        segments = sanitizedReturn.segments
        cropLeft = sanitizedReturn.cropLeft
        cropTop = sanitizedReturn.cropTop
        cropRight = sanitizedReturn.cropRight
        cropBottom = sanitizedReturn.cropBottom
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

        if (newUri != null && newDurationMs <= 0L) {
            // 打开编辑器前时长没读到：后台补探测，读到再钳制片段并刷新
            lifecycleScope.launch {
                val probe = withContext(Dispatchers.IO) {
                    com.example.gifconverter.processor.SourceProbe.probeUri(
                        applicationContext, newUri, logger
                    )
                }
                if (videoUri == newUri) {
                    videoDurationMs = probe.durationMs
                    sourceFingerprint = probe.fingerprint
                    sourceWidth = probe.displayWidth ?: 0
                    sourceHeight = probe.displayHeight ?: 0
                    if (segmentEndMs <= segmentStartMs ||
                        segmentEndMs > probe.durationMs
                    ) {
                        segmentEndMs = probe.durationMs
                    }
                    updateUI()
                }
            }
        }
        updateUI()
    }

    /**
     * 编辑器取消/打开失败：完整回滚选片前状态（含快照裁剪值）并刷新。
     * 抽样副本文件未被删除，回滚后仍与旧选片对应，可继续复用。
     */
    private fun rollbackPendingReselect() {
        val snapshot = pendingReselectSnapshot
        // 编辑器取消：释放待确认新视频的授权（与当前选片相同则保留）
        if (pendingNewPersistable && pendingNewVideoUri != videoUri) {
            releasePersistedRead(pendingNewVideoUri)
        }
        pendingReselectSnapshot = null
        pendingNewVideoUri = null
        pendingNewVideoDurationMs = 0L
        pendingNewPersistable = false
        pendingNewFingerprint = null
        pendingNewWidth = 0
        pendingNewHeight = 0
        if (snapshot == null) {
            updateUI()
            return
        }
        applySelectionSnapshot(snapshot)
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
        estimateController = SampleEstimateController(
            context = applicationContext,
            logger = logger,
            videoConverter = videoConverter,
            scope = lifecycleScope,
            callbacks = object : SampleEstimateController.Callbacks {
                override fun showToast(message: String) =
                    this@MainActivity.showToast(message)
                override fun setEstimateText(text: String) {
                    tvSizeEstimate.text = text
                }
                override fun setEstimateRowVisible(visible: Boolean) {
                    estimateRow.visibility =
                        if (visible) View.VISIBLE else View.GONE
                }
                override fun setEstimatingUi(estimating: Boolean) {
                    btnEstimate.text = getString(
                        if (estimating) {
                            R.string.btn_cancel_estimate
                        } else {
                            R.string.btn_sample_estimate
                        }
                    )
                    btnConvert.isEnabled = !estimating
                    btnSelectVideo.isEnabled = !estimating
                }
                override fun isConverting(): Boolean =
                    isConverting || ConversionHolder.isRunning
                override fun currentCacheKey(): String? =
                    estimateInputs()?.cacheKey()
                override fun onEstimatingChanged() = updateKeepScreenOn()
                override fun refreshDisplay() = refreshEstimateDisplay()
            }
        )

        logger.i("MainActivity", "应用启动")
        logger.d("BinaryManager", binaryManager.getBinaryInfo())

        // 清理移到 IO 线程（阶段6 G40）：递归删目录/大文件不阻塞主线程启动
        lifecycleScope.launch(Dispatchers.IO) { cleanupOldFiles() }

        initViews()
        setupListeners()
        setupBackPress()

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
            outState.putLong(KEY_PENDING_NEW_DURATION, pendingNewVideoDurationMs)
        }
    }

    private fun restoreSavedState(savedInstanceState: Bundle) {
        readSnapshotFromBundle(savedInstanceState, STATE_PREFIX)?.let { snapshot ->
            applySelectionSnapshot(snapshot)
            logger.i(
                "MainActivity",
                "已恢复选片状态: uri=${snapshot.videoUriString != null} " +
                    "片段=${snapshot.segments.size} 时长=${snapshot.videoDurationMs}ms"
            )
        }
        pendingReselectSnapshot =
            readSnapshotFromBundle(savedInstanceState, PENDING_PREFIX)
        if (pendingReselectSnapshot != null) {
            pendingNewVideoUri =
                savedInstanceState.getString(KEY_PENDING_NEW_URI)?.let { Uri.parse(it) }
            pendingNewVideoDurationMs =
                savedInstanceState.getLong(KEY_PENDING_NEW_DURATION, 0L)
        }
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
                            updateKeepScreenOn()
                        }
                        is ConversionHolder.State.Running -> {
                            isConverting = true
                            updateKeepScreenOn()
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
            is ConversionHolder.Outcome.Success -> showConversionSuccessDialog(
                outcome.gifUri, outcome.fileSize, outcome.locationLabel,
                outcome.notice
            )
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
        updateKeepScreenOn()
        estimateController.resetForNewSelection()
        videoUri = null
        videoDurationMs = 0L
        sourceFingerprint = null
        sourceWidth = 0
        sourceHeight = 0
        segmentStartMs = 0L
        segmentEndMs = 0L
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
        updateKeepScreenOn()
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

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_WRITE_EXTERNAL_STORAGE ||
            !convertAfterPermission
        ) {
            return
        }
        convertAfterPermission = false
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            convertToGif(permissionResolved = true)
        } else {
            AlertDialog.Builder(this)
                .setTitle("未授予存储权限")
                .setMessage(
                    "GIF 将保存到应用目录，不会出现在系统相册中。是否继续转换？"
                )
                .setPositiveButton("继续转换") { _, _ ->
                    convertToGif(permissionResolved = true)
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun setupWindow() {
        val window = window
        // 常亮仅转换/抽样期间（阶段6 S11），updateKeepScreenOn 开关

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
    }

    /** 转换/抽样期间常亮，任务结束清除（S11）。 */
    private fun updateKeepScreenOn() {
        if (isConverting || isEstimating || ConversionHolder.isRunning) {
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        } else {
            window.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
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
        tvVideoInfo = findViewById(R.id.tv_video_info)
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
                estimateController.cancel()
            } else {
                estimateController.start(estimateInputs())
            }
        }
        val btnSettings = toolbar.findViewById<android.widget.ImageButton>(R.id.btn_settings)
        btnSettings.setOnClickListener {
            // 抽样中禁进设置（阶段6 G32）：改参数后旧抽样结果照显过期；
            // 防连点双实例（G37，Manifest singleTop 双保险）
            if (isEstimating) {
                showToast("正在抽样预估，请先取消或等待完成")
                return@setOnClickListener
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastSettingsClickMs < 600L) return@setOnClickListener
            lastSettingsClickMs = now
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
        btnCancelConversion.setOnClickListener {
            logger.i("MainActivity", "用户取消转换")
            // 持有者内部同时 job cancel + 其 VideoConverter.cancelConversion()
            ConversionHolder.cancel()
        }
    }

    /**
     * 转换/抽样中返回确认（阶段6 G37）：转换在 application 作用域
     * 后台继续、重开应用可接回结果，但须让用户知情选择，
     * 不再无感知退出。
     */
    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        isConverting || ConversionHolder.isRunning -> {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("正在转换")
                                .setMessage(
                                    "退出后转换将在后台继续，重新打开应用" +
                                        "可查看进度与结果。"
                                )
                                .setPositiveButton("后台继续并退出") { _, _ ->
                                    finish()
                                }
                                .setNegativeButton("取消转换") { _, _ ->
                                    ConversionHolder.cancel()
                                }
                                .setNeutralButton("留在本页", null)
                                .show()
                        }
                        isEstimating -> {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("正在抽样预估")
                                .setMessage("退出将取消本次抽样预估。")
                                .setPositiveButton("取消预估并退出") { _, _ ->
                                    estimateController.cancel()
                                    finish()
                                }
                                .setNegativeButton("留在本页", null)
                                .show()
                        }
                        else -> finish()
                    }
                }
            }
        )
    }

    private fun openTrimActivity(uri: Uri) {
        lifecycleScope.launch {
            try {
                // 选片校验（阶段6 S15）：一次探测 MIME/可读/时长，
                // 不合格不进编辑器、回滚旧选片并明确提示
                val probe = withContext(Dispatchers.IO) {
                    com.example.gifconverter.processor.SourceProbe.probeUri(
                        applicationContext, uri, logger
                    )
                }
                val invalidReason =
                    com.example.gifconverter.processor.SourceProbe
                        .validatePickedVideo(
                            probe.mimeType, probe.readable, probe.durationMs
                        )
                if (invalidReason != null) {
                    logger.w("MainActivity", "选片校验不通过: $invalidReason")
                    rollbackPendingReselect()
                    showToast(invalidReason)
                    return@launch
                }
                // 待确认新视频探测结果：编辑器确认提交时直接用
                if (pendingNewVideoUri == uri) {
                    pendingNewVideoDurationMs = probe.durationMs
                    pendingNewFingerprint = probe.fingerprint
                    pendingNewWidth = probe.displayWidth ?: 0
                    pendingNewHeight = probe.displayHeight ?: 0
                }
                val intent = VideoEditorActivity.newIntent(
                    this@MainActivity,
                    uri,
                    0L,
                    probe.durationMs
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
        if (videoDurationMs > 0L) {
            segmentEndMs = minOf(segmentEndMs, videoDurationMs)
        }
        val hasVideo = videoUri != null
        emptyState.visibility = if (hasVideo) View.GONE else View.VISIBLE
        btnSelectVideo.visibility = View.VISIBLE
        btnConvert.visibility = if (hasVideo) View.VISIBLE else View.GONE
        updateVideoInfo()
        refreshEstimateDisplay()
    }

    /** 已选视频信息行（S11）：时长 · 分辨率 · 片段数（总时长）。 */
    private fun updateVideoInfo() {
        if (!::tvVideoInfo.isInitialized || videoUri == null) {
            if (::tvVideoInfo.isInitialized) tvVideoInfo.visibility = View.GONE
            return
        }
        fun formatMs(ms: Long): String {
            val totalSec = ms / 1000L
            return "%d:%02d".format(totalSec / 60, totalSec % 60)
        }
        val parts = mutableListOf<String>()
        if (videoDurationMs > 0L) parts += "时长 ${formatMs(videoDurationMs)}"
        if (sourceWidth > 0 && sourceHeight > 0) {
            parts += "分辨率 ${sourceWidth}×$sourceHeight"
        }
        val segs = effectiveSegments()
        if (segs.isNotEmpty()) {
            parts += "${segs.size} 个片段（共 ${formatMs(totalDurationMs())}）"
        }
        tvVideoInfo.text = parts.joinToString(" · ")
        tvVideoInfo.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 当前生效片段（源时间轴毫秒）：编辑器片段优先，否则起止时间单片段 */
    private fun effectiveSegments(): List<TimeRange> = when {
        segments.isNotEmpty() -> segments
        segmentEndMs > segmentStartMs -> listOf(
            TimeRange(segmentStartMs, segmentEndMs)
        )
        else -> emptyList()
    }

    private fun totalDurationMs(): Long =
        effectiveSegments().sumOf { it.end - it.start }

    /**
     * 当前生效配置：裁剪只认编辑页确认回传值（阶段3 口径统一），
     * 与文字预览同一口径；旧 pendingCrop 旁路持久化不再参与，
     * 避免重开编辑时预览全幅、导出却被旧裁剪的口径漂移。
     */
    private fun currentConfigs(): Pair<AppConfig.FFmpegConfig, AppConfig.GifskiConfig> {
        val appConfig = settingsManager.getAppConfig()
        val effectiveCrop = floatArrayOf(cropLeft, cropTop, cropRight, cropBottom)
        val ffmpegConfig = appConfig.ffmpeg.copy(
            cropLeft = effectiveCrop[0],
            cropTop = effectiveCrop[1],
            cropRight = effectiveCrop[2],
            cropBottom = effectiveCrop[3]
        )
        return ffmpegConfig to appConfig.gifski
    }

    /** 当前预估输入快照；无选片返回 null。 */
    private fun estimateInputs(): SampleEstimateController.Inputs? {
        val uri = videoUri ?: return null
        val (ffmpegConfig, gifskiConfig) = currentConfigs()
        return SampleEstimateController.Inputs(
            uri = uri,
            segments = effectiveSegments(),
            ffmpegConfig = ffmpegConfig,
            gifskiConfig = gifskiConfig,
            textOverlay = textOverlay,
            sourceFingerprint = sourceFingerprint ?: "",
            totalDurationMs = totalDurationMs()
        )
    }

    private fun refreshEstimateDisplay() {
        if (::estimateController.isInitialized) {
            estimateController.refresh(estimateInputs())
        }
    }

    private fun convertToGif(permissionResolved: Boolean = false) {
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

        val durationMs = totalDurationMs()
        if (durationMs <= 0L) {
            showToast("片段时间无效")
            return
        }

        // Android 9 及以下保存到公共 Pictures/小萌GIF 需要旧式存储权限
        // （Manifest maxSdkVersion=28）。阶段6 G30：请求后等结果再启动，
        // 不再请求完立即转换（旧版权限还没批、导出已回退应用目录）；
        // 拒绝时弹窗明示回退应用目录，用户确认才继续。
        if (!permissionResolved &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            convertAfterPermission = true
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_WRITE_EXTERNAL_STORAGE
            )
            return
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
            sourceUri.toString(), effectiveSegments(), ffmpegConfig, gifskiConfig,
            textOverlay, sourceFingerprint ?: ""
        )
        val cachedEstimate = estimateController.cached(estimateKey)
        val started = ConversionHolder.start(
            applicationContext,
            ConversionHolder.Request(
                sourceUri = sourceUri,
                segmentStartMs = segmentStartMs,
                durationMs = durationMs,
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
        updateKeepScreenOn()
        progressOverlay.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        tvProgress.text = "正在准备..."
        tvProgressDetail.text = "正在复制视频文件..."
    }

}
