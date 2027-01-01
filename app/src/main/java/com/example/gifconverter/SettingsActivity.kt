package com.example.gifconverter

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.SettingsManager
import com.example.gifconverter.settings.ParamBinder
import com.example.gifconverter.settings.ParamGroup
import com.example.gifconverter.settings.ParamSpec
import com.example.gifconverter.settings.SettingsParams
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * 设置页（阶段4 表驱动）：29 个数值参数全部由 [SettingsParams] 参数表
 * 经 [ParamBinder] 绑定（滑杆/数字输入/回填/同步），本类只保留开关组、
 * 预设、导出目录、状态保存与许可页。
 *
 * 持久化模型统一为「待保存」：参数与导出目录选择都改在内存里，
 * 点保存才一次 commit 落盘（导出目录授权本身在选择时向系统取得，
 * 放弃修改时释放未落盘的新授权）；未保存离开、重置均有确认。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var logger: Logger
    private lateinit var settingsManager: SettingsManager
    private lateinit var appConfig: AppConfig
    private lateinit var binder: ParamBinder

    private lateinit var spinnerScaleAlgo: Spinner
    private lateinit var spinnerZscaleDither: Spinner
    private lateinit var spinnerAspectRatio: Spinner
    private lateinit var switchDenoise: SwitchMaterial
    private lateinit var switchSharpen: SwitchMaterial
    private lateinit var switchDeband: SwitchMaterial
    private lateinit var switchColorAdjust: SwitchMaterial
    private lateinit var switchGradfun: SwitchMaterial
    private lateinit var switchUseOriginalResolution: SwitchMaterial
    private lateinit var switchAutoFps: SwitchMaterial
    private lateinit var tvDitherNote: TextView
    private lateinit var tvDebandGradfunNote: TextView
    private lateinit var btnSave: MaterialButton
    private lateinit var switchFast: SwitchMaterial
    private lateinit var switchCustomExport: SwitchMaterial
    private lateinit var tvExportPath: TextView
    private lateinit var btnSelectExportPath: MaterialButton
    private val presetButtons = mutableMapOf<String, MaterialButton>()

    // 回填设置期间为 true，避免监听器把已保存的值覆盖成默认值
    private var isLoadingSettings = true

    // 滤镜开关与子参数分离常驻在 appConfig 里：关→开恢复关闭前
    // 参数、保存落盘、重进恢复都走同一份配置，不再另设页面缓存。

    // 待保存的导出目录选择（点保存才落盘，与参数同一口径）
    private var pendingExportUri: Uri? = null
    private var pendingExportPath: String = ""
    private var pendingExportEnabled: Boolean = false
    // 目录选择器拉起前的开关状态，取消时回滚
    private var pickerAwaiting = false
    private var pickerPreviousEnabled = false

    // 脏检查基线：进入页面/保存/重置时的已落盘状态
    private var baselineConfig: Map<String, String> = emptyMap()
    private var baselineExportUri: String? = null
    private var baselineExportPath: String = ""
    private var baselineExportEnabled: Boolean = false

    private val folderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            val wasAwaiting = pickerAwaiting
            pickerAwaiting = false
            if (uri == null) {
                // 取消选择：开关与文本回滚到拉起前状态，不留半开状态
                if (wasAwaiting) {
                    refreshExportUi(enabled = pickerPreviousEnabled)
                    Toast.makeText(this, "已取消选择导出目录", Toast.LENGTH_SHORT).show()
                }
                return@registerForActivityResult
            }
            try {
                // 持久化授权须在选择时向系统取得，重启后仍可写入该目录
                // （部分第三方 provider 不支持，失败也不影响本次使用）；
                // 选择本身待点保存才落盘，放弃修改时释放这份新授权
                val persistGranted = runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }.isSuccess
                // 重复选目录释放上一份未落盘授权（阶段6 G36 不累积）
                val previousPending = pendingExportUri
                if (previousPending != null && previousPending != uri &&
                    previousPending.toString() != baselineExportUri
                ) {
                    releaseExportPermission(previousPending)
                }
                pendingExportUri = uri
                pendingExportPath = uriToPath(uri).ifEmpty { uri.toString() }
                refreshExportUi(enabled = true)
                logger.d("SettingsActivity", "导出目录已选择（待保存）: $pendingExportPath")
                if (persistGranted) {
                    Toast.makeText(
                        this, "已选择导出目录，点击保存生效", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    // 授权取得失败给明确出路，不等保存时才死循环报错
                    AlertDialog.Builder(this)
                        .setTitle("导出目录授权失败")
                        .setMessage(
                            "该目录不支持持久授权，重启后可能无法写入，" +
                                "保存时会被拒绝。\n\n出路：换选系统文件管理器" +
                                "中的本地目录；或关闭「使用自定义导出路径」" +
                                "改用默认路径。当前参数尚未保存。"
                        )
                        .setPositiveButton("知道了", null)
                        .show()
                }
                refreshDirtyIndicator()
            } catch (e: Exception) {
                logger.e("SettingsActivity", "选择导出路径失败", e)
                Toast.makeText(this, "选择导出路径失败: ${e.message}", Toast.LENGTH_SHORT).show()
                if (wasAwaiting) refreshExportUi(enabled = pickerPreviousEnabled)
            }
        }

    /** 将 SAF 树 URI 转为展示用文件路径（真正写入走树 URI 本身）。 */
    private fun uriToPath(uri: Uri): String {
        if (uri.scheme == "content") {
            val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
            if (docId != null) {
                return docIdToDisplayPath(
                    docId,
                    android.os.Environment.getExternalStorageDirectory().absolutePath
                )
            }
        }
        if (uri.scheme == "file") {
            return uri.path ?: ""
        }
        return ""
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        logger = Logger.getInstance(this)
        try {
            setContentView(R.layout.activity_settings)
            findViewById<View>(R.id.bottom_bar).applyBottomSystemBarPadding()
            initViews()
            settingsManager = SettingsManager(this)

            // 基线先按已落盘状态捕获，旋转/进程重建恢复未保存修改后仍可比对
            captureExportBaseline()
            val savedConfig = settingsManager.getAppConfig()
            baselineConfig = restoreBaselineConfig(savedInstanceState)
                ?: AppConfig.encodeState(savedConfig.sanitized())
            // 旋转/进程重建时优先恢复未保存的修改，而非 prefs 里的旧值
            appConfig = (restoreConfigFromState(savedInstanceState) ?: savedConfig).sanitized()
            restorePendingExport(savedInstanceState)

            binder = ParamBinder(
                activity = this,
                specs = SettingsParams.specs,
                getConfig = { appConfig },
                setConfig = { appConfig = it },
                isLoading = { isLoadingSettings },
                displayValue = { spec ->
                    spec.read(appConfig) ?: spec.defaultValue
                },
                displayTextOverride = { spec, _ ->
                    if (spec.key == "fps" && appConfig.ffmpeg.autoFpsFromSource) {
                        "自动≤24"
                    } else {
                        null
                    }
                },
                canInputNumber = { spec -> canInputNumber(spec) },
                onNumberClick = { spec, current -> showNumberInputDialog(spec, current) },
                onUserChanged = { spec ->
                    // 手动改帧率已在参数表退出自动帧率，开关同步回填
                    if (spec.key == "fps" && ::switchAutoFps.isInitialized) {
                        val wasLoading = isLoadingSettings
                        isLoadingSettings = true
                        switchAutoFps.isChecked = appConfig.ffmpeg.autoFpsFromSource
                        isLoadingSettings = wasLoading
                        refreshFpsEnabled()
                    }
                    updatePresetHighlight()
                }
            )
            binder.bind()
            setupSpinners()
            setupSwitches()
            setupButtons()
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = confirmLeaveIfDirty()
            })
            loadSettings()
        } catch (e: Exception) {
            logger.e("SettingsActivity", "onCreate failed", e)
            // 不静默 finish：明确提示失败原因
            Toast.makeText(
                applicationContext,
                "设置页打开失败: ${e.message ?: e.javaClass.simpleName}",
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }

    private fun initViews() {
        spinnerScaleAlgo = findViewById(R.id.spinner_scale_algo)
        spinnerZscaleDither = findViewById(R.id.spinner_zscale_dither)
        spinnerAspectRatio = findViewById(R.id.spinner_aspect_ratio)
        switchDenoise = findViewById(R.id.switch_denoise)
        switchSharpen = findViewById(R.id.switch_sharpen)
        switchDeband = findViewById(R.id.switch_deband)
        switchColorAdjust = findViewById(R.id.switch_color_adjust)
        switchGradfun = findViewById(R.id.switch_gradfun)
        switchUseOriginalResolution = findViewById(R.id.switch_use_original_resolution)
        switchAutoFps = findViewById(R.id.switch_auto_fps)
        tvDitherNote = findViewById(R.id.tv_dither_note)
        tvDebandGradfunNote = findViewById(R.id.tv_deband_gradfun_note)
        switchFast = findViewById(R.id.switch_fast)
        switchCustomExport = findViewById(R.id.switch_custom_export)
        tvExportPath = findViewById(R.id.tv_export_path)
        btnSelectExportPath = findViewById(R.id.btn_select_export_path)
        for (preset in SettingsParams.presets) {
            presetButtons[preset.key] = findViewById(preset.buttonId)
        }
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "设置"
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                confirmLeaveIfDirty()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // ---- 状态保存/恢复（未落盘修改、待保存导出、脏基线） ----

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::appConfig.isInitialized) return
        syncSlidersToConfig()
        for ((key, value) in AppConfig.encodeState(appConfig)) {
            outState.putString(STATE_CONFIG_PREFIX + key, value)
        }
        for ((key, value) in baselineConfig) {
            outState.putString(STATE_BASELINE_PREFIX + key, value)
        }
        if (::switchCustomExport.isInitialized) {
            outState.putBoolean(STATE_EXPORT_SWITCH, switchCustomExport.isChecked)
            outState.putString(STATE_EXPORT_URI, pendingExportUri?.toString())
            outState.putString(STATE_EXPORT_PATH_TEXT, pendingExportPath)
            outState.putBoolean(STATE_PICKER_AWAITING, pickerAwaiting)
            outState.putBoolean(STATE_PICKER_PREVIOUS, pickerPreviousEnabled)
        }
    }

    private fun decodeWithPrefix(state: Bundle?, prefix: String): AppConfig? {
        if (state == null) return null
        val map = mutableMapOf<String, String>()
        for (key in state.keySet()) {
            if (key.startsWith(prefix)) {
                state.getString(key)?.let { map[key.removePrefix(prefix)] = it }
            }
        }
        return if (map.isEmpty()) null else AppConfig.decodeState(map)
    }

    private fun restoreConfigFromState(savedInstanceState: Bundle?): AppConfig? =
        decodeWithPrefix(savedInstanceState, STATE_CONFIG_PREFIX)

    private fun restoreBaselineConfig(savedInstanceState: Bundle?): Map<String, String>? {
        val decoded = decodeWithPrefix(savedInstanceState, STATE_BASELINE_PREFIX)
            ?: return null
        return AppConfig.encodeState(decoded)
    }

    private fun captureExportBaseline() {
        baselineExportUri = settingsManager.getExportTreeUri()?.toString()
        baselineExportPath = settingsManager.getExportDisplayPath()
        baselineExportEnabled = settingsManager.hasCustomExportPath()
    }

    private fun restorePendingExport(savedInstanceState: Bundle?) {
        if (savedInstanceState != null &&
            savedInstanceState.containsKey(STATE_EXPORT_SWITCH)
        ) {
            pendingExportUri =
                savedInstanceState.getString(STATE_EXPORT_URI)?.let { Uri.parse(it) }
            pendingExportPath =
                savedInstanceState.getString(STATE_EXPORT_PATH_TEXT) ?: ""
            pickerAwaiting = savedInstanceState.getBoolean(STATE_PICKER_AWAITING)
            pickerPreviousEnabled = savedInstanceState.getBoolean(STATE_PICKER_PREVIOUS)
            pendingExportEnabled =
                savedInstanceState.getBoolean(STATE_EXPORT_SWITCH)
        } else {
            pendingExportUri = settingsManager.getExportTreeUri()
            pendingExportPath = settingsManager.getExportDisplayPath()
            pendingExportEnabled = baselineExportEnabled
        }
    }

    // ---- 滑杆同步 ----

    /**
     * 把全部滑杆当前位置同步进 appConfig（用户调整已即时写回，
     * 保存/旋转前再补一次，拖动中途的值也不丢）；滤镜关闭时
     * 子参数常驻，滑杆保留值照常同步、enabled 不动。
     */
    private fun syncSlidersToConfig() {
        if (!::binder.isInitialized) return
        appConfig = SettingsParams.syncSliders(appConfig, binder.values())
    }

    private fun canInputNumber(spec: ParamSpec): Boolean = when {
        // 原分辨率开启时宽度滑杆与数字输入一并禁用，语义一致
        spec.key == "resolution" -> !appConfig.ffmpeg.useOriginalResolution
        // 自动帧率时数值可点：对话框说明自动态，不走数字输入误退
        spec.key == "fps" -> true
        else -> when (spec.group) {
            ParamGroup.DENOISE -> switchDenoise.isChecked
            ParamGroup.SHARPEN -> switchSharpen.isChecked
            ParamGroup.DEBAND -> switchDeband.isChecked
            ParamGroup.COLOR_ADJUST -> switchColorAdjust.isChecked
            ParamGroup.GRADFUN -> switchGradfun.isChecked
            ParamGroup.NONE -> true
        }
    }

    // ---- Spinner / 开关 / 按钮 ----

    private fun setupSpinner(
        spinner: Spinner,
        arrayRes: Int,
        onSelect: (Int) -> Unit
    ) {
        try {
            val adapter = ArrayAdapter.createFromResource(
                this, arrayRes, R.layout.spinner_item
            )
            adapter.setDropDownViewResource(
                R.layout.spinner_dropdown_item
            )
            spinner.adapter = adapter
        } catch (e: Exception) {
            logger.e("SettingsActivity", "Error setting spinner adapter", e)
        }
        spinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: android.widget.AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isLoadingSettings) return
                    onSelect(position)
                    updatePresetHighlight()
                }

                override fun onNothingSelected(
                    parent: android.widget.AdapterView<*>?
                ) = Unit
            }
    }

    private fun setupSpinners() {
        // 顺序与 arrays.xml / 枚举声明一致
        setupSpinner(spinnerScaleAlgo, R.array.scale_algorithms) { position ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.values()
                        .getOrElse(position) {
                            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36
                        }
                )
            )
            refreshDitherEnabled()
        }
        setupSpinner(spinnerZscaleDither, R.array.zscale_dither) { position ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.values()
                        .getOrElse(position) { AppConfig.FFmpegConfig.ZscaleDither.NONE }
                )
            )
        }
        setupSpinner(spinnerAspectRatio, R.array.aspect_ratios) { position ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    aspectRatio = AppConfig.FFmpegConfig.AspectRatio.values()
                        .getOrElse(position) { AppConfig.FFmpegConfig.AspectRatio.AUTO }
                )
            )
        }
    }

    /** 滤镜开关通用绑定：只翻 enabled，子参数常驻保留不重置。 */
    private fun bindFilterSwitch(
        switch: SwitchMaterial,
        group: ParamGroup,
        apply: (Boolean) -> Unit
    ) {
        switch.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            apply(isChecked)
            binder.refreshGroup(group)
            binder.setGroupEnabled(group, isChecked)
            refreshDebandGradfunNote()
            refreshDirtyIndicator()
        }
    }

    private fun setupSwitches() {
        bindFilterSwitch(switchDenoise, ParamGroup.DENOISE) { enabled ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    filters = appConfig.ffmpeg.filters.copy(denoiseEnabled = enabled)
                )
            )
        }
        bindFilterSwitch(switchSharpen, ParamGroup.SHARPEN) { enabled ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    filters = appConfig.ffmpeg.filters.copy(sharpenEnabled = enabled)
                )
            )
        }
        bindFilterSwitch(switchDeband, ParamGroup.DEBAND) { enabled ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    filters = appConfig.ffmpeg.filters.copy(debandEnabled = enabled)
                )
            )
        }
        bindFilterSwitch(switchColorAdjust, ParamGroup.COLOR_ADJUST) { enabled ->
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    filters = appConfig.ffmpeg.filters.copy(
                        colorAdjustEnabled = enabled
                    )
                )
            )
        }
        // 渐变修复：参数常驻配置，开关只切换启用标记、不重置参数
        switchGradfun.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    filters = appConfig.ffmpeg.filters.copy(gradfun = isChecked)
                )
            )
            binder.refreshGroup(ParamGroup.GRADFUN)
            binder.setGroupEnabled(ParamGroup.GRADFUN, isChecked)
            refreshDebandGradfunNote()
            refreshDirtyIndicator()
        }
        // 原视频分辨率：开启后最大输出宽度滑杆失效
        switchUseOriginalResolution.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(useOriginalResolution = isChecked)
            )
            refreshResolutionEnabled()
            updatePresetHighlight()
        }
        // 自动帧率独立开关：开时帧率滑杆禁用、数值显示自动；
        // 手动改帧率（滑杆/数字）退出自动的语义保留在参数表 userWrite
        switchAutoFps.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(autoFpsFromSource = isChecked)
            )
            refreshFpsEnabled()
            binder.refresh(SettingsParams.spec("fps"))
            updatePresetHighlight()
        }
        switchFast.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(gifski = appConfig.gifski.copy(fastMode = isChecked))
            updatePresetHighlight()
        }
        // 自定义导出路径：与参数同一口径，待点保存才落盘
        switchCustomExport.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            pendingExportEnabled = isChecked
            if (isChecked) {
                btnSelectExportPath.isEnabled = true
                if (pendingExportUri == null) {
                    tvExportPath.text = "请选择导出目录"
                    launchFolderPicker(previousEnabled = false)
                } else {
                    // 关→开保留待保存选择，不必重选
                    tvExportPath.text = pendingExportPath
                }
            } else {
                // 关开关只停用、保留待保存选择与授权（误触关开可恢复）；
                // 保存为默认路径时再释放旧授权，放弃修改时释放未落盘授权
                btnSelectExportPath.isEnabled = false
                tvExportPath.text = if (pendingExportUri != null) {
                    "使用默认路径（已选目录保留，重新开启可恢复）"
                } else {
                    "使用默认路径"
                }
            }
            refreshDirtyIndicator()
        }
    }

    private fun refreshResolutionEnabled() {
        val original = appConfig.ffmpeg.useOriginalResolution
        binder.setEnabled("resolution", !original)
        binder.valueView("resolution")?.alpha = if (original) 0.5f else 1f
    }

    /** 自动帧率开时帧率滑杆禁用（数值文本仍可点看自动态说明）。 */
    private fun refreshFpsEnabled() {
        binder.setEnabled("fps", !appConfig.ffmpeg.autoFpsFromSource)
    }

    /** 抖动仅 zscale 档生效：swscale 档禁用下拉并显示注脚。 */
    private fun refreshDitherEnabled() {
        val zscale = appConfig.ffmpeg.scaleAlgorithm.isZscale
        spinnerZscaleDither.isEnabled = zscale
        spinnerZscaleDither.alpha = if (zscale) 1f else 0.5f
        tvDitherNote.visibility = if (zscale) View.GONE else View.VISIBLE
    }

    /** deband 与 gradfun 双开互斥提示（不强制关）：双重去色带叠加。 */
    private fun refreshDebandGradfunNote() {
        if (!::tvDebandGradfunNote.isInitialized) return
        val both = appConfig.ffmpeg.filters.debandEnabled &&
            appConfig.ffmpeg.filters.gradfun
        tvDebandGradfunNote.visibility = if (both) View.VISIBLE else View.GONE
    }

    /** 脏状态指示：标题加星 + 保存按钮变色/加星（LakeUI 令牌内）。 */
    private fun refreshDirtyIndicator() {
        if (!::btnSave.isInitialized || !::appConfig.isInitialized) return
        val dirty = isDirty()
        supportActionBar?.title = dirtyTitle(dirty)
        btnSave.text = if (dirty) "保存设置 *" else "保存设置"
        btnSave.backgroundTintList = if (dirty) {
            ColorStateList.valueOf(getColor(R.color.color_button_accent))
        } else {
            null
        }
    }

    private fun launchFolderPicker(previousEnabled: Boolean) {
        pickerAwaiting = true
        pickerPreviousEnabled = previousEnabled
        folderPickerLauncher.launch(null)
    }

    /** 按待保存导出选择刷新开关/按钮/文本（不触发监听器副作用）。 */
    private fun refreshExportUi(enabled: Boolean) {
        pendingExportEnabled = enabled
        val wasLoading = isLoadingSettings
        isLoadingSettings = true
        switchCustomExport.isChecked = enabled
        btnSelectExportPath.isEnabled = enabled
        tvExportPath.text = when {
            !enabled && pendingExportUri != null ->
                "使用默认路径（已选目录保留，重新开启可恢复）"
            !enabled -> "使用默认路径"
            pendingExportUri != null ->
                pendingExportPath.ifEmpty { "已选择自定义目录" }
            else -> "请选择导出目录"
        }
        isLoadingSettings = wasLoading
    }

    private fun setupButtons() {
        btnSave = findViewById(R.id.btn_save)
        btnSave.setOnClickListener { saveSettings() }
        findViewById<MaterialButton>(R.id.btn_reset).setOnClickListener {
            confirmReset()
        }
        findViewById<MaterialButton>(R.id.btn_licenses).setOnClickListener {
            showOpenSourceLicenses()
        }
        // 外观主题三档：立即生效并记住（独立 prefs，不进待保存模型）
        val themeButtons = listOf(
            ThemeMode.SYSTEM to R.id.btn_theme_system,
            ThemeMode.LIGHT to R.id.btn_theme_light,
            ThemeMode.DARK to R.id.btn_theme_dark
        )
        fun refreshThemeButtons() {
            val current = ThemeMode.current(this)
            for ((mode, id) in themeButtons) {
                val button = findViewById<MaterialButton>(id)
                val selected = mode == current
                button.isSelected = selected
                button.backgroundTintList = ColorStateList.valueOf(
                    getColor(if (selected) R.color.color_button_primary else R.color.transparent)
                )
                button.setTextColor(
                    getColor(if (selected) R.color.white else R.color.color_accent_text)
                )
                button.strokeColor = ColorStateList.valueOf(
                    getColor(
                        if (selected) R.color.color_button_primary
                        else R.color.color_glass_stroke
                    )
                )
            }
        }
        for ((mode, id) in themeButtons) {
            findViewById<MaterialButton>(id).setOnClickListener {
                ThemeMode.set(this, mode)
                refreshThemeButtons()
            }
        }
        refreshThemeButtons()
        for (preset in SettingsParams.presets) {
            presetButtons[preset.key]?.setOnClickListener { applyPreset(preset) }
        }
        btnSelectExportPath.setOnClickListener {
            launchFolderPicker(previousEnabled = switchCustomExport.isChecked)
        }
    }

    private fun applyPreset(preset: SettingsParams.PresetSpec) {
        // 套用预设不覆盖待保存的导出目录选择（loadSettings 不回填导出区）
        appConfig = preset.applyTo(appConfig)
        loadSettings()
        Toast.makeText(this, "已套用预设，请点击保存生效", Toast.LENGTH_SHORT).show()
    }

    /** 当前配置正好等于某预设时高亮对应按钮（手动改参后自动取消）。 */
    private fun updatePresetHighlight() {
        if (!::appConfig.isInitialized) return
        refreshDirtyIndicator()
        for (preset in SettingsParams.presets) {
            val button = presetButtons[preset.key] ?: continue
            val selected = preset.matches(appConfig)
            button.isSelected = selected
            if (selected) {
                button.backgroundTintList =
                    ColorStateList.valueOf(getColor(R.color.color_button_primary))
                button.setTextColor(getColor(R.color.white))
                button.strokeColor =
                    ColorStateList.valueOf(getColor(R.color.color_button_primary))
            } else {
                button.backgroundTintList =
                    ColorStateList.valueOf(getColor(R.color.transparent))
                button.setTextColor(getColor(R.color.color_accent_text))
                button.strokeColor =
                    ColorStateList.valueOf(getColor(R.color.color_accent_text))
            }
        }
    }

    // ---- 回填 / 保存 / 重置 / 离开 ----

    private fun loadSettings() {
        isLoadingSettings = true
        // 先钳制对齐再回填：旧 prefs 越界值也不会让 Slider 赋值抛异常
        appConfig = appConfig.sanitized()
        spinnerScaleAlgo.setSelection(appConfig.ffmpeg.scaleAlgorithm.ordinal)
        spinnerZscaleDither.setSelection(appConfig.ffmpeg.zscaleDither.ordinal)
        spinnerAspectRatio.setSelection(appConfig.ffmpeg.aspectRatio.ordinal)
        // 滤镜子参数常驻：关闭时滑杆显示保留值，开启即恢复
        binder.refreshAll()
        refreshDitherEnabled()
        switchUseOriginalResolution.isChecked = appConfig.ffmpeg.useOriginalResolution
        refreshResolutionEnabled()
        switchAutoFps.isChecked = appConfig.ffmpeg.autoFpsFromSource
        refreshFpsEnabled()
        switchDenoise.isChecked = appConfig.ffmpeg.filters.denoiseEnabled
        binder.setGroupEnabled(ParamGroup.DENOISE, switchDenoise.isChecked)
        switchSharpen.isChecked = appConfig.ffmpeg.filters.sharpenEnabled
        binder.setGroupEnabled(ParamGroup.SHARPEN, switchSharpen.isChecked)
        switchDeband.isChecked = appConfig.ffmpeg.filters.debandEnabled
        binder.setGroupEnabled(ParamGroup.DEBAND, switchDeband.isChecked)
        switchColorAdjust.isChecked = appConfig.ffmpeg.filters.colorAdjustEnabled
        binder.setGroupEnabled(ParamGroup.COLOR_ADJUST, switchColorAdjust.isChecked)
        switchGradfun.isChecked = appConfig.ffmpeg.filters.gradfun
        binder.setGroupEnabled(ParamGroup.GRADFUN, switchGradfun.isChecked)
        switchFast.isChecked = appConfig.gifski.fastMode
        refreshDebandGradfunNote()
        // 导出区按待保存选择回填（预设/重置不覆盖未保存的导出开关）
        refreshExportUi(enabled = pendingExportEnabled)
        isLoadingSettings = false
        updatePresetHighlight()
    }

    private fun isDirty(): Boolean {
        syncSlidersToConfig()
        if (AppConfig.encodeState(appConfig) != baselineConfig) return true
        val exportEnabled = switchCustomExport.isChecked
        if (exportEnabled != baselineExportEnabled) return true
        if (!exportEnabled) return false
        return pendingExportUri?.toString() != baselineExportUri ||
            pendingExportPath != baselineExportPath
    }

    private fun confirmLeaveIfDirty() {
        if (!::appConfig.isInitialized || !isDirty()) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("未保存的修改")
            .setMessage("设置尚未保存，离开将丢失修改。")
            .setPositiveButton("保存并离开") { _, _ -> saveSettings() }
            .setNegativeButton("放弃修改") { _, _ -> discardAndFinish() }
            .setNeutralButton("继续编辑", null)
            .show()
    }

    private fun discardAndFinish() {
        // 释放未落盘新选目录的授权，不留孤儿授权
        val pending = pendingExportUri
        if (pending != null && pending.toString() != baselineExportUri) {
            releaseExportPermission(pending)
        }
        finish()
    }

    private fun releaseExportPermission(uri: Uri) {
        runCatching {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    /** 保存：校验参数与导出目录后一次 commit，成功才报已保存并离开。 */
    private fun saveSettings(): Boolean {
        return try {
            syncSlidersToConfig()
            appConfig = appConfig.sanitized()
            val errors = appConfig.validate()
            if (errors.isNotEmpty()) {
                Toast.makeText(
                    this,
                    errors.joinToString("；") + "（参数尚未保存）",
                    Toast.LENGTH_LONG
                ).show()
                return false
            }
            val exportEnabled = switchCustomExport.isChecked
            if (!settingsManager.validateExportSelection(
                    if (exportEnabled) pendingExportUri else null,
                    exportEnabled,
                    pendingExportPath
                )
            ) {
                Toast.makeText(
                    this,
                    exportSaveErrorMessage(
                        exportEnabled,
                        pendingExportUri != null,
                        pendingExportPath.isEmpty()
                    ),
                    Toast.LENGTH_LONG
                ).show()
                return false
            }
            val oldSavedUri = settingsManager.getExportTreeUri()
            val saved = settingsManager.saveSettingsAndExport(
                appConfig,
                if (exportEnabled) pendingExportUri else null,
                if (exportEnabled) pendingExportPath else ""
            )
            if (!saved) {
                Toast.makeText(
                    this, "保存设置失败，参数尚未保存，请重试",
                    Toast.LENGTH_SHORT
                ).show()
                return false
            }
            // 旧目录授权随选择变更释放，不累积（关开关保存默认路径
            // 时即使待保存选择保留了旧目录，也释放已落盘授权）
            if (oldSavedUri != null &&
                (!exportEnabled ||
                    oldSavedUri.toString() != pendingExportUri?.toString())
            ) {
                releaseExportPermission(oldSavedUri)
            }
            baselineConfig = AppConfig.encodeState(appConfig)
            captureExportBaseline()
            refreshDirtyIndicator()
            Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            finish()
            true
        } catch (e: Exception) {
            Toast.makeText(
                this, "保存设置失败，参数尚未保存: ${e.message}",
                Toast.LENGTH_SHORT
            ).show()
            false
        }
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("重置设置")
            .setMessage("全部参数将恢复默认（导出目录保留），确定重置？")
            .setPositiveButton("重置") { _, _ -> resetSettings() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun resetSettings() {
        if (!settingsManager.resetToDefaults()) {
            Toast.makeText(this, "重置失败，请重试", Toast.LENGTH_SHORT).show()
            return
        }
        // 导出目录选择与授权保留，参数（含滤镜保留值）恢复默认
        appConfig = settingsManager.getAppConfig()
        loadSettings()
        baselineConfig = AppConfig.encodeState(appConfig)
        Toast.makeText(this, "已重置为默认设置（导出目录保留）", Toast.LENGTH_SHORT).show()
    }

    private fun showNumberInputDialog(spec: ParamSpec, currentValue: Float) {
        // 自动帧率态点数值只说明不输入：不再拿占位帧率填对话框，
        // 原样点确定也不会误退自动帧率；手动设置先关自动开关
        if (spec.key == "fps" && appConfig.ffmpeg.autoFpsFromSource) {
            AlertDialog.Builder(this)
                .setTitle("自动帧率")
                .setMessage(
                    "当前为自动帧率：转换时按源帧率整除选取输出帧率" +
                        "（上限 24fps，抽帧间隔均匀）。\n\n" +
                        "如需手动设置帧率，请先关闭「自动帧率」开关。"
                )
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val editText = EditText(this)
        editText.background = getDrawable(R.drawable.bg_input_glass)
        val pad = (14 * resources.displayMetrics.density).toInt()
        editText.setPadding(pad, pad / 2, pad, pad / 2)
        editText.setText(spec.formatForDialog(currentValue))
        editText.setSelection(editText.text.length)
        editText.inputType = if (spec.isInteger) {
            android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        } else {
            android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        AlertDialog.Builder(this)
            .setTitle(spec.title)
            .setMessage(spec.rangeHint())
            .setView(editText)
            .setPositiveButton("确定") { _, _ ->
                val input = editText.text.toString().trim()
                if (input.isEmpty()) {
                    Toast.makeText(this, "请输入数值", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val parsed = spec.parseInputDetailed(input)
                if (parsed == null) {
                    Toast.makeText(this, "请输入有效的数值", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                // 越界/步长对齐明确提示已调整，不静默钳制
                spec.clampedNotice(parsed)?.let { notice ->
                    Toast.makeText(this, notice, Toast.LENGTH_LONG).show()
                }
                appConfig = spec.userWrite(appConfig, parsed.value)
                if (spec.key == "fps") {
                    val wasLoading = isLoadingSettings
                    isLoadingSettings = true
                    switchAutoFps.isChecked = appConfig.ffmpeg.autoFpsFromSource
                    isLoadingSettings = wasLoading
                    refreshFpsEnabled()
                }
                binder.refresh(spec)
                updatePresetHighlight()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 开源许可展示：列明随应用分发的第三方组件、版本、许可与源码获取方式。 */
    private fun showOpenSourceLicenses() {
        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val textView = TextView(this).apply {
            text = OPEN_SOURCE_LICENSES_TEXT
            textSize = 13f
            setPadding(padding, padding, padding, padding)
            setTextIsSelectable(true)
            // 源码/许可 URL 可点（阶段6，此前只有 selectable 不可点）
            Linkify.addLinks(this, Linkify.WEB_URLS)
            movementMethod = LinkMovementMethod.getInstance()
        }
        val scrollView = ScrollView(this).apply { addView(textView) }
        AlertDialog.Builder(this)
            .setTitle(R.string.licenses_title)
            .setView(scrollView)
            .setPositiveButton("关闭", null)
            .show()
    }

    companion object {
        private const val STATE_CONFIG_PREFIX = "state_config_"
        private const val STATE_EXPORT_SWITCH = "state_export_switch"
        private const val STATE_EXPORT_URI = "state_export_uri"
        private const val STATE_EXPORT_PATH_TEXT = "state_export_path_text"
        private const val STATE_PICKER_AWAITING = "state_picker_awaiting"
        private const val STATE_PICKER_PREVIOUS = "state_picker_previous"
        private const val STATE_BASELINE_PREFIX = "state_baseline_"

        // 版本号须与 app/build.gradle dependencies 及 README 第三方声明
        // 同步（阶段6 修正 Material 1.12.0→1.14.0；改依赖时三处一起改）
        private const val OPEN_SOURCE_LICENSES_TEXT = """小萌GIF 本体以 MIT License 发布。

FFmpeg 9.1（精简版，以独立可执行文件 libffmpeg.so 形式随应用分发）
许可：GPL-2.0-or-later（含 GPL 滤镜 eq/hqdn3d，未启用 nonfree 组件）
源码：https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz
构建脚本与 configure 参数：https://github.com/zly2391/xiaomeng-gif/tree/main/third_party/ffmpeg
FFmpeg is a trademark of Fabrice Bellard.

zimg 3.0.6（静态链入 FFmpeg，提供 zscale 滤镜）
许可：WTFPL
源码：https://github.com/sekrit-twc/zimg

Gifski 1.34.0（含 libimagequant，以独立可执行文件 libgifski.so 形式随应用分发）
许可：AGPL-3.0-or-later，许可全文：https://www.gnu.org/licenses/agpl-3.0.txt
对应源码：https://github.com/ImageOptim/gifski/releases/tag/1.34.0
声明见仓库 third_party/gifski/README.md。

libimagequant（随 Gifski 1.34.0 一同分发，未单独与应用代码链接）
许可：随 Gifski 以 AGPL-3.0-or-later 分发，许可全文同上
对应源码与声明同 Gifski，见仓库 third_party/gifski/README.md。

AndroidX / Jetpack、Media3 (ExoPlayer) 1.11.2、Material Components 1.14.0、Kotlin 标准库与协程
许可：Apache License 2.0
源码：https://github.com/androidx/media 、https://github.com/JetBrains/kotlin

各组件的完整许可文本与源码获取方式亦见仓库 README 的「开源许可」一节。"""
    }
}

/** 脏状态标题（纯函数）：有未保存修改时加星。 */
internal fun dirtyTitle(dirty: Boolean): String =
    if (dirty) "设置 *" else "设置"

/**
 * 导出校验失败文案（纯函数）：说明参数未存 + 明确出路
 * （重选本地目录或关闭自定义导出用默认路径），不死循环。
 */
internal fun exportSaveErrorMessage(
    exportEnabled: Boolean,
    hasPendingUri: Boolean,
    pendingPathEmpty: Boolean
): String = when {
    exportEnabled && !hasPendingUri && pendingPathEmpty ->
        "请选择导出目录（参数尚未保存）"
    exportEnabled ->
        "导出目录不可写或授权已失效，参数尚未保存。" +
            "请重新选择系统文件管理器中的本地目录，" +
            "或关闭「使用自定义导出路径」改用默认路径后再保存"
    else ->
        "默认导出目录不可写，参数尚未保存，请检查存储空间后重试"
}

/**
 * SAF 文档 id 转展示路径（纯函数，阶段6 G43c）：只按第一个冒号
 * 切分（split limit=2），路径段内含冒号不再被截断（旧 split(":")
 * 取 [1] 会丢掉后续段）；primary 卷拼外部存储根，其他卷按
 * /storage/<卷>/<路径> 展示，raw: 直接取真实路径。
 */
internal fun docIdToDisplayPath(docId: String, externalStorageRoot: String): String {
    if (docId.startsWith("raw:")) {
        return docId.substring(4)
    }
    val parts = docId.split(":", limit = 2)
    if (parts.size < 2) return ""
    val volume = parts[0]
    val path = parts[1]
    return when {
        volume == "primary" ->
            if (path.isEmpty()) externalStorageRoot
            else "$externalStorageRoot/$path"
        volume.isEmpty() -> ""
        else -> if (path.isEmpty()) "/storage/$volume" else "/storage/$volume/$path"
    }
}
