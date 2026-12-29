package com.example.gifconverter

import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.SettingsManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private lateinit var logger: Logger
    private lateinit var settingsManager: SettingsManager
    private lateinit var appConfig: AppConfig

    // FFmpeg 配置视图
    private lateinit var spinnerScaleAlgo: Spinner
    private lateinit var spinnerZscaleDither: Spinner
    private lateinit var spinnerAspectRatio: Spinner
    private lateinit var sliderFps: Slider
    private lateinit var sliderResolution: Slider
    private lateinit var sliderThreads: Slider
    private lateinit var switchDenoise: SwitchMaterial
    private lateinit var switchSharpen: SwitchMaterial
    private lateinit var switchDeband: SwitchMaterial
    private lateinit var switchColorAdjust: SwitchMaterial
    private lateinit var switchGradfun: SwitchMaterial
    private lateinit var switchUseOriginalResolution: SwitchMaterial

    // 回填设置期间为 true，避免监听器把已保存的值覆盖成默认值
    private var isLoadingSettings = true

    // 滤镜关闭前的参数缓存：关→开恢复关闭前参数而非重置为默认，
    // 保证滑杆显示 = 实际配置 = 保存落盘。随 onSaveInstanceState 一并保存。
    private var cachedDenoise: AppConfig.FFmpegConfig.DenoiseConfig? = null
    private var cachedSharpen: AppConfig.FFmpegConfig.SharpenConfig? = null
    private var cachedDeband: AppConfig.FFmpegConfig.DebandConfig? = null
    private var cachedColorAdjust: AppConfig.FFmpegConfig.ColorAdjustConfig? = null

    /**
     * 安全给 Slider 赋值：先按滑杆自身 valueFrom/valueTo/stepSize
     * 钳制对齐（AppConfig.alignToStep），越界或不对齐的值永不抛
     * IllegalArgumentException。appConfig 本已 sanitized()，此为第二道防御。
     */
    private fun Slider.setValueSafe(value: Float) {
        this.value = AppConfig.alignToStep(value, valueFrom, valueTo, stepSize)
    }

    // Gifski 配置视图
    private lateinit var sliderMotionQuality: Slider
    private lateinit var sliderRepeat: Slider
    private lateinit var switchFast: SwitchMaterial
    private lateinit var sliderQuality: Slider
    private lateinit var tvQualityValue: TextView
    private lateinit var sliderLossyQuality: Slider
    private lateinit var tvLossyQualityValue: TextView
    private lateinit var sliderSpeed: Slider
    private lateinit var tvSpeedValue: TextView

    // 按钮
    private lateinit var btnSave: MaterialButton
    private lateinit var btnReset: MaterialButton
    private lateinit var btnLicenses: MaterialButton

    // 参数预设
    private lateinit var btnPresetSmall: MaterialButton
    private lateinit var btnPresetStandard: MaterialButton
    private lateinit var btnPresetHigh: MaterialButton
    private lateinit var btnPresetUltimate: MaterialButton

    // 文本视图
    private lateinit var tvFpsValue: TextView
    private lateinit var tvResolutionValue: TextView
    private lateinit var tvThreadsValue: TextView
    private lateinit var tvMotionQualityValue: TextView
    private lateinit var tvRepeatValue: TextView

    // 降噪滤镜详细参数
    private lateinit var sliderDenoiseLumaNoise: Slider
    private lateinit var sliderDenoiseChromaNoise: Slider
    private lateinit var sliderDenoiseLumaThreshold: Slider
    private lateinit var sliderDenoiseChromaThreshold: Slider
    private lateinit var tvDenoiseLumaNoiseValue: TextView
    private lateinit var tvDenoiseChromaNoiseValue: TextView
    private lateinit var tvDenoiseLumaThresholdValue: TextView
    private lateinit var tvDenoiseChromaThresholdValue: TextView

    // 锐化滤镜详细参数
    private lateinit var sliderSharpenLumaSizeX: Slider
    private lateinit var sliderSharpenLumaSizeY: Slider
    private lateinit var sliderSharpenLumaAmount: Slider
    private lateinit var sliderSharpenChromaSizeX: Slider
    private lateinit var sliderSharpenChromaSizeY: Slider
    private lateinit var sliderSharpenChromaAmount: Slider
    private lateinit var tvSharpenLumaSizeXValue: TextView
    private lateinit var tvSharpenLumaSizeYValue: TextView
    private lateinit var tvSharpenLumaAmountValue: TextView
    private lateinit var tvSharpenChromaSizeXValue: TextView
    private lateinit var tvSharpenChromaSizeYValue: TextView
    private lateinit var tvSharpenChromaAmountValue: TextView

    // 去色带滤镜详细参数
    private lateinit var sliderDebandThreshold: Slider
    private lateinit var sliderDebandRange: Slider
    private lateinit var sliderDebandGrain: Slider
    private lateinit var tvDebandThresholdValue: TextView
    private lateinit var tvDebandRangeValue: TextView
    private lateinit var tvDebandGrainValue: TextView

    // 渐变修复详细参数
    private lateinit var sliderGradfunStrength: Slider
    private lateinit var sliderGradfunRadius: Slider
    private lateinit var tvGradfunStrengthValue: TextView
    private lateinit var tvGradfunRadiusValue: TextView

    // 调色滤镜详细参数
    private lateinit var sliderBrightness: Slider
    private lateinit var sliderContrast: Slider
    private lateinit var sliderSaturation: Slider
    private lateinit var sliderGamma: Slider
    private lateinit var sliderHue: Slider
    private lateinit var sliderGain: Slider
    private lateinit var tvBrightnessValue: TextView
    private lateinit var tvContrastValue: TextView
    private lateinit var tvSaturationValue: TextView
    private lateinit var tvGammaValue: TextView
    private lateinit var tvHueValue: TextView
    private lateinit var tvGainValue: TextView

    // 导出设置视图
    private lateinit var switchCustomExport: SwitchMaterial
    private lateinit var tvExportPath: TextView
    private lateinit var btnSelectExportPath: MaterialButton

    // 导出路径选择器
    private val folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            // 持久化授权，重启后仍可写入该目录（部分第三方 provider 不支持，失败也不影响本次使用）
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            // 真正写入走 SAF 树 URI；路径仅用于界面展示
            settingsManager.setExportTreeUri(uri)
            val displayPath = uriToPath(uri).ifEmpty { uri.toString() }
            settingsManager.setExportPath(displayPath)
            tvExportPath.text = displayPath
            logger.d("SettingsActivity", "导出目录已更新: $displayPath")
        } catch (e: Exception) {
            logger.e("SettingsActivity", "保存导出路径失败", e)
            Toast.makeText(this, "保存导出路径失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 将URI转换为实际文件路径
     */
    private fun uriToPath(uri: Uri): String {
        // 处理 document tree URI
        if (uri.scheme == "content") {
            val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
            if (docId != null) {
                // 处理 raw: 前缀
                if (docId.startsWith("raw:")) {
                    return docId.substring(4)
                }
                
                // 处理 primary: 前缀
                if (docId.startsWith("primary:")) {
                    val path = docId.substring(8) // 移除 "primary:" 前缀
                    return "${android.os.Environment.getExternalStorageDirectory().absolutePath}/$path"
                }
                
                // 处理其他 provider
                val split = docId.split(":")
                if (split.size >= 2) {
                    val type = split[0]
                    val path = split[1]
                    if (type == "primary") {
                        return "${android.os.Environment.getExternalStorageDirectory().absolutePath}/$path"
                    }
                }
            }
        }
        
        // 如果是 file:// URI，直接获取路径
        if (uri.scheme == "file") {
            return uri.path ?: ""
        }
        
        // 默认返回空字符串
        return ""
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        logger = Logger.getInstance(this)
        logger.d("SettingsActivity", "onCreate started")
        try {
            setContentView(R.layout.activity_settings)
            findViewById<View>(R.id.bottom_bar).applyBottomSystemBarPadding()
            logger.d("SettingsActivity", "setContentView completed")

            initViews()
            logger.d("SettingsActivity", "initViews completed")

            settingsManager = SettingsManager(this)
            logger.d("SettingsActivity", "SettingsManager initialized")

            // 旋转/进程重建时优先恢复未保存的修改，而非 prefs 里的旧值
            appConfig = restoreConfigFromState(savedInstanceState)
                ?: settingsManager.getAppConfig()
            appConfig = appConfig.sanitized()
            logger.d("SettingsActivity", "appConfig: $appConfig")

            setupSpinners()
            logger.d("SettingsActivity", "setupSpinners completed")

            setupSliders()
            logger.d("SettingsActivity", "setupSliders completed")

            setupSwitches()
            logger.d("SettingsActivity", "setupSwitches completed")

            setupButtons()
            logger.d("SettingsActivity", "setupButtons completed")

            setupNumberClickListeners()
            logger.d("SettingsActivity", "setupNumberClickListeners completed")

            loadSettings()
            restoreExportSwitchFromState(savedInstanceState)
            logger.d("SettingsActivity", "loadSettings completed")

            logger.d("SettingsActivity", "onCreate completed successfully")
        } catch (e: Exception) {
            logger.e("SettingsActivity", "onCreate failed", e)
            // 不静默 finish：明确提示失败原因（钳制对齐后本不应再发生，留兜底）
            Toast.makeText(
                applicationContext,
                "设置页打开失败: ${e.message ?: e.javaClass.simpleName}",
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }

    /**
     * 保存未落盘的修改：appConfig 全部字段（encodeState 键值表）、
     * 四个滤镜的关闭前参数缓存、导出路径开关与展示文本。
     * 保存前先把滑杆当前位置同步进 appConfig（拖动中旋转也不丢）。
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::appConfig.isInitialized) return
        syncSlidersToConfig()
        for ((key, value) in AppConfig.encodeState(appConfig)) {
            outState.putString(STATE_CONFIG_PREFIX + key, value)
        }
        // 滤镜缓存借 encodeState 编码（只含该滤镜的临时配置），恢复时取回对应字段
        cachedDenoise?.let { cache ->
            val encoded = AppConfig.encodeState(
                AppConfig(
                    ffmpeg = AppConfig.FFmpegConfig(
                        filters = AppConfig.FFmpegConfig.FilterConfig(denoise = cache)
                    )
                )
            )
            for ((key, value) in encoded) outState.putString(STATE_CACHE_DENOISE_PREFIX + key, value)
        }
        cachedSharpen?.let { cache ->
            val encoded = AppConfig.encodeState(
                AppConfig(
                    ffmpeg = AppConfig.FFmpegConfig(
                        filters = AppConfig.FFmpegConfig.FilterConfig(sharpen = cache)
                    )
                )
            )
            for ((key, value) in encoded) outState.putString(STATE_CACHE_SHARPEN_PREFIX + key, value)
        }
        cachedDeband?.let { cache ->
            val encoded = AppConfig.encodeState(
                AppConfig(
                    ffmpeg = AppConfig.FFmpegConfig(
                        filters = AppConfig.FFmpegConfig.FilterConfig(deband = cache)
                    )
                )
            )
            for ((key, value) in encoded) outState.putString(STATE_CACHE_DEBAND_PREFIX + key, value)
        }
        cachedColorAdjust?.let { cache ->
            val encoded = AppConfig.encodeState(
                AppConfig(
                    ffmpeg = AppConfig.FFmpegConfig(
                        filters = AppConfig.FFmpegConfig.FilterConfig(colorAdjust = cache)
                    )
                )
            )
            for ((key, value) in encoded) {
                outState.putString(STATE_CACHE_COLOR_PREFIX + key, value)
            }
        }
        if (::switchCustomExport.isInitialized) {
            outState.putBoolean(STATE_EXPORT_SWITCH, switchCustomExport.isChecked)
            outState.putString(STATE_EXPORT_PATH_TEXT, tvExportPath.text?.toString())
        }
    }

    /** 从 savedInstanceState 恢复未保存修改与滤镜缓存；无保存状态返回 null。 */
    private fun restoreConfigFromState(savedInstanceState: Bundle?): AppConfig? {
        if (savedInstanceState == null) return null
        fun decodeWithPrefix(prefix: String): AppConfig? {
            val map = mutableMapOf<String, String>()
            for (key in savedInstanceState.keySet()) {
                if (key.startsWith(prefix)) {
                    savedInstanceState.getString(key)?.let { map[key.removePrefix(prefix)] = it }
                }
            }
            return if (map.isEmpty()) null else AppConfig.decodeState(map)
        }
        cachedDenoise = decodeWithPrefix(STATE_CACHE_DENOISE_PREFIX)?.ffmpeg?.filters?.denoise
        cachedSharpen = decodeWithPrefix(STATE_CACHE_SHARPEN_PREFIX)?.ffmpeg?.filters?.sharpen
        cachedDeband = decodeWithPrefix(STATE_CACHE_DEBAND_PREFIX)?.ffmpeg?.filters?.deband
        cachedColorAdjust =
            decodeWithPrefix(STATE_CACHE_COLOR_PREFIX)?.ffmpeg?.filters?.colorAdjust
        return decodeWithPrefix(STATE_CONFIG_PREFIX)
    }

    /**
     * 恢复导出路径开关的未保存状态（loadSettings 按已落盘路径回填后覆盖）：
     * 如刚开启开关但尚未选目录就旋转，开关与提示文本保持原样。
     * 不触发监听器副作用（不拉起选择器、不清除已授权目录）。
     */
    private fun restoreExportSwitchFromState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null ||
            !savedInstanceState.containsKey(STATE_EXPORT_SWITCH)
        ) {
            return
        }
        isLoadingSettings = true
        switchCustomExport.isChecked = savedInstanceState.getBoolean(STATE_EXPORT_SWITCH)
        btnSelectExportPath.isEnabled = switchCustomExport.isChecked
        savedInstanceState.getString(STATE_EXPORT_PATH_TEXT)?.let { tvExportPath.text = it }
        isLoadingSettings = false
    }

    /**
     * 把全部滑杆当前位置同步进 appConfig（滑杆平时只在松手时写回，
     * 保存/旋转前补一次，拖动中途的值也不丢）。
     * 帧率仅在与配置不同时写回并退出自动帧率，避免误清极致画质预设；
     * 关闭的滤镜不写回配置（保持 null），其滑杆显示值同步进缓存。
     */
    private fun syncSlidersToConfig() {
        if (!::sliderFps.isInitialized) return
        val filters = appConfig.ffmpeg.filters
        val denoiseFromSliders = AppConfig.FFmpegConfig.DenoiseConfig(
            lumaNoise = sliderDenoiseLumaNoise.value,
            chromaNoise = sliderDenoiseChromaNoise.value,
            lumaThreshold = sliderDenoiseLumaThreshold.value,
            chromaThreshold = sliderDenoiseChromaThreshold.value
        )
        val sharpenFromSliders = AppConfig.FFmpegConfig.SharpenConfig(
            lumaSizeX = sliderSharpenLumaSizeX.value.toInt(),
            lumaSizeY = sliderSharpenLumaSizeY.value.toInt(),
            lumaAmount = sliderSharpenLumaAmount.value,
            chromaSizeX = sliderSharpenChromaSizeX.value.toInt(),
            chromaSizeY = sliderSharpenChromaSizeY.value.toInt(),
            chromaAmount = sliderSharpenChromaAmount.value
        )
        val debandFromSliders = AppConfig.FFmpegConfig.DebandConfig(
            threshold = sliderDebandThreshold.value,
            range = sliderDebandRange.value.toInt(),
            grain = sliderDebandGrain.value.toInt()
        )
        val colorFromSliders = AppConfig.FFmpegConfig.ColorAdjustConfig(
            brightness = sliderBrightness.value,
            contrast = sliderContrast.value,
            saturation = sliderSaturation.value,
            gamma = sliderGamma.value,
            hue = sliderHue.value,
            gain = sliderGain.value
        )
        if (filters.denoise == null) cachedDenoise = denoiseFromSliders
        if (filters.sharpen == null) cachedSharpen = sharpenFromSliders
        if (filters.deband == null) cachedDeband = debandFromSliders
        if (filters.colorAdjust == null) cachedColorAdjust = colorFromSliders
        val fpsFromSlider = sliderFps.value.toInt()
        appConfig = appConfig.copy(
            ffmpeg = appConfig.ffmpeg.copy(
                fps = fpsFromSlider,
                autoFpsFromSource = appConfig.ffmpeg.autoFpsFromSource &&
                    fpsFromSlider == appConfig.ffmpeg.fps,
                resolution = sliderResolution.value.toInt(),
                threads = sliderThreads.value.toInt(),
                filters = filters.copy(
                    denoise = if (filters.denoise != null) denoiseFromSliders else null,
                    sharpen = if (filters.sharpen != null) sharpenFromSliders else null,
                    deband = if (filters.deband != null) debandFromSliders else null,
                    colorAdjust = if (filters.colorAdjust != null) colorFromSliders else null,
                    gradfunStrength = sliderGradfunStrength.value,
                    gradfunRadius = sliderGradfunRadius.value.toInt()
                )
            ),
            gifski = appConfig.gifski.copy(
                quality = sliderQuality.value.toInt(),
                motionQuality = sliderMotionQuality.value.toInt(),
                repeat = sliderRepeat.value.toInt(),
                lossyQuality = sliderLossyQuality.value.toInt(),
                speed = sliderSpeed.value
            )
        ).sanitized()
    }

    private fun initViews() {
        // FFmpeg 配置视图
        spinnerScaleAlgo = findViewById(R.id.spinner_scale_algo)
        spinnerZscaleDither = findViewById(R.id.spinner_zscale_dither)
        spinnerAspectRatio = findViewById(R.id.spinner_aspect_ratio)
        sliderFps = findViewById(R.id.slider_fps)
        sliderResolution = findViewById(R.id.slider_resolution)
        sliderThreads = findViewById(R.id.slider_threads)
        switchDenoise = findViewById(R.id.switch_denoise)
        switchSharpen = findViewById(R.id.switch_sharpen)
        switchDeband = findViewById(R.id.switch_deband)
        switchColorAdjust = findViewById(R.id.switch_color_adjust)
        switchGradfun = findViewById(R.id.switch_gradfun)
        switchUseOriginalResolution = findViewById(R.id.switch_use_original_resolution)

        // Gifski 配置视图
        sliderMotionQuality = findViewById(R.id.slider_motion_quality)
        sliderRepeat = findViewById(R.id.slider_repeat)
        switchFast = findViewById(R.id.switch_fast)
        sliderQuality = findViewById(R.id.slider_gifski_quality)
        tvQualityValue = findViewById(R.id.tv_gifski_quality_value)
        sliderLossyQuality = findViewById(R.id.slider_lossy)
        tvLossyQualityValue = findViewById(R.id.tv_lossy_value)
        sliderSpeed = findViewById(R.id.slider_speed)
        tvSpeedValue = findViewById(R.id.tv_speed_value)

        // 按钮
        btnSave = findViewById(R.id.btn_save)
        btnReset = findViewById(R.id.btn_reset)
        btnLicenses = findViewById(R.id.btn_licenses)

        // 参数预设
        btnPresetSmall = findViewById(R.id.btn_preset_small)
        btnPresetStandard = findViewById(R.id.btn_preset_standard)
        btnPresetHigh = findViewById(R.id.btn_preset_high)
        btnPresetUltimate = findViewById(R.id.btn_preset_ultimate)

        // 文本视图
        tvFpsValue = findViewById(R.id.tv_fps_value)
        tvResolutionValue = findViewById(R.id.tv_resolution_value)
        tvThreadsValue = findViewById(R.id.tv_threads_value)
        tvMotionQualityValue = findViewById(R.id.tv_motion_quality_value)
        tvRepeatValue = findViewById(R.id.tv_repeat_value)

        // 降噪滤镜详细参数
        sliderDenoiseLumaNoise = findViewById(R.id.slider_denoise_luma_noise)
        sliderDenoiseChromaNoise = findViewById(R.id.slider_denoise_chroma_noise)
        sliderDenoiseLumaThreshold = findViewById(R.id.slider_denoise_luma_threshold)
        sliderDenoiseChromaThreshold = findViewById(R.id.slider_denoise_chroma_threshold)
        tvDenoiseLumaNoiseValue = findViewById(R.id.tv_denoise_luma_noise_value)
        tvDenoiseChromaNoiseValue = findViewById(R.id.tv_denoise_chroma_noise_value)
        tvDenoiseLumaThresholdValue = findViewById(R.id.tv_denoise_luma_threshold_value)
        tvDenoiseChromaThresholdValue = findViewById(R.id.tv_denoise_chroma_threshold_value)

        // 锐化滤镜详细参数
        sliderSharpenLumaSizeX = findViewById(R.id.slider_sharpen_luma_size_x)
        sliderSharpenLumaSizeY = findViewById(R.id.slider_sharpen_luma_size_y)
        sliderSharpenLumaAmount = findViewById(R.id.slider_sharpen_luma_amount)
        sliderSharpenChromaSizeX = findViewById(R.id.slider_sharpen_chroma_size_x)
        sliderSharpenChromaSizeY = findViewById(R.id.slider_sharpen_chroma_size_y)
        sliderSharpenChromaAmount = findViewById(R.id.slider_sharpen_chroma_amount)
        tvSharpenLumaSizeXValue = findViewById(R.id.tv_sharpen_luma_size_x_value)
        tvSharpenLumaSizeYValue = findViewById(R.id.tv_sharpen_luma_size_y_value)
        tvSharpenLumaAmountValue = findViewById(R.id.tv_sharpen_luma_amount_value)
        tvSharpenChromaSizeXValue = findViewById(R.id.tv_sharpen_chroma_size_x_value)
        tvSharpenChromaSizeYValue = findViewById(R.id.tv_sharpen_chroma_size_y_value)
        tvSharpenChromaAmountValue = findViewById(R.id.tv_sharpen_chroma_amount_value)

        // 去色带滤镜详细参数
        sliderDebandThreshold = findViewById(R.id.slider_deband_threshold)
        sliderDebandRange = findViewById(R.id.slider_deband_range)
        sliderDebandGrain = findViewById(R.id.slider_deband_grain)
        tvDebandThresholdValue = findViewById(R.id.tv_deband_threshold_value)
        tvDebandRangeValue = findViewById(R.id.tv_deband_range_value)
        tvDebandGrainValue = findViewById(R.id.tv_deband_grain_value)

        // 渐变修复详细参数
        sliderGradfunStrength = findViewById(R.id.slider_gradfun_strength)
        sliderGradfunRadius = findViewById(R.id.slider_gradfun_radius)
        tvGradfunStrengthValue = findViewById(R.id.tv_gradfun_strength_value)
        tvGradfunRadiusValue = findViewById(R.id.tv_gradfun_radius_value)

        // 调色滤镜详细参数
        sliderBrightness = findViewById(R.id.slider_brightness)
        sliderContrast = findViewById(R.id.slider_contrast)
        sliderSaturation = findViewById(R.id.slider_saturation)
        sliderGamma = findViewById(R.id.slider_gamma)
        sliderHue = findViewById(R.id.slider_hue)
        sliderGain = findViewById(R.id.slider_gain)
        tvBrightnessValue = findViewById(R.id.tv_brightness_value)
        tvContrastValue = findViewById(R.id.tv_contrast_value)
        tvSaturationValue = findViewById(R.id.tv_saturation_value)
        tvGammaValue = findViewById(R.id.tv_gamma_value)
        tvHueValue = findViewById(R.id.tv_hue_value)
        tvGainValue = findViewById(R.id.tv_gain_value)

        // 导出设置视图
        switchCustomExport = findViewById(R.id.switch_custom_export)
        tvExportPath = findViewById(R.id.tv_export_path)
        btnSelectExportPath = findViewById(R.id.btn_select_export_path)

        // 设置Toolbar
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "设置"
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupSpinners() {
        // 缩放算法
        try {
            val adapter = ArrayAdapter.createFromResource(
                this,
                R.array.scale_algorithms,
                android.R.layout.simple_spinner_item
            )
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinnerScaleAlgo.adapter = adapter
            logger.d("SettingsActivity", "Spinner adapter set successfully")
        } catch (e: Exception) {
            logger.e("SettingsActivity", "Error setting spinner adapter", e)
        }

        spinnerScaleAlgo.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (isLoadingSettings) return
                logger.d("SettingsActivity", "Spinner item selected: $position")
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        // 顺序与 arrays.xml scale_algorithms / 枚举声明一致（15 档）
                        scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.values()
                            .getOrElse(position) {
                                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36
                            }
                    )
                )
                logger.d("SettingsActivity", "Scale algorithm set to: ${appConfig.ffmpeg.scaleAlgorithm}")
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        // zscale 抖动（仅 zscale 算法档生效）
        try {
            val ditherAdapter = ArrayAdapter.createFromResource(
                this,
                R.array.zscale_dither,
                android.R.layout.simple_spinner_item
            )
            ditherAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinnerZscaleDither.adapter = ditherAdapter
        } catch (e: Exception) {
            logger.e("SettingsActivity", "Error setting zscale dither spinner adapter", e)
        }

        spinnerZscaleDither.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (isLoadingSettings) return
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        // 顺序与 arrays.xml zscale_dither / 枚举声明一致（4 档）
                        zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.values()
                            .getOrElse(position) { AppConfig.FFmpegConfig.ZscaleDither.NONE }
                    )
                )
                logger.d("SettingsActivity", "Zscale dither set to: ${appConfig.ffmpeg.zscaleDither}")
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        // 宽高比
        try {
            val aspectRatioAdapter = ArrayAdapter.createFromResource(
                this,
                R.array.aspect_ratios,
                android.R.layout.simple_spinner_item
            )
            aspectRatioAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinnerAspectRatio.adapter = aspectRatioAdapter
        } catch (e: Exception) {
            logger.e("SettingsActivity", "Error setting aspect ratio spinner adapter", e)
        }

        spinnerAspectRatio.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (isLoadingSettings) return
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        aspectRatio = when (position) {
                            0 -> AppConfig.FFmpegConfig.AspectRatio.AUTO
                            1 -> AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9
                            2 -> AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3
                            3 -> AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1
                            4 -> AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16
                            5 -> AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4
                            else -> AppConfig.FFmpegConfig.AspectRatio.AUTO
                        }
                    )
                )
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
    }

    private fun setupSliders() {
        // FPS
        sliderFps.addOnChangeListener { _, value, _ ->
            tvFpsValue.text = "${value.toInt()}"
        }
        sliderFps.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                // 手动拖动帧率即退出极致画质的自动帧率
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        fps = slider.value.toInt(),
                        autoFpsFromSource = false
                    )
                )
            }
        })

        // 分辨率
        sliderResolution.addOnChangeListener { _, value, _ ->
            tvResolutionValue.text = "${value.toInt()}"
        }
        sliderResolution.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(resolution = slider.value.toInt())
                )
            }
        })

        // 原视频分辨率：开启后输出宽度按源视频（裁剪后）计算，最大输出宽度滑块失效；
        // 未开启时滑块值是上限，实际输出不超过裁剪后源宽（小源不放大）
        switchUseOriginalResolution.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(useOriginalResolution = isChecked)
            )
            sliderResolution.isEnabled = !isChecked
            tvResolutionValue.alpha = if (isChecked) 0.5f else 1f
        }

        // 线程数
        sliderThreads.addOnChangeListener { _, value, _ ->
            tvThreadsValue.text = "${value.toInt()}"
        }
        sliderThreads.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(threads = slider.value.toInt())
                )
            }
        })

        // Gifski 质量
        sliderQuality.addOnChangeListener { _, value, _ ->
            tvQualityValue.text = "${value.toInt()}"
        }
        sliderQuality.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    gifski = appConfig.gifski.copy(quality = slider.value.toInt())
                )
            }
        })

        // 运动质量
        sliderMotionQuality.addOnChangeListener { _, value, _ ->
            tvMotionQualityValue.text = "${value.toInt()}"
        }
        sliderMotionQuality.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    gifski = appConfig.gifski.copy(motionQuality = slider.value.toInt())
                )
            }
        })

        // 重复次数
        sliderRepeat.addOnChangeListener { _, value, _ ->
            val repeat = value.toInt()
            tvRepeatValue.text = if (repeat == 0) "无限" else "$repeat"
        }
        sliderRepeat.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    gifski = appConfig.gifski.copy(repeat = slider.value.toInt())
                )
            }
        })

        // 有损压缩质量
        sliderLossyQuality.addOnChangeListener { _, value, _ ->
            tvLossyQualityValue.text = "${value.toInt()}"
        }
        sliderLossyQuality.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    gifski = appConfig.gifski.copy(lossyQuality = slider.value.toInt())
                )
            }
        })

        // 播放速度
        sliderSpeed.addOnChangeListener { _, value, _ ->
            tvSpeedValue.text = String.format("%.1fx", value)
        }
        sliderSpeed.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    gifski = appConfig.gifski.copy(speed = slider.value)
                )
            }
        })

        // ========== 降噪滤镜详细参数 ==========
        sliderDenoiseLumaNoise.addOnChangeListener { _, value, _ ->
            tvDenoiseLumaNoiseValue.text = String.format("%.1f", value)
        }
        sliderDenoiseLumaNoise.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(lumaNoise = slider.value)
                        )
                    )
                )
            }
        })

        sliderDenoiseChromaNoise.addOnChangeListener { _, value, _ ->
            tvDenoiseChromaNoiseValue.text = String.format("%.1f", value)
        }
        sliderDenoiseChromaNoise.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(chromaNoise = slider.value)
                        )
                    )
                )
            }
        })

        sliderDenoiseLumaThreshold.addOnChangeListener { _, value, _ ->
            tvDenoiseLumaThresholdValue.text = String.format("%.1f", value)
        }
        sliderDenoiseLumaThreshold.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(lumaThreshold = slider.value)
                        )
                    )
                )
            }
        })

        sliderDenoiseChromaThreshold.addOnChangeListener { _, value, _ ->
            tvDenoiseChromaThresholdValue.text = String.format("%.1f", value)
        }
        sliderDenoiseChromaThreshold.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(chromaThreshold = slider.value)
                        )
                    )
                )
            }
        })

        // ========== 锐化滤镜详细参数 ==========
        sliderSharpenLumaSizeX.addOnChangeListener { _, value, _ ->
            tvSharpenLumaSizeXValue.text = "${value.toInt()}"
        }
        sliderSharpenLumaSizeX.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(lumaSizeX = slider.value.toInt())
                        )
                    )
                )
            }
        })

        sliderSharpenLumaSizeY.addOnChangeListener { _, value, _ ->
            tvSharpenLumaSizeYValue.text = "${value.toInt()}"
        }
        sliderSharpenLumaSizeY.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(lumaSizeY = slider.value.toInt())
                        )
                    )
                )
            }
        })

        sliderSharpenLumaAmount.addOnChangeListener { _, value, _ ->
            tvSharpenLumaAmountValue.text = String.format("%.1f", value)
        }
        sliderSharpenLumaAmount.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(lumaAmount = slider.value)
                        )
                    )
                )
            }
        })

        sliderSharpenChromaSizeX.addOnChangeListener { _, value, _ ->
            tvSharpenChromaSizeXValue.text = "${value.toInt()}"
        }
        sliderSharpenChromaSizeX.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(chromaSizeX = slider.value.toInt())
                        )
                    )
                )
            }
        })

        sliderSharpenChromaSizeY.addOnChangeListener { _, value, _ ->
            tvSharpenChromaSizeYValue.text = "${value.toInt()}"
        }
        sliderSharpenChromaSizeY.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(chromaSizeY = slider.value.toInt())
                        )
                    )
                )
            }
        })

        sliderSharpenChromaAmount.addOnChangeListener { _, value, _ ->
            tvSharpenChromaAmountValue.text = String.format("%.1f", value)
        }
        sliderSharpenChromaAmount.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(chromaAmount = slider.value)
                        )
                    )
                )
            }
        })

        // ========== 去色带滤镜详细参数 ==========
        sliderDebandThreshold.addOnChangeListener { _, value, _ ->
            tvDebandThresholdValue.text = String.format("%.1f", value)
        }
        sliderDebandThreshold.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDeband = appConfig.ffmpeg.filters.deband ?: AppConfig.FFmpegConfig.DebandConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            deband = currentDeband.copy(threshold = slider.value)
                        )
                    )
                )
            }
        })

        sliderDebandRange.addOnChangeListener { _, value, _ ->
            tvDebandRangeValue.text = "${value.toInt()}"
        }
        sliderDebandRange.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDeband = appConfig.ffmpeg.filters.deband ?: AppConfig.FFmpegConfig.DebandConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            deband = currentDeband.copy(range = slider.value.toInt())
                        )
                    )
                )
            }
        })

        sliderDebandGrain.addOnChangeListener { _, value, _ ->
            tvDebandGrainValue.text = "${value.toInt()}"
        }
        sliderDebandGrain.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentDeband = appConfig.ffmpeg.filters.deband ?: AppConfig.FFmpegConfig.DebandConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            deband = currentDeband.copy(grain = slider.value.toInt())
                        )
                    )
                )
            }
        })

        // ========== 渐变修复详细参数 ==========
        sliderGradfunStrength.addOnChangeListener { _, value, _ ->
            tvGradfunStrengthValue.text = String.format("%.1f", value)
        }
        sliderGradfunStrength.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            gradfunStrength = slider.value
                        )
                    )
                )
            }
        })

        sliderGradfunRadius.addOnChangeListener { _, value, _ ->
            tvGradfunRadiusValue.text = "${value.toInt()}"
        }
        sliderGradfunRadius.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            gradfunRadius = slider.value.toInt()
                        )
                    )
                )
            }
        })

        // ========== 调色滤镜详细参数 ==========
        sliderBrightness.addOnChangeListener { _, value, _ ->
            tvBrightnessValue.text = String.format("%.2f", value)
        }
        sliderBrightness.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(brightness = slider.value)
                        )
                    )
                )
            }
        })

        sliderContrast.addOnChangeListener { _, value, _ ->
            tvContrastValue.text = String.format("%.2f", value)
        }
        sliderContrast.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(contrast = slider.value)
                        )
                    )
                )
            }
        })

        sliderSaturation.addOnChangeListener { _, value, _ ->
            tvSaturationValue.text = String.format("%.2f", value)
        }
        sliderSaturation.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(saturation = slider.value)
                        )
                    )
                )
            }
        })

        sliderGamma.addOnChangeListener { _, value, _ ->
            tvGammaValue.text = String.format("%.2f", value)
        }
        sliderGamma.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(gamma = slider.value)
                        )
                    )
                )
            }
        })

        sliderHue.addOnChangeListener { _, value, _ ->
            tvHueValue.text = String.format("%.0f", value)
        }
        sliderHue.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(hue = slider.value)
                        )
                    )
                )
            }
        })

        sliderGain.addOnChangeListener { _, value, _ ->
            tvGainValue.text = String.format("%.2f", value)
        }
        sliderGain.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(gain = slider.value)
                        )
                    )
                )
            }
        })
    }

    // ---- 滤镜参数刷新：滑杆与数值文本与给定配置一致（显示=实际） ----

    private fun refreshDenoiseSliders(config: AppConfig.FFmpegConfig.DenoiseConfig) {
        sliderDenoiseLumaNoise.setValueSafe(config.lumaNoise)
        sliderDenoiseChromaNoise.setValueSafe(config.chromaNoise)
        sliderDenoiseLumaThreshold.setValueSafe(config.lumaThreshold)
        sliderDenoiseChromaThreshold.setValueSafe(config.chromaThreshold)
        tvDenoiseLumaNoiseValue.text = String.format("%.1f", sliderDenoiseLumaNoise.value)
        tvDenoiseChromaNoiseValue.text = String.format("%.1f", sliderDenoiseChromaNoise.value)
        tvDenoiseLumaThresholdValue.text = String.format("%.1f", sliderDenoiseLumaThreshold.value)
        tvDenoiseChromaThresholdValue.text =
            String.format("%.1f", sliderDenoiseChromaThreshold.value)
    }

    private fun refreshSharpenSliders(config: AppConfig.FFmpegConfig.SharpenConfig) {
        sliderSharpenLumaSizeX.setValueSafe(config.lumaSizeX.toFloat())
        sliderSharpenLumaSizeY.setValueSafe(config.lumaSizeY.toFloat())
        sliderSharpenLumaAmount.setValueSafe(config.lumaAmount)
        sliderSharpenChromaSizeX.setValueSafe(config.chromaSizeX.toFloat())
        sliderSharpenChromaSizeY.setValueSafe(config.chromaSizeY.toFloat())
        sliderSharpenChromaAmount.setValueSafe(config.chromaAmount)
        tvSharpenLumaSizeXValue.text = "${sliderSharpenLumaSizeX.value.toInt()}"
        tvSharpenLumaSizeYValue.text = "${sliderSharpenLumaSizeY.value.toInt()}"
        tvSharpenLumaAmountValue.text = String.format("%.1f", sliderSharpenLumaAmount.value)
        tvSharpenChromaSizeXValue.text = "${sliderSharpenChromaSizeX.value.toInt()}"
        tvSharpenChromaSizeYValue.text = "${sliderSharpenChromaSizeY.value.toInt()}"
        tvSharpenChromaAmountValue.text = String.format("%.1f", sliderSharpenChromaAmount.value)
    }

    private fun refreshDebandSliders(config: AppConfig.FFmpegConfig.DebandConfig) {
        sliderDebandThreshold.setValueSafe(config.threshold)
        sliderDebandRange.setValueSafe(config.range.toFloat())
        sliderDebandGrain.setValueSafe(config.grain.toFloat())
        tvDebandThresholdValue.text = String.format("%.1f", sliderDebandThreshold.value)
        tvDebandRangeValue.text = "${sliderDebandRange.value.toInt()}"
        tvDebandGrainValue.text = "${sliderDebandGrain.value.toInt()}"
    }

    private fun refreshColorAdjustSliders(config: AppConfig.FFmpegConfig.ColorAdjustConfig) {
        sliderBrightness.setValueSafe(config.brightness)
        sliderContrast.setValueSafe(config.contrast)
        sliderSaturation.setValueSafe(config.saturation)
        sliderGamma.setValueSafe(config.gamma)
        sliderHue.setValueSafe(config.hue)
        sliderGain.setValueSafe(config.gain)
        tvBrightnessValue.text = String.format("%.2f", sliderBrightness.value)
        tvContrastValue.text = String.format("%.2f", sliderContrast.value)
        tvSaturationValue.text = String.format("%.2f", sliderSaturation.value)
        tvGammaValue.text = String.format("%.2f", sliderGamma.value)
        tvHueValue.text = String.format("%.0f", sliderHue.value)
        tvGainValue.text = String.format("%.2f", sliderGain.value)
    }

    private fun refreshGradfunSliders() {
        // gradfun 参数始终存放在配置里（开关只切换启用标记、不重置参数），
        // 开关切换后按配置刷新显示，保证显示=实际=落盘
        sliderGradfunStrength.setValueSafe(appConfig.ffmpeg.filters.gradfunStrength)
        sliderGradfunRadius.setValueSafe(appConfig.ffmpeg.filters.gradfunRadius.toFloat())
        tvGradfunStrengthValue.text = String.format("%.1f", sliderGradfunStrength.value)
        tvGradfunRadiusValue.text = "${sliderGradfunRadius.value.toInt()}"
    }

    private fun setupSwitches() {
        // 降噪：关闭时缓存参数，开启时恢复缓存（无缓存才用默认）并刷新显示
        switchDenoise.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            if (isChecked) {
                val restored = cachedDenoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                cachedDenoise = restored
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(denoise = restored)
                    )
                )
                refreshDenoiseSliders(restored)
            } else {
                cachedDenoise = appConfig.ffmpeg.filters.denoise ?: cachedDenoise
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(denoise = null)
                    )
                )
            }
            sliderDenoiseLumaNoise.isEnabled = isChecked
            sliderDenoiseChromaNoise.isEnabled = isChecked
            sliderDenoiseLumaThreshold.isEnabled = isChecked
            sliderDenoiseChromaThreshold.isEnabled = isChecked
        }

        // 锐化
        switchSharpen.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            if (isChecked) {
                val restored = cachedSharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                cachedSharpen = restored
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(sharpen = restored)
                    )
                )
                refreshSharpenSliders(restored)
            } else {
                cachedSharpen = appConfig.ffmpeg.filters.sharpen ?: cachedSharpen
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(sharpen = null)
                    )
                )
            }
            sliderSharpenLumaSizeX.isEnabled = isChecked
            sliderSharpenLumaSizeY.isEnabled = isChecked
            sliderSharpenLumaAmount.isEnabled = isChecked
            sliderSharpenChromaSizeX.isEnabled = isChecked
            sliderSharpenChromaSizeY.isEnabled = isChecked
            sliderSharpenChromaAmount.isEnabled = isChecked
        }

        // 去色带
        switchDeband.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            if (isChecked) {
                val restored = cachedDeband ?: AppConfig.FFmpegConfig.DebandConfig()
                cachedDeband = restored
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(deband = restored)
                    )
                )
                refreshDebandSliders(restored)
            } else {
                cachedDeband = appConfig.ffmpeg.filters.deband ?: cachedDeband
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(deband = null)
                    )
                )
            }
            sliderDebandThreshold.isEnabled = isChecked
            sliderDebandRange.isEnabled = isChecked
            sliderDebandGrain.isEnabled = isChecked
        }

        // 色彩调整
        switchColorAdjust.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            if (isChecked) {
                val restored = cachedColorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                cachedColorAdjust = restored
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(colorAdjust = restored)
                    )
                )
                refreshColorAdjustSliders(restored)
            } else {
                cachedColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: cachedColorAdjust
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(colorAdjust = null)
                    )
                )
            }
            sliderBrightness.isEnabled = isChecked
            sliderContrast.isEnabled = isChecked
            sliderSaturation.isEnabled = isChecked
            sliderGamma.isEnabled = isChecked
            sliderHue.isEnabled = isChecked
            sliderGain.isEnabled = isChecked
        }

        // 快速模式
        switchFast.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(
                gifski = appConfig.gifski.copy(fastMode = isChecked)
            )
        }

        // 渐变修复 (gradfun)：参数不随开关重置，开启后按配置刷新显示
        switchGradfun.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            appConfig = appConfig.copy(
                ffmpeg = appConfig.ffmpeg.copy(
                    filters = appConfig.ffmpeg.filters.copy(
                        gradfun = isChecked
                    )
                )
            )
            refreshGradfunSliders()
            sliderGradfunStrength.isEnabled = isChecked
            sliderGradfunRadius.isEnabled = isChecked
        }

        // 自定义导出路径
        switchCustomExport.setOnCheckedChangeListener { _, isChecked ->
            if (isLoadingSettings) return@setOnCheckedChangeListener
            btnSelectExportPath.isEnabled = isChecked
            if (isChecked) {
                // 首次开启且尚未授权目录时，直接拉起系统目录选择器
                if (settingsManager.getExportTreeUri() == null) {
                    tvExportPath.text = "请选择导出目录"
                    folderPickerLauncher.launch(null)
                }
            } else {
                settingsManager.setExportTreeUri(null)
                settingsManager.setExportPath("")
                tvExportPath.text = "使用默认路径"
            }
        }
    }

    private fun setupButtons() {
        btnSave.setOnClickListener {
            saveSettings()
        }

        btnLicenses.setOnClickListener { showOpenSourceLicenses() }

        btnReset.setOnClickListener {
            resetSettings()
        }

        // 参数预设：一键套用常用组合，仍需点击保存生效
        btnPresetSmall.setOnClickListener {
            applyPreset(
                fps = 10,
                resolution = 240,
                quality = 70,
                motionQuality = 70,
                lossyQuality = 70,
                fastMode = true,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.NONE
            )
        }
        btnPresetStandard.setOnClickListener {
            applyPreset(
                fps = 15,
                resolution = 480,
                quality = 90,
                motionQuality = 100,
                lossyQuality = 100,
                fastMode = false,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE16,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.NONE
            )
        }
        btnPresetHigh.setOnClickListener {
            applyPreset(
                fps = 24,
                resolution = 720,
                quality = 100,
                motionQuality = 100,
                lossyQuality = 100,
                fastMode = false,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ORDERED
            )
        }
        // 极致画质：zscale spline36 + 640 宽 + Gifski 全满，
        // 帧率转换时按源整除选取（上限 24），fps=15 只是占位/回退
        btnPresetUltimate.setOnClickListener {
            applyPreset(
                fps = 15,
                resolution = 640,
                quality = 100,
                motionQuality = 100,
                lossyQuality = 100,
                fastMode = false,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION,
                autoFpsFromSource = true
            )
        }

        // 选择导出路径按钮
        btnSelectExportPath.setOnClickListener {
            folderPickerLauncher.launch(null)
        }
    }

    private fun applyPreset(
        fps: Int,
        resolution: Int,
        quality: Int,
        motionQuality: Int,
        lossyQuality: Int,
        fastMode: Boolean,
        scaleAlgorithm: AppConfig.FFmpegConfig.ScaleAlgorithm? = null,
        zscaleDither: AppConfig.FFmpegConfig.ZscaleDither? = null,
        autoFpsFromSource: Boolean = false
    ) {
        appConfig = appConfig.copy(
            ffmpeg = appConfig.ffmpeg.copy(
                fps = fps,
                resolution = resolution,
                scaleAlgorithm = scaleAlgorithm ?: appConfig.ffmpeg.scaleAlgorithm,
                zscaleDither = zscaleDither ?: appConfig.ffmpeg.zscaleDither,
                autoFpsFromSource = autoFpsFromSource
            ),
            gifski = appConfig.gifski.copy(
                quality = quality,
                motionQuality = motionQuality,
                lossyQuality = lossyQuality,
                fastMode = fastMode
            )
        )
        loadSettings()
        Toast.makeText(this, "已套用预设，请点击保存生效", Toast.LENGTH_SHORT).show()
    }

    private fun loadSettings() {
        isLoadingSettings = true
        // 先钳制对齐再回填：旧 prefs 越界值也不会让 Slider 赋值抛异常，
        // 且文本显示与实际配置一致；赋值再走 setValueSafe 第二道防御
        appConfig = appConfig.sanitized()
        // 缩放算法
        // 枚举 ordinal 与 arrays.xml 顺序一致
        spinnerScaleAlgo.setSelection(appConfig.ffmpeg.scaleAlgorithm.ordinal)

        // zscale 抖动
        spinnerZscaleDither.setSelection(appConfig.ffmpeg.zscaleDither.ordinal)

        // 宽高比
        val aspectRatioIndex = when (appConfig.ffmpeg.aspectRatio) {
            AppConfig.FFmpegConfig.AspectRatio.AUTO -> 0
            AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9 -> 1
            AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 -> 2
            AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 -> 3
            AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 -> 4
            AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 -> 5
        }
        spinnerAspectRatio.setSelection(aspectRatioIndex)

        // FPS（极致画质为自动帧率，滑杆值仅占位，转换时按源整除选取）
        sliderFps.setValueSafe(appConfig.ffmpeg.fps.toFloat())
        tvFpsValue.text = if (appConfig.ffmpeg.autoFpsFromSource) {
            "自动≤24"
        } else {
            "${sliderFps.value.toInt()}"
        }

        // 分辨率
        sliderResolution.setValueSafe(appConfig.ffmpeg.resolution.toFloat())
        tvResolutionValue.text = "${sliderResolution.value.toInt()}"
        switchUseOriginalResolution.isChecked = appConfig.ffmpeg.useOriginalResolution
        sliderResolution.isEnabled = !appConfig.ffmpeg.useOriginalResolution
        tvResolutionValue.alpha = if (appConfig.ffmpeg.useOriginalResolution) 0.5f else 1f

        // 线程数
        sliderThreads.setValueSafe(appConfig.ffmpeg.threads.toFloat())
        tvThreadsValue.text = "${sliderThreads.value.toInt()}"

        // 降噪：开启时显示配置并同步缓存；关闭时显示缓存（无缓存显示默认对象），
        // 与之后开启时恢复的参数一致。兜底一律用 data class 默认对象字段。
        switchDenoise.isChecked = appConfig.ffmpeg.filters.denoise != null
        appConfig.ffmpeg.filters.denoise?.let { cachedDenoise = it }
        refreshDenoiseSliders(
            appConfig.ffmpeg.filters.denoise
                ?: cachedDenoise
                ?: AppConfig.FFmpegConfig.DenoiseConfig()
        )
        sliderDenoiseLumaNoise.isEnabled = switchDenoise.isChecked
        sliderDenoiseChromaNoise.isEnabled = switchDenoise.isChecked
        sliderDenoiseLumaThreshold.isEnabled = switchDenoise.isChecked
        sliderDenoiseChromaThreshold.isEnabled = switchDenoise.isChecked

        // 锐化
        switchSharpen.isChecked = appConfig.ffmpeg.filters.sharpen != null
        appConfig.ffmpeg.filters.sharpen?.let { cachedSharpen = it }
        refreshSharpenSliders(
            appConfig.ffmpeg.filters.sharpen
                ?: cachedSharpen
                ?: AppConfig.FFmpegConfig.SharpenConfig()
        )
        sliderSharpenLumaSizeX.isEnabled = switchSharpen.isChecked
        sliderSharpenLumaSizeY.isEnabled = switchSharpen.isChecked
        sliderSharpenLumaAmount.isEnabled = switchSharpen.isChecked
        sliderSharpenChromaSizeX.isEnabled = switchSharpen.isChecked
        sliderSharpenChromaSizeY.isEnabled = switchSharpen.isChecked
        sliderSharpenChromaAmount.isEnabled = switchSharpen.isChecked

        // 去色带
        switchDeband.isChecked = appConfig.ffmpeg.filters.deband != null
        appConfig.ffmpeg.filters.deband?.let { cachedDeband = it }
        refreshDebandSliders(
            appConfig.ffmpeg.filters.deband
                ?: cachedDeband
                ?: AppConfig.FFmpegConfig.DebandConfig()
        )
        sliderDebandThreshold.isEnabled = switchDeband.isChecked
        sliderDebandRange.isEnabled = switchDeband.isChecked
        sliderDebandGrain.isEnabled = switchDeband.isChecked

        // 色彩调整
        switchColorAdjust.isChecked = appConfig.ffmpeg.filters.colorAdjust != null
        appConfig.ffmpeg.filters.colorAdjust?.let { cachedColorAdjust = it }
        refreshColorAdjustSliders(
            appConfig.ffmpeg.filters.colorAdjust
                ?: cachedColorAdjust
                ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
        )
        sliderBrightness.isEnabled = switchColorAdjust.isChecked
        sliderContrast.isEnabled = switchColorAdjust.isChecked
        sliderSaturation.isEnabled = switchColorAdjust.isChecked
        sliderGamma.isEnabled = switchColorAdjust.isChecked
        sliderHue.isEnabled = switchColorAdjust.isChecked
        sliderGain.isEnabled = switchColorAdjust.isChecked

        // 渐变修复
        switchGradfun.isChecked = appConfig.ffmpeg.filters.gradfun
        refreshGradfunSliders()
        sliderGradfunStrength.isEnabled = switchGradfun.isChecked
        sliderGradfunRadius.isEnabled = switchGradfun.isChecked

        // Gifski 质量
        sliderQuality.setValueSafe(appConfig.gifski.quality.toFloat())
        tvQualityValue.text = "${sliderQuality.value.toInt()}"

        // 运动质量
        sliderMotionQuality.setValueSafe(appConfig.gifski.motionQuality.toFloat())
        tvMotionQualityValue.text = "${sliderMotionQuality.value.toInt()}"

        // 重复次数
        sliderRepeat.setValueSafe(appConfig.gifski.repeat.toFloat())
        tvRepeatValue.text = if (sliderRepeat.value.toInt() == 0) {
            "无限"
        } else {
            "${sliderRepeat.value.toInt()}"
        }

        // 有损压缩质量
        sliderLossyQuality.setValueSafe(appConfig.gifski.lossyQuality.toFloat())
        tvLossyQualityValue.text = "${sliderLossyQuality.value.toInt()}"

        // 播放速度
        sliderSpeed.setValueSafe(appConfig.gifski.speed)
        tvSpeedValue.text = String.format("%.1fx", sliderSpeed.value)

        // 快速模式
        switchFast.isChecked = appConfig.gifski.fastMode

        // 导出设置
        val hasCustomPath = settingsManager.hasCustomExportPath()
        switchCustomExport.isChecked = hasCustomPath
        btnSelectExportPath.isEnabled = hasCustomPath

        val exportPath = settingsManager.getExportDisplayPath()
        tvExportPath.text = if (hasCustomPath) {
            exportPath.ifEmpty { "已选择自定义目录" }
        } else {
            "使用默认路径"
        }
        isLoadingSettings = false
    }

    private fun saveSettings() {
        try {
            // 先同步滑杆当前位置并钳制对齐，保证显示=实际=落盘
            syncSlidersToConfig()
            appConfig = appConfig.sanitized()
            val errors = appConfig.validate()
            if (errors.isNotEmpty()) {
                Toast.makeText(this, errors.joinToString("；"), Toast.LENGTH_LONG).show()
                return
            }
            settingsManager.saveAppConfig(appConfig)
            Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            finish()
        } catch (e: Exception) {
            Toast.makeText(this, "保存设置失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun resetSettings() {
        settingsManager.resetToDefaults()
        // 重置后旧的滤镜关闭前缓存一并清除，避免重置前参数再被恢复出来
        cachedDenoise = null
        cachedSharpen = null
        cachedDeband = null
        cachedColorAdjust = null
        appConfig = settingsManager.getAppConfig()
        loadSettings()
        Toast.makeText(this, "已重置为默认设置", Toast.LENGTH_SHORT).show()
    }

    private fun showNumberInputDialog(
        title: String,
        currentValue: Float,
        min: Float,
        max: Float,
        step: Float,
        format: String,
        isInteger: Boolean,
        onConfirm: (Float) -> Unit
    ) {
        val editText = EditText(this)
        editText.setText(String.format(format, currentValue))
        editText.inputType = if (isInteger) {
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        } else {
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(editText)
            .setPositiveButton("确定") { _, _ ->
                val input = editText.text.toString().trim()
                if (input.isEmpty()) {
                    Toast.makeText(this, "请输入数值", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                try {
                    val value = input.toFloat()
                    // 以 min（滑杆 valueFrom）为原点先对齐再钳制、越界向内对齐，
                    // 结果必在 [min,max] 且对齐，赋给 Slider 永不抛异常
                    // （旧版先钳制后按 0 原点取整：锐化尺寸 10→10 不对齐、
                    // 11→12 越界、lossy 步长不一致都会崩）
                    onConfirm(AppConfig.alignToStep(value, min, max, step))
                } catch (e: NumberFormatException) {
                    Toast.makeText(this, "请输入有效的数值", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setupNumberClickListeners() {
        tvFpsValue.setOnClickListener {
            showNumberInputDialog("输入帧率", sliderFps.value, 5f, 30f, 1f, "%.0f", true) { value ->
                sliderFps.setValueSafe(value)
                // 手动输入帧率同样退出极致画质的自动帧率
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        fps = sliderFps.value.toInt(),
                        autoFpsFromSource = false
                    )
                )
            }
        }

        tvResolutionValue.setOnClickListener {
            showNumberInputDialog("输入最大输出宽度", sliderResolution.value, 240f, 1080f, 40f, "%.0f", true) { value ->
                sliderResolution.setValueSafe(value)
                appConfig = appConfig.copy(ffmpeg = appConfig.ffmpeg.copy(resolution = value.toInt()))
            }
        }

        tvThreadsValue.setOnClickListener {
            showNumberInputDialog("输入线程数", sliderThreads.value, 1f, 8f, 1f, "%.0f", true) { value ->
                sliderThreads.setValueSafe(value)
                appConfig = appConfig.copy(ffmpeg = appConfig.ffmpeg.copy(threads = value.toInt()))
            }
        }

        tvQualityValue.setOnClickListener {
            showNumberInputDialog("输入质量", sliderQuality.value, 50f, 100f, 5f, "%.0f", true) { value ->
                sliderQuality.setValueSafe(value)
                appConfig = appConfig.copy(gifski = appConfig.gifski.copy(quality = value.toInt()))
            }
        }

        tvMotionQualityValue.setOnClickListener {
            showNumberInputDialog("输入运动质量", sliderMotionQuality.value, 50f, 100f, 5f, "%.0f", true) { value ->
                sliderMotionQuality.setValueSafe(value)
                appConfig = appConfig.copy(gifski = appConfig.gifski.copy(motionQuality = value.toInt()))
            }
        }

        tvRepeatValue.setOnClickListener {
            showNumberInputDialog("输入循环次数", sliderRepeat.value, 0f, 10f, 1f, "%.0f", true) { value ->
                sliderRepeat.setValueSafe(value)
                appConfig = appConfig.copy(gifski = appConfig.gifski.copy(repeat = value.toInt()))
            }
        }

        tvLossyQualityValue.setOnClickListener {
            showNumberInputDialog("输入有损压缩质量（越低体积越小）", sliderLossyQuality.value, 0f, 100f, 10f, "%.0f", true) { value ->
                sliderLossyQuality.setValueSafe(value)
                appConfig = appConfig.copy(gifski = appConfig.gifski.copy(lossyQuality = value.toInt()))
            }
        }

        // 降噪参数
        tvDenoiseLumaNoiseValue.setOnClickListener {
            if (!switchDenoise.isChecked) return@setOnClickListener
            showNumberInputDialog("亮度噪声减少量", sliderDenoiseLumaNoise.value, 0f, 1f, 0.1f, "%.1f", false) { value ->
                sliderDenoiseLumaNoise.setValueSafe(value)
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(lumaNoise = value)
                        )
                    )
                )
            }
        }

        tvDenoiseChromaNoiseValue.setOnClickListener {
            if (!switchDenoise.isChecked) return@setOnClickListener
            showNumberInputDialog("色度噪声减少量", sliderDenoiseChromaNoise.value, 0f, 1f, 0.1f, "%.1f", false) { value ->
                sliderDenoiseChromaNoise.setValueSafe(value)
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(chromaNoise = value)
                        )
                    )
                )
            }
        }

        tvDenoiseLumaThresholdValue.setOnClickListener {
            if (!switchDenoise.isChecked) return@setOnClickListener
            showNumberInputDialog("亮度阈值", sliderDenoiseLumaThreshold.value, 0f, 1f, 0.1f, "%.1f", false) { value ->
                sliderDenoiseLumaThreshold.setValueSafe(value)
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(lumaThreshold = value)
                        )
                    )
                )
            }
        }

        tvDenoiseChromaThresholdValue.setOnClickListener {
            if (!switchDenoise.isChecked) return@setOnClickListener
            showNumberInputDialog("色度阈值", sliderDenoiseChromaThreshold.value, 0f, 1f, 0.1f, "%.1f", false) { value ->
                sliderDenoiseChromaThreshold.setValueSafe(value)
                val currentDenoise = appConfig.ffmpeg.filters.denoise ?: AppConfig.FFmpegConfig.DenoiseConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            denoise = currentDenoise.copy(chromaThreshold = value)
                        )
                    )
                )
            }
        }

        // 锐化参数
        tvSharpenLumaSizeXValue.setOnClickListener {
            if (!switchSharpen.isChecked) return@setOnClickListener
            showNumberInputDialog("亮度矩阵大小X", sliderSharpenLumaSizeX.value, 3f, 11f, 2f, "%.0f", true) { value ->
                sliderSharpenLumaSizeX.setValueSafe(value)
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(lumaSizeX = value.toInt())
                        )
                    )
                )
            }
        }

        tvSharpenLumaSizeYValue.setOnClickListener {
            if (!switchSharpen.isChecked) return@setOnClickListener
            showNumberInputDialog("亮度矩阵大小Y", sliderSharpenLumaSizeY.value, 3f, 11f, 2f, "%.0f", true) { value ->
                sliderSharpenLumaSizeY.setValueSafe(value)
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(lumaSizeY = value.toInt())
                        )
                    )
                )
            }
        }

        tvSharpenLumaAmountValue.setOnClickListener {
            if (!switchSharpen.isChecked) return@setOnClickListener
            showNumberInputDialog("亮度锐化强度", sliderSharpenLumaAmount.value, 0f, 2f, 0.1f, "%.1f", false) { value ->
                sliderSharpenLumaAmount.setValueSafe(value)
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(lumaAmount = value)
                        )
                    )
                )
            }
        }

        tvSharpenChromaSizeXValue.setOnClickListener {
            if (!switchSharpen.isChecked) return@setOnClickListener
            showNumberInputDialog("色度矩阵大小X", sliderSharpenChromaSizeX.value, 3f, 11f, 2f, "%.0f", true) { value ->
                sliderSharpenChromaSizeX.setValueSafe(value)
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(chromaSizeX = value.toInt())
                        )
                    )
                )
            }
        }

        tvSharpenChromaSizeYValue.setOnClickListener {
            if (!switchSharpen.isChecked) return@setOnClickListener
            showNumberInputDialog("色度矩阵大小Y", sliderSharpenChromaSizeY.value, 3f, 11f, 2f, "%.0f", true) { value ->
                sliderSharpenChromaSizeY.setValueSafe(value)
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(chromaSizeY = value.toInt())
                        )
                    )
                )
            }
        }

        tvSharpenChromaAmountValue.setOnClickListener {
            if (!switchSharpen.isChecked) return@setOnClickListener
            showNumberInputDialog("色度锐化强度", sliderSharpenChromaAmount.value, 0f, 2f, 0.1f, "%.1f", false) { value ->
                sliderSharpenChromaAmount.setValueSafe(value)
                val currentSharpen = appConfig.ffmpeg.filters.sharpen ?: AppConfig.FFmpegConfig.SharpenConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            sharpen = currentSharpen.copy(chromaAmount = value)
                        )
                    )
                )
            }
        }

        // 去色带参数
        tvDebandThresholdValue.setOnClickListener {
            if (!switchDeband.isChecked) return@setOnClickListener
            showNumberInputDialog("阈值", sliderDebandThreshold.value, 0f, 1f, 0.1f, "%.1f", false) { value ->
                sliderDebandThreshold.setValueSafe(value)
                val currentDeband = appConfig.ffmpeg.filters.deband ?: AppConfig.FFmpegConfig.DebandConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            deband = currentDeband.copy(threshold = value)
                        )
                    )
                )
            }
        }

        tvDebandRangeValue.setOnClickListener {
            if (!switchDeband.isChecked) return@setOnClickListener
            showNumberInputDialog("范围", sliderDebandRange.value, 1f, 20f, 1f, "%.0f", true) { value ->
                sliderDebandRange.setValueSafe(value)
                val currentDeband = appConfig.ffmpeg.filters.deband ?: AppConfig.FFmpegConfig.DebandConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            deband = currentDeband.copy(range = value.toInt())
                        )
                    )
                )
            }
        }

        tvDebandGrainValue.setOnClickListener {
            if (!switchDeband.isChecked) return@setOnClickListener
            showNumberInputDialog("颗粒", sliderDebandGrain.value, 0f, 100f, 1f, "%.0f", true) { value ->
                sliderDebandGrain.setValueSafe(value)
                val currentDeband = appConfig.ffmpeg.filters.deband ?: AppConfig.FFmpegConfig.DebandConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            deband = currentDeband.copy(grain = value.toInt())
                        )
                    )
                )
            }
        }

        // 调色参数
        tvBrightnessValue.setOnClickListener {
            if (!switchColorAdjust.isChecked) return@setOnClickListener
            showNumberInputDialog("亮度", sliderBrightness.value, -1f, 1f, 0.01f, "%.2f", false) { value ->
                sliderBrightness.setValueSafe(value)
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(brightness = value)
                        )
                    )
                )
            }
        }

        tvContrastValue.setOnClickListener {
            if (!switchColorAdjust.isChecked) return@setOnClickListener
            showNumberInputDialog("对比度", sliderContrast.value, 0f, 3f, 0.01f, "%.2f", false) { value ->
                sliderContrast.setValueSafe(value)
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(contrast = value)
                        )
                    )
                )
            }
        }

        tvSaturationValue.setOnClickListener {
            if (!switchColorAdjust.isChecked) return@setOnClickListener
            showNumberInputDialog("饱和度", sliderSaturation.value, 0f, 3f, 0.01f, "%.2f", false) { value ->
                sliderSaturation.setValueSafe(value)
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(saturation = value)
                        )
                    )
                )
            }
        }

        tvGammaValue.setOnClickListener {
            if (!switchColorAdjust.isChecked) return@setOnClickListener
            showNumberInputDialog("伽马", sliderGamma.value, 0.1f, 3f, 0.01f, "%.2f", false) { value ->
                sliderGamma.setValueSafe(value)
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(gamma = value)
                        )
                    )
                )
            }
        }

        tvHueValue.setOnClickListener {
            if (!switchColorAdjust.isChecked) return@setOnClickListener
            showNumberInputDialog("色调", sliderHue.value, -180f, 180f, 1f, "%.0f", true) { value ->
                sliderHue.setValueSafe(value)
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(hue = value)
                        )
                    )
                )
            }
        }

        tvGainValue.setOnClickListener {
            if (!switchColorAdjust.isChecked) return@setOnClickListener
            showNumberInputDialog("增益", sliderGain.value, 0f, 3f, 0.01f, "%.2f", false) { value ->
                sliderGain.setValueSafe(value)
                val currentColorAdjust = appConfig.ffmpeg.filters.colorAdjust ?: AppConfig.FFmpegConfig.ColorAdjustConfig()
                appConfig = appConfig.copy(
                    ffmpeg = appConfig.ffmpeg.copy(
                        filters = appConfig.ffmpeg.filters.copy(
                            colorAdjust = currentColorAdjust.copy(gain = value)
                        )
                    )
                )
            }
        }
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
        private const val STATE_CACHE_DENOISE_PREFIX = "state_cache_denoise_"
        private const val STATE_CACHE_SHARPEN_PREFIX = "state_cache_sharpen_"
        private const val STATE_CACHE_DEBAND_PREFIX = "state_cache_deband_"
        private const val STATE_CACHE_COLOR_PREFIX = "state_cache_color_"
        private const val STATE_EXPORT_SWITCH = "state_export_switch"
        private const val STATE_EXPORT_PATH_TEXT = "state_export_path_text"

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

AndroidX / Jetpack、Media3 (ExoPlayer) 1.11.2、Material Components 1.12.0、Kotlin 标准库与协程
许可：Apache License 2.0
源码：https://github.com/androidx/media 、https://github.com/JetBrains/kotlin

各组件的完整许可文本与源码获取方式亦见仓库 README 的「开源许可」一节。"""
    }
}
