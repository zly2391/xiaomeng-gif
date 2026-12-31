package com.example.gifconverter.config

import android.content.SharedPreferences
import com.example.gifconverter.settings.SettingsParams

/**
 * 统一配置管理类
 * 包含FFmpeg和Gifski的所有参数
 */
data class AppConfig(
    val ffmpeg: FFmpegConfig = FFmpegConfig(),
    val gifski: GifskiConfig = GifskiConfig()
) {
    /**
     * FFmpeg 配置
     */
    data class FFmpegConfig(
        val fps: Int = 15,
        val resolution: Int = 480,
        val useOriginalResolution: Boolean = false,
        val threads: Int = 4,
        val scaleAlgorithm: ScaleAlgorithm = ScaleAlgorithm.ZSCALE_SPLINE36,
        // zscale（libzimg）抖动方式，仅 zscale 档生效；swscale 档忽略
        val zscaleDither: ZscaleDither = ZscaleDither.NONE,
        // 极致画质预设开启：转换时按源帧率整除选取输出帧率（上限 24），
        // fps 字段此时只是占位/回退值；手动拖动帧率滑杆会关闭此项
        val autoFpsFromSource: Boolean = false,
        val filters: FilterConfig = FilterConfig(),
        val aspectRatio: AspectRatio = AspectRatio.AUTO,
        val cropLeft: Float = 0f,
        val cropTop: Float = 0f,
        val cropRight: Float = 1f,
        val cropBottom: Float = 1f
    ) {
        enum class AspectRatio(val ratio: String, val description: String) {
            AUTO("auto", "自动"),
            RATIO_16_9("16:9", "16:9"),
            RATIO_4_3("4:3", "4:3"),
            RATIO_1_1("1:1", "1:1"),
            RATIO_9_16("9:16", "9:16"),
            RATIO_3_4("3:4", "3:4")
        }
        /**
         * 缩放算法共 15 档，顺序与 arrays.xml 的 scale_algorithms 一一对应：
         * 前 7 档为 zscale（libzimg），filterName 为 zscale 的 filter 参数；
         * 后 8 档为 swscale scale 的 flags 参数，作回退保留。
         * 枚举名已持久化（按 name 存），不得改名。
         */
        enum class ScaleAlgorithm(val filterName: String, val isZscale: Boolean) {
            ZSCALE_SPLINE36("spline36", true),
            ZSCALE_SPLINE64("spline64", true),
            ZSCALE_LANCZOS("lanczos", true),
            ZSCALE_SPLINE16("spline16", true),
            ZSCALE_BICUBIC("bicubic", true),
            ZSCALE_BILINEAR("bilinear", true),
            ZSCALE_POINT("point", true),
            LANCZOS("lanczos", false),
            SPLINE("spline", false),
            BICUBIC("bicubic", false),
            GAUSS("gauss", false),
            SINC("sinc", false),
            BILINEAR("bilinear", false),
            AREA("area", false),
            NEAREST("neighbor", false)
        }

        /** zscale 抖动方式，filterName 为 zscale 的 dither 参数；枚举名已持久化，不得改名 */
        enum class ZscaleDither(val filterName: String) {
            NONE("none"),
            ORDERED("ordered"),
            RANDOM("random"),
            ERROR_DIFFUSION("error_diffusion")
        }

        data class FilterConfig(
            val denoise: DenoiseConfig? = null,
            val sharpen: SharpenConfig? = null,
            val deband: DebandConfig? = null,
            val colorAdjust: ColorAdjustConfig? = null,
            val gradfun: Boolean = true,
            // gradfun 参数：strength 0.6-16（与设置页滑杆一致），radius 8-32
            val gradfunStrength: Float = 1.2f,
            val gradfunRadius: Int = 10
        )

        data class DenoiseConfig(
            val lumaNoise: Float = 0.1f,
            val chromaNoise: Float = 0.1f,
            val lumaThreshold: Float = 0.1f,
            val chromaThreshold: Float = 0.1f
        )

        data class SharpenConfig(
            val lumaSizeX: Int = 5,
            val lumaSizeY: Int = 5,
            val lumaAmount: Float = 0.5f,
            val chromaSizeX: Int = 3,
            val chromaSizeY: Int = 3,
            val chromaAmount: Float = 0.2f
        )

        data class DebandConfig(
            val threshold: Float = 0.5f,
            val range: Int = 10,
            val grain: Int = 0
        )

        data class ColorAdjustConfig(
            val brightness: Float = 0.02f,
            val contrast: Float = 1.08f,
            val saturation: Float = 1.1f,
            val gamma: Float = 1.02f,
            val hue: Float = 0f,
            val gain: Float = 1f
        )
    }

    /**
     * 把全部数值钳制到设置页滑杆范围并按步长对齐（以 valueFrom 为原点），
     * 非有限值回退 data class 默认值。旧版本 prefs 里的越界值（如 fps=60、
     * 宽=4096、线程=32）经此清洗后给 Slider 赋值永不抛异常；
     * fromPrefs 返回前与保存落盘前都会调用。滤镜为 null（关闭）时保持 null，
     * 不擅自开启。注意 fps×speed 超 GIF 上限的组合问题不在此静默改速，
     * 仍由 validate() 明确报错。
     */
    fun sanitized(): AppConfig {
        // 数值参数逐项按参数表钳制对齐（范围/步长单源，见 SettingsParams）；
        // 滤镜关闭（read 为 null）时保持 null，不擅自开启
        var result = this
        for (spec in SettingsParams.specs) {
            val current = spec.read(result) ?: continue
            result = spec.write(result, spec.align(current))
        }
        // 裁剪坐标不在参数表内（无滑杆），单独钳制到 0-1；
        // 顺序颠倒时整组回退全幅，避免拼出负宽高 crop
        val dF = FFmpegConfig()
        val cropLeft = ffmpeg.cropLeft.finiteOr(dF.cropLeft).coerceIn(0f, 1f)
        val cropTop = ffmpeg.cropTop.finiteOr(dF.cropTop).coerceIn(0f, 1f)
        val cropRight = ffmpeg.cropRight.finiteOr(dF.cropRight).coerceIn(0f, 1f)
        val cropBottom = ffmpeg.cropBottom.finiteOr(dF.cropBottom).coerceIn(0f, 1f)
        val cropValid = cropRight > cropLeft && cropBottom > cropTop
        return result.copy(
            ffmpeg = result.ffmpeg.copy(
                cropLeft = if (cropValid) cropLeft else dF.cropLeft,
                cropTop = if (cropValid) cropTop else dF.cropTop,
                cropRight = if (cropValid) cropRight else dF.cropRight,
                cropBottom = if (cropValid) cropBottom else dF.cropBottom
            )
        )
    }

    /**
     * 校验范围与设置页滑杆完全统一：滑杆能选到的值必合法，
     * 滑杆选不到的值（旧 prefs 残留等）明确报错而非静默接受。
     * 读入与落盘路径先经 sanitized() 钳制对齐，正常使用不会触发。
     */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        // 数值参数逐项按参数表校验（范围/步长单源，见 SettingsParams）；
        // NaN 与任何数比较均为 false，isInRange 先查 isFinite 不让其穿透；
        // 同组共用文案只报一次，顺序与表项顺序一致
        for (spec in SettingsParams.specs) {
            if (!spec.validateWhen(this)) continue
            val current = spec.read(this) ?: continue
            if (!spec.isInRange(current) && spec.errorMessage !in errors) {
                errors.add(spec.errorMessage)
            }
        }
        // 裁剪区域：归一化坐标，必须有限、在 0-1 内且左右/上下顺序正确，
        // 否则 crop 滤镜会拼出 NaN 或负宽高
        val cropValues = listOf(ffmpeg.cropLeft, ffmpeg.cropTop, ffmpeg.cropRight, ffmpeg.cropBottom)
        if (cropValues.any { !it.isFinite() || it !in 0f..1f }) {
            errors.add("裁剪区域坐标必须在 0-1 之间")
        } else if (ffmpeg.cropRight <= ffmpeg.cropLeft || ffmpeg.cropBottom <= ffmpeg.cropTop) {
            errors.add("裁剪区域无效（右/下边界必须大于左/上边界）")
        }
        // 帧率与速度相乘后不超过 GIF 支持的 50fps。autoFps 时 ffmpeg.fps
        // 只是占位值、生效帧率转换时按源帧率解析（上限 24），此处不拿
        // 占位值误判；MediaProcessor 解析生效帧率后用同一纯函数复检，
        // 超限明确报错，不再静默钳速。
        if (!ffmpeg.autoFpsFromSource) {
            speedValidationError(ffmpeg.fps, gifski.speed)?.let { errors.add(it) }
        }
        return errors
    }

    fun isValid(): Boolean {
        return validate().isEmpty()
    }

    /**
     * Gifski 配置
     */
    data class GifskiConfig(
        val quality: Int = 90,
        val motionQuality: Int = 100,
        val repeat: Int = 0,
        val fastMode: Boolean = false,
        // gifski 有损压缩质量：100 为最高质量，越低体积越小但噪点/条纹越明显
        val lossyQuality: Int = 100,
        // GIF 播放速度倍率：1.0 原速，<1 放慢，>1 加速（只改变 gifski 输出时间轴，不影响采样帧数）
        val speed: Float = 1.0f
    )

    companion object {
        // FFmpeg 配置键
        private const val KEY_FFMPEG_FPS = "ffmpeg_fps"
        private const val KEY_FFMPEG_RESOLUTION = "ffmpeg_resolution"
        private const val KEY_FFMPEG_USE_ORIGINAL_RESOLUTION = "ffmpeg_use_original_resolution"
        private const val KEY_FFMPEG_THREADS = "ffmpeg_threads"
        private const val KEY_FFMPEG_AUTO_FPS = "ffmpeg_auto_fps_from_source"
        private const val KEY_FFMPEG_SCALE_ALGORITHM = "ffmpeg_scale_algorithm"
        private const val KEY_FFMPEG_ZSCALE_DITHER = "ffmpeg_zscale_dither"
        private const val KEY_FFMPEG_ASPECT_RATIO = "ffmpeg_aspect_ratio"
        
        // 降噪滤镜配置键
        private const val KEY_FFMPEG_DENOISE_ENABLED = "ffmpeg_denoise_enabled"
        private const val KEY_FFMPEG_DENOISE_LUMA_NOISE = "ffmpeg_denoise_luma_noise"
        private const val KEY_FFMPEG_DENOISE_CHROMA_NOISE = "ffmpeg_denoise_chroma_noise"
        private const val KEY_FFMPEG_DENOISE_LUMA_THRESHOLD = "ffmpeg_denoise_luma_threshold"
        private const val KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD = "ffmpeg_denoise_chroma_threshold"
        
        // 锐化滤镜配置键
        private const val KEY_FFMPEG_SHARPEN_ENABLED = "ffmpeg_sharpen_enabled"
        private const val KEY_FFMPEG_SHARPEN_LUMA_SIZE_X = "ffmpeg_sharpen_luma_size_x"
        private const val KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y = "ffmpeg_sharpen_luma_size_y"
        private const val KEY_FFMPEG_SHARPEN_LUMA_AMOUNT = "ffmpeg_sharpen_luma_amount"
        private const val KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X = "ffmpeg_sharpen_chroma_size_x"
        private const val KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y = "ffmpeg_sharpen_chroma_size_y"
        private const val KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT = "ffmpeg_sharpen_chroma_amount"
        
        // 去色带滤镜配置键
        private const val KEY_FFMPEG_DEBAND_ENABLED = "ffmpeg_deband_enabled"
        private const val KEY_FFMPEG_DEBAND_THRESHOLD = "ffmpeg_deband_threshold"
        private const val KEY_FFMPEG_DEBAND_RANGE = "ffmpeg_deband_range"
        private const val KEY_FFMPEG_DEBAND_GRAIN = "ffmpeg_deband_grain"
        
        // 调色滤镜配置键
        private const val KEY_FFMPEG_COLOR_ADJUST_ENABLED = "ffmpeg_color_adjust_enabled"
        private const val KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS = "ffmpeg_color_adjust_brightness"
        private const val KEY_FFMPEG_COLOR_ADJUST_CONTRAST = "ffmpeg_color_adjust_contrast"
        private const val KEY_FFMPEG_COLOR_ADJUST_SATURATION = "ffmpeg_color_adjust_saturation"
        private const val KEY_FFMPEG_COLOR_ADJUST_GAMMA = "ffmpeg_color_adjust_gamma"
        private const val KEY_FFMPEG_COLOR_ADJUST_HUE = "ffmpeg_color_adjust_hue"
        private const val KEY_FFMPEG_COLOR_ADJUST_GAIN = "ffmpeg_color_adjust_gain"
        
        private const val KEY_FFMPEG_GRADFUN_ENABLED = "ffmpeg_gradfun_enabled"
        private const val KEY_FFMPEG_GRADFUN_STRENGTH = "ffmpeg_gradfun_strength"
        private const val KEY_FFMPEG_GRADFUN_RADIUS = "ffmpeg_gradfun_radius"
        private const val KEY_FFMPEG_CROP_LEFT = "ffmpeg_crop_left"
        private const val KEY_FFMPEG_CROP_TOP = "ffmpeg_crop_top"
        private const val KEY_FFMPEG_CROP_RIGHT = "ffmpeg_crop_right"
        private const val KEY_FFMPEG_CROP_BOTTOM = "ffmpeg_crop_bottom"

        // Gifski 配置键
        private const val KEY_GIFSKI_QUALITY = "gifski_quality"
        private const val KEY_GIFSKI_MOTION_QUALITY = "gifski_motion_quality"
        private const val KEY_GIFSKI_REPEAT = "gifski_repeat"
        private const val KEY_GIFSKI_FAST_MODE = "gifski_fast_mode"
        private const val KEY_GIFSKI_LOSSY_QUALITY = "gifski_lossy_quality"
        private const val KEY_GIFSKI_SPEED = "gifski_speed"


        /**
         * prefs 安全读取（阶段4 修 ClassCast 崩溃面）：一律从 [SharedPreferences.getAll]
         * 快照逐项转型，不走 getInt/getBoolean 等裸读——旧版本或异常写入的
         * 异类型值（如把 fps 写成字符串）不再抛 ClassCastException：
         * 数值型互转、字符串尝试解析、其余回退默认值；浮点再清洗
         * NaN/Infinity（非有限值会穿透范围比较拼出非法命令）。
         */
        private fun Map<String, *>.safeInt(key: String, default: Int): Int =
            when (val value = this[key]) {
                is Number -> value.toInt()
                is String -> value.toIntOrNull() ?: value.toFloatOrNull()?.toInt() ?: default
                else -> default
            }

        private fun Map<String, *>.safeFloat(key: String, default: Float): Float {
            val parsed = when (val value = this[key]) {
                is Number -> value.toFloat()
                is String -> value.toFloatOrNull() ?: default
                else -> default
            }
            return if (parsed.isFinite()) parsed else default
        }

        private fun Map<String, *>.safeBoolean(key: String, default: Boolean): Boolean =
            when (val value = this[key]) {
                is Boolean -> value
                is String -> value.toBooleanStrictOrNull() ?: default
                is Number -> value.toInt() != 0
                else -> default
            }

        private fun Map<String, *>.safeString(key: String, default: String): String =
            this[key] as? String ?: default

        /** AppConfig 全部 prefs 键（重置只删这些键，保留导出目录等其它设置）。 */
        val allPrefsKeys: List<String> = listOf(
            KEY_FFMPEG_FPS, KEY_FFMPEG_RESOLUTION, KEY_FFMPEG_USE_ORIGINAL_RESOLUTION,
            KEY_FFMPEG_THREADS, KEY_FFMPEG_AUTO_FPS, KEY_FFMPEG_SCALE_ALGORITHM,
            KEY_FFMPEG_ZSCALE_DITHER, KEY_FFMPEG_ASPECT_RATIO,
            KEY_FFMPEG_DENOISE_ENABLED, KEY_FFMPEG_DENOISE_LUMA_NOISE,
            KEY_FFMPEG_DENOISE_CHROMA_NOISE, KEY_FFMPEG_DENOISE_LUMA_THRESHOLD,
            KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD,
            KEY_FFMPEG_SHARPEN_ENABLED, KEY_FFMPEG_SHARPEN_LUMA_SIZE_X,
            KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, KEY_FFMPEG_SHARPEN_LUMA_AMOUNT,
            KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y,
            KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT,
            KEY_FFMPEG_DEBAND_ENABLED, KEY_FFMPEG_DEBAND_THRESHOLD,
            KEY_FFMPEG_DEBAND_RANGE, KEY_FFMPEG_DEBAND_GRAIN,
            KEY_FFMPEG_COLOR_ADJUST_ENABLED, KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS,
            KEY_FFMPEG_COLOR_ADJUST_CONTRAST, KEY_FFMPEG_COLOR_ADJUST_SATURATION,
            KEY_FFMPEG_COLOR_ADJUST_GAMMA, KEY_FFMPEG_COLOR_ADJUST_HUE,
            KEY_FFMPEG_COLOR_ADJUST_GAIN,
            KEY_FFMPEG_GRADFUN_ENABLED, KEY_FFMPEG_GRADFUN_STRENGTH,
            KEY_FFMPEG_GRADFUN_RADIUS,
            KEY_FFMPEG_CROP_LEFT, KEY_FFMPEG_CROP_TOP,
            KEY_FFMPEG_CROP_RIGHT, KEY_FFMPEG_CROP_BOTTOM,
            KEY_GIFSKI_QUALITY, KEY_GIFSKI_MOTION_QUALITY, KEY_GIFSKI_REPEAT,
            KEY_GIFSKI_FAST_MODE, KEY_GIFSKI_LOSSY_QUALITY, KEY_GIFSKI_SPEED
        )

        /** 从 editor 删除全部 AppConfig 键（重置用；不碰导出目录授权等其它键）。 */
        fun removeFromPrefs(editor: SharedPreferences.Editor) {
            for (key in allPrefsKeys) editor.remove(key)
        }

        /** 保存前同样清洗，避免把 NaN/Infinity 写回偏好。 */
        private fun Float.finiteOr(default: Float): Float =
            if (isFinite()) this else default

        /**
         * 把数值对齐到滑杆步长网格（纯函数）：以 [min]（即滑杆 valueFrom）
         * 为原点先对齐再钳制，钳制后若越界则向内对齐到最后一个合法档位，
         * 返回值必在 [min, max] 内且与步长对齐，可安全赋给 Slider.value
         * 永不抛 IllegalArgumentException。
         * 例：锐化尺寸 min=3/max=11/step=2，输入 10→11、12→11、2→3；
         * 分辨率 min=240/step=40，输入 250→240、270→280；
         * lossy min=0/step=10，输入 55→60。
         * NaN 回退 [min]，±Infinity 钳到对应端点；step 非正/非有限时只钳制。
         */
        fun alignToStep(value: Float, min: Float, max: Float, step: Float): Float {
            if (value.isNaN()) return min
            if (!step.isFinite() || step <= 0f) return value.coerceIn(min, max)
            val minD = min.toDouble()
            val maxD = max.toDouble()
            val stepD = step.toDouble()
            var aligned = when {
                value == Float.POSITIVE_INFINITY -> maxD
                value == Float.NEGATIVE_INFINITY -> minD
                else -> minD + Math.round((value.toDouble() - minD) / stepD) * stepD
            }
            if (aligned < minD) {
                aligned = minD
            } else if (aligned > maxD) {
                // 向内对齐：取不超过 max 的最后一个档位（max 本身不对齐时不取 max）
                // epsilon 须大于 Float 转 Double 的误差（0.1f 约 1.5e-7 量级），
                // 否则小数步长钳到 max 时少算一档（16→15.9、1.0→0.9）；
                // 1e-4 小于最小步长 0.01 的一半，不影响 max 不对齐时向内对齐
                val steps = Math.floor((maxD - minD) / stepD + 1e-4)
                aligned = minD + steps * stepD
                if (aligned > maxD + 1e-4) aligned -= stepD
                if (aligned < minD) aligned = minD
            }
            // 消掉浮点尾差（如 1.2000000327），使结果与滑杆档位精确相等
            aligned = Math.round(aligned * 1_000_000.0) / 1_000_000.0
            var result = aligned.toFloat()
            if (result > max) result = (aligned - stepD).toFloat().coerceAtLeast(min)
            if (result < min) result = min
            return result
        }

        /** GIF 播放帧率上限（帧间隔最小 1/100 秒，超过会被播放器按 50 解释） */
        const val MAX_GIF_FPS = 50f

        /**
         * 帧率 × 播放速度校验（纯函数）：超 GIF 上限返回错误文案，
         * 合法返回 null。手动帧率在 validate() 查，autoFps 在
         * MediaProcessor 解析出生效帧率后查，口径一致不静默钳制。
         */
        fun speedValidationError(fps: Int, speed: Float): String? {
            if (!speed.isFinite()) return null // 非有限已由 speed 范围校验报错
            val effective = fps * speed
            if (effective <= MAX_GIF_FPS) return null
            val effectiveText = if (effective % 1f == 0f) {
                effective.toInt().toString()
            } else {
                String.format(java.util.Locale.US, "%.1f", effective)
            }
            return "帧率 $fps × 播放速度 ${speed}x = ${effectiveText}fps，超过 GIF 上限 50fps，请降低帧率或速度"
        }

        /** 极致画质帧率上限 */
        const val AUTO_FPS_CAP = 24

        /** 读不到源帧率时的回退帧率 */
        const val AUTO_FPS_FALLBACK = 15

        /**
         * 按源帧率整除选取输出帧率（极致画质预设用）：
         * - 读不到/非法源帧率回退 [AUTO_FPS_FALLBACK]；
         * - 源帧率不超过上限时原样保留（四舍五入到整数，如 23.976→24）；
         * - 超过上限时找最小整数除数 k 使 source/k 不超过上限，再四舍五入，
         *   保证抽帧间隔均匀：30→15、60→20、48→24、120→24；
         *   25→13（25/2=12.5 四舍五入）、50→17（50/3≈16.7），
         *   这类源没有恰好整除的整数帧率，取最接近的均匀抽帧结果。
         */
        fun divisorFps(sourceFps: Float?): Int {
            if (sourceFps == null || !sourceFps.isFinite() || sourceFps <= 0f) {
                return AUTO_FPS_FALLBACK
            }
            // 容差半帧：24.1 这类略超上限的源直接取上限，
            // 不再因 24.0→24、24.1→12 的不连续腰斩帧率
            if (sourceFps <= AUTO_FPS_CAP + 0.5f) {
                return kotlin.math.floor(sourceFps + 0.5f).toInt()
                    .coerceIn(1, AUTO_FPS_CAP)
            }
            for (k in 2..16) {
                val candidate = sourceFps / k
                if (candidate <= AUTO_FPS_CAP) {
                    return kotlin.math.floor(candidate + 0.5f).toInt().coerceAtLeast(1)
                }
            }
            return AUTO_FPS_CAP
        }

        /**
         * 拼缩放滤镜串（纯函数，供 MediaProcessor 调用与单测）：
         * - zscale 档：显式 rangein=input:range=input 锁定色彩范围透传，
         *   不改写 primaries/transfer/matrix（默认同为 input），避免明暗被压偏；
         * - swscale 档：保持原 scale flags 串不变，抖动设置不生效。
         */
        fun buildScaleFilterString(
            algorithm: FFmpegConfig.ScaleAlgorithm,
            dither: FFmpegConfig.ZscaleDither,
            width: Int
        ): String = if (algorithm.isZscale) {
            "zscale=w=$width:h=-2:filter=${algorithm.filterName}" +
                ":dither=${dither.filterName}:rangein=input:range=input"
        } else {
            "scale=w=$width:h=-2:flags=${algorithm.filterName}"
        }

        /** 输出宽度解析结果：生效宽度、裁剪后源可见尺寸、是否被源宽上限截断 */
        data class OutputWidthResolution(
            val effectiveWidth: Int,
            val visibleSourceWidth: Int?,
            val visibleSourceHeight: Int?,
            val cappedBySource: Boolean
        )

        /** GIF 输出宽度上限（gifski 自身的宽度上限） */
        const val MAX_OUTPUT_WIDTH = 4096

        /**
         * 裁剪后源可见尺寸（纯函数）。sourceWidth/sourceHeight 须为旋转后的
         * 显示尺寸（90/270 度旋转时宽高已互换，调用方负责）。
         * 与 MediaProcessor 滤镜链一致：用户裁剪框生效时只按裁剪框算
         * （宽高向下对齐偶数，与 crop 滤镜的 floor(.../2)*2 相同），
         * 否则按宽高比裁剪算；都未设置时即源尺寸。源尺寸非法返回 null。
         */
        fun visibleSourceSize(
            config: FFmpegConfig,
            sourceWidth: Int,
            sourceHeight: Int
        ): Pair<Int, Int>? {
            if (sourceWidth <= 0 || sourceHeight <= 0) return null
            val cropLeft = config.cropLeft.finiteOr(0f).coerceIn(0f, 1f)
            val cropTop = config.cropTop.finiteOr(0f).coerceIn(0f, 1f)
            val cropRight = config.cropRight.finiteOr(1f).coerceIn(0f, 1f)
            val cropBottom = config.cropBottom.finiteOr(1f).coerceIn(0f, 1f)
            val userCropActive = cropRight > cropLeft && cropBottom > cropTop &&
                !(cropLeft <= 0.001f && cropTop <= 0.001f &&
                    cropRight >= 0.999f && cropBottom >= 0.999f)
            if (userCropActive) {
                val w = (sourceWidth * (cropRight - cropLeft)).toInt() and 1.inv()
                val h = (sourceHeight * (cropBottom - cropTop)).toInt() and 1.inv()
                // 极小裁剪框可见尺寸至少 2（与 crop 滤镜 max(2,...) 同口径，G2b）
                return w.coerceAtLeast(2) to h.coerceAtLeast(2)
            }
            val ratio = when (config.aspectRatio) {
                FFmpegConfig.AspectRatio.RATIO_16_9 -> 16f / 9f
                FFmpegConfig.AspectRatio.RATIO_4_3 -> 4f / 3f
                FFmpegConfig.AspectRatio.RATIO_1_1 -> 1f
                FFmpegConfig.AspectRatio.RATIO_9_16 -> 9f / 16f
                FFmpegConfig.AspectRatio.RATIO_3_4 -> 3f / 4f
                FFmpegConfig.AspectRatio.AUTO -> return sourceWidth to sourceHeight
            }
            val w = minOf(sourceWidth.toFloat(), sourceHeight * ratio).toInt()
            val h = minOf(sourceHeight.toFloat(), sourceWidth / ratio).toInt()
            return w.coerceAtLeast(2) to h.coerceAtLeast(2)
        }

        /**
         * 解析生效输出宽度（纯函数，FFmpeg 缩放与 Gifski --width 共用同一值）：
         * - 「原视频分辨率」开启：按裁剪后源可见宽度，读不到源尺寸回退设置宽度；
         * - 未开启：设置宽度是最大输出宽度，生效值 = min(设置宽度, 裁剪后源
         *   可见宽度)，小源不再被放大；源尺寸未知时回退设置宽度不失败；
         * - 结果向下对齐偶数（yuv420p 要求），钳制到 2..[MAX_OUTPUT_WIDTH]。
         */
        fun resolveOutputWidth(
            config: FFmpegConfig,
            sourceWidth: Int?,
            sourceHeight: Int?
        ): OutputWidthResolution {
            val visible = if (sourceWidth != null && sourceHeight != null) {
                visibleSourceSize(config, sourceWidth, sourceHeight)
            } else {
                null
            }
            val base = when {
                config.useOriginalResolution -> visible?.first ?: config.resolution
                visible != null -> minOf(config.resolution, visible.first)
                else -> config.resolution
            }
            val effective = (base and 1.inv()).coerceIn(2, MAX_OUTPUT_WIDTH)
            return OutputWidthResolution(
                effectiveWidth = effective,
                visibleSourceWidth = visible?.first,
                visibleSourceHeight = visible?.second,
                cappedBySource = !config.useOriginalResolution &&
                    visible != null && visible.first < config.resolution
            )
        }


        /**
         * 把全部字段编码为字符串键值表（纯函数），供设置页
         * onSaveInstanceState 保存未落盘的修改、旋转/进程重建后恢复。
         * 滤镜关闭时 enabled=false 且参数写默认值，解码仍还原为 null。
         */
        fun encodeState(config: AppConfig): Map<String, String> {
            val f = config.ffmpeg
            val g = config.gifski
            val denoise = f.filters.denoise ?: FFmpegConfig.DenoiseConfig()
            val sharpen = f.filters.sharpen ?: FFmpegConfig.SharpenConfig()
            val deband = f.filters.deband ?: FFmpegConfig.DebandConfig()
            val color = f.filters.colorAdjust ?: FFmpegConfig.ColorAdjustConfig()
            return mapOf(
                "fps" to f.fps.toString(),
                "resolution" to f.resolution.toString(),
                "useOriginalResolution" to f.useOriginalResolution.toString(),
                "threads" to f.threads.toString(),
                "scaleAlgorithm" to f.scaleAlgorithm.name,
                "zscaleDither" to f.zscaleDither.name,
                "autoFpsFromSource" to f.autoFpsFromSource.toString(),
                "aspectRatio" to f.aspectRatio.name,
                "cropLeft" to f.cropLeft.toString(),
                "cropTop" to f.cropTop.toString(),
                "cropRight" to f.cropRight.toString(),
                "cropBottom" to f.cropBottom.toString(),
                "denoiseEnabled" to (f.filters.denoise != null).toString(),
                "denoiseLumaNoise" to denoise.lumaNoise.toString(),
                "denoiseChromaNoise" to denoise.chromaNoise.toString(),
                "denoiseLumaThreshold" to denoise.lumaThreshold.toString(),
                "denoiseChromaThreshold" to denoise.chromaThreshold.toString(),
                "sharpenEnabled" to (f.filters.sharpen != null).toString(),
                "sharpenLumaSizeX" to sharpen.lumaSizeX.toString(),
                "sharpenLumaSizeY" to sharpen.lumaSizeY.toString(),
                "sharpenLumaAmount" to sharpen.lumaAmount.toString(),
                "sharpenChromaSizeX" to sharpen.chromaSizeX.toString(),
                "sharpenChromaSizeY" to sharpen.chromaSizeY.toString(),
                "sharpenChromaAmount" to sharpen.chromaAmount.toString(),
                "debandEnabled" to (f.filters.deband != null).toString(),
                "debandThreshold" to deband.threshold.toString(),
                "debandRange" to deband.range.toString(),
                "debandGrain" to deband.grain.toString(),
                "colorAdjustEnabled" to (f.filters.colorAdjust != null).toString(),
                "colorBrightness" to color.brightness.toString(),
                "colorContrast" to color.contrast.toString(),
                "colorSaturation" to color.saturation.toString(),
                "colorGamma" to color.gamma.toString(),
                "colorHue" to color.hue.toString(),
                "colorGain" to color.gain.toString(),
                "gradfun" to f.filters.gradfun.toString(),
                "gradfunStrength" to f.filters.gradfunStrength.toString(),
                "gradfunRadius" to f.filters.gradfunRadius.toString(),
                "quality" to g.quality.toString(),
                "motionQuality" to g.motionQuality.toString(),
                "repeat" to g.repeat.toString(),
                "fastMode" to g.fastMode.toString(),
                "lossyQuality" to g.lossyQuality.toString(),
                "speed" to g.speed.toString()
            )
        }

        /**
         * [encodeState] 的逆操作（纯函数）：缺键/坏值/未知枚举一律回退
         * data class 默认值，结果再经 sanitized() 钳制对齐，永不抛异常。
         */
        fun decodeState(state: Map<String, String>): AppConfig {
            val dF = FFmpegConfig()
            val dG = GifskiConfig()
            val dDenoise = FFmpegConfig.DenoiseConfig()
            val dSharpen = FFmpegConfig.SharpenConfig()
            val dDeband = FFmpegConfig.DebandConfig()
            val dColor = FFmpegConfig.ColorAdjustConfig()
            fun int(key: String, default: Int) = state[key]?.toIntOrNull() ?: default
            fun float(key: String, default: Float) =
                state[key]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default
            fun bool(key: String, default: Boolean) = state[key]?.toBooleanStrictOrNull() ?: default
            return AppConfig(
                ffmpeg = FFmpegConfig(
                    fps = int("fps", dF.fps),
                    resolution = int("resolution", dF.resolution),
                    useOriginalResolution = bool("useOriginalResolution", dF.useOriginalResolution),
                    threads = int("threads", dF.threads),
                    scaleAlgorithm = runCatching {
                        FFmpegConfig.ScaleAlgorithm.valueOf(state["scaleAlgorithm"] ?: "")
                    }.getOrDefault(dF.scaleAlgorithm),
                    zscaleDither = runCatching {
                        FFmpegConfig.ZscaleDither.valueOf(state["zscaleDither"] ?: "")
                    }.getOrDefault(dF.zscaleDither),
                    autoFpsFromSource = bool("autoFpsFromSource", dF.autoFpsFromSource),
                    aspectRatio = runCatching {
                        FFmpegConfig.AspectRatio.valueOf(state["aspectRatio"] ?: "")
                    }.getOrDefault(dF.aspectRatio),
                    filters = FFmpegConfig.FilterConfig(
                        denoise = if (bool("denoiseEnabled", false)) {
                            FFmpegConfig.DenoiseConfig(
                                lumaNoise = float("denoiseLumaNoise", dDenoise.lumaNoise),
                                chromaNoise = float("denoiseChromaNoise", dDenoise.chromaNoise),
                                lumaThreshold = float("denoiseLumaThreshold", dDenoise.lumaThreshold),
                                chromaThreshold = float("denoiseChromaThreshold", dDenoise.chromaThreshold)
                            )
                        } else null,
                        sharpen = if (bool("sharpenEnabled", false)) {
                            FFmpegConfig.SharpenConfig(
                                lumaSizeX = int("sharpenLumaSizeX", dSharpen.lumaSizeX),
                                lumaSizeY = int("sharpenLumaSizeY", dSharpen.lumaSizeY),
                                lumaAmount = float("sharpenLumaAmount", dSharpen.lumaAmount),
                                chromaSizeX = int("sharpenChromaSizeX", dSharpen.chromaSizeX),
                                chromaSizeY = int("sharpenChromaSizeY", dSharpen.chromaSizeY),
                                chromaAmount = float("sharpenChromaAmount", dSharpen.chromaAmount)
                            )
                        } else null,
                        deband = if (bool("debandEnabled", false)) {
                            FFmpegConfig.DebandConfig(
                                threshold = float("debandThreshold", dDeband.threshold),
                                range = int("debandRange", dDeband.range),
                                grain = int("debandGrain", dDeband.grain)
                            )
                        } else null,
                        colorAdjust = if (bool("colorAdjustEnabled", false)) {
                            FFmpegConfig.ColorAdjustConfig(
                                brightness = float("colorBrightness", dColor.brightness),
                                contrast = float("colorContrast", dColor.contrast),
                                saturation = float("colorSaturation", dColor.saturation),
                                gamma = float("colorGamma", dColor.gamma),
                                hue = float("colorHue", dColor.hue),
                                gain = float("colorGain", dColor.gain)
                            )
                        } else null,
                        gradfun = bool("gradfun", dF.filters.gradfun),
                        gradfunStrength = float("gradfunStrength", dF.filters.gradfunStrength),
                        gradfunRadius = int("gradfunRadius", dF.filters.gradfunRadius)
                    ),
                    cropLeft = float("cropLeft", dF.cropLeft),
                    cropTop = float("cropTop", dF.cropTop),
                    cropRight = float("cropRight", dF.cropRight),
                    cropBottom = float("cropBottom", dF.cropBottom)
                ),
                gifski = GifskiConfig(
                    quality = int("quality", dG.quality),
                    motionQuality = int("motionQuality", dG.motionQuality),
                    repeat = int("repeat", dG.repeat),
                    fastMode = bool("fastMode", dG.fastMode),
                    lossyQuality = int("lossyQuality", dG.lossyQuality),
                    speed = float("speed", dG.speed)
                )
            ).sanitized()
        }

        /**
         * 从 SharedPreferences 加载配置
         */
        fun fromPrefs(prefs: SharedPreferences): AppConfig {
            // 兜底一律取 data class 默认对象字段，与设置页显示兜底同一口径，
            // 不再各写一套字面量（旧版锐化 0.8/0.4、调色 0/1/1/1 与默认不一致）
            val dF = FFmpegConfig()
            val dG = GifskiConfig()
            val dDenoise = FFmpegConfig.DenoiseConfig()
            val dSharpen = FFmpegConfig.SharpenConfig()
            val dDeband = FFmpegConfig.DebandConfig()
            val dColor = FFmpegConfig.ColorAdjustConfig()
            // 安全读取快照：异类型值转型/回退默认，不抛 ClassCastException
            val values: Map<String, *> = prefs.all
            val ffmpegConfig = FFmpegConfig(
                fps = values.safeInt(KEY_FFMPEG_FPS, dF.fps),
                resolution = values.safeInt(KEY_FFMPEG_RESOLUTION, dF.resolution),
                useOriginalResolution = values.safeBoolean(
                    KEY_FFMPEG_USE_ORIGINAL_RESOLUTION, dF.useOriginalResolution
                ),
                threads = values.safeInt(KEY_FFMPEG_THREADS, dF.threads),
                autoFpsFromSource = values.safeBoolean(KEY_FFMPEG_AUTO_FPS, dF.autoFpsFromSource),
                scaleAlgorithm = try {
                    FFmpegConfig.ScaleAlgorithm.valueOf(
                        values.safeString(KEY_FFMPEG_SCALE_ALGORITHM, dF.scaleAlgorithm.name)
                    )
                } catch (e: IllegalArgumentException) {
                    dF.scaleAlgorithm
                },
                zscaleDither = try {
                    FFmpegConfig.ZscaleDither.valueOf(
                        values.safeString(KEY_FFMPEG_ZSCALE_DITHER, dF.zscaleDither.name)
                    )
                } catch (e: IllegalArgumentException) {
                    dF.zscaleDither
                },
                aspectRatio = try {
                    FFmpegConfig.AspectRatio.valueOf(
                        values.safeString(KEY_FFMPEG_ASPECT_RATIO, dF.aspectRatio.name)
                    )
                } catch (e: IllegalArgumentException) {
                    dF.aspectRatio
                },
                filters = FFmpegConfig.FilterConfig(
                    denoise = if (values.safeBoolean(KEY_FFMPEG_DENOISE_ENABLED, false)) {
                        FFmpegConfig.DenoiseConfig(
                            lumaNoise = values.safeFloat(
                                KEY_FFMPEG_DENOISE_LUMA_NOISE, dDenoise.lumaNoise
                            ),
                            chromaNoise = values.safeFloat(
                                KEY_FFMPEG_DENOISE_CHROMA_NOISE, dDenoise.chromaNoise
                            ),
                            lumaThreshold = values.safeFloat(
                                KEY_FFMPEG_DENOISE_LUMA_THRESHOLD, dDenoise.lumaThreshold
                            ),
                            chromaThreshold = values.safeFloat(
                                KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD, dDenoise.chromaThreshold
                            )
                        )
                    } else null,
                    sharpen = if (values.safeBoolean(KEY_FFMPEG_SHARPEN_ENABLED, false)) {
                        FFmpegConfig.SharpenConfig(
                            lumaSizeX = values.safeInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_X, dSharpen.lumaSizeX),
                            lumaSizeY = values.safeInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, dSharpen.lumaSizeY),
                            lumaAmount = values.safeFloat(
                                KEY_FFMPEG_SHARPEN_LUMA_AMOUNT, dSharpen.lumaAmount
                            ),
                            chromaSizeX = values.safeInt(
                                KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, dSharpen.chromaSizeX
                            ),
                            chromaSizeY = values.safeInt(
                                KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y, dSharpen.chromaSizeY
                            ),
                            chromaAmount = values.safeFloat(
                                KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT, dSharpen.chromaAmount
                            )
                        )
                    } else null,
                    deband = if (values.safeBoolean(KEY_FFMPEG_DEBAND_ENABLED, false)) {
                        FFmpegConfig.DebandConfig(
                            threshold = values.safeFloat(KEY_FFMPEG_DEBAND_THRESHOLD, dDeband.threshold),
                            range = values.safeInt(KEY_FFMPEG_DEBAND_RANGE, dDeband.range),
                            grain = values.safeInt(KEY_FFMPEG_DEBAND_GRAIN, dDeband.grain)
                        )
                    } else null,
                    colorAdjust = if (values.safeBoolean(KEY_FFMPEG_COLOR_ADJUST_ENABLED, false)) {
                        FFmpegConfig.ColorAdjustConfig(
                            brightness = values.safeFloat(
                                KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS, dColor.brightness
                            ),
                            contrast = values.safeFloat(
                                KEY_FFMPEG_COLOR_ADJUST_CONTRAST, dColor.contrast
                            ),
                            saturation = values.safeFloat(
                                KEY_FFMPEG_COLOR_ADJUST_SATURATION, dColor.saturation
                            ),
                            gamma = values.safeFloat(KEY_FFMPEG_COLOR_ADJUST_GAMMA, dColor.gamma),
                            hue = values.safeFloat(KEY_FFMPEG_COLOR_ADJUST_HUE, dColor.hue),
                            gain = values.safeFloat(KEY_FFMPEG_COLOR_ADJUST_GAIN, dColor.gain)
                        )
                    } else null,
                    gradfun = values.safeBoolean(KEY_FFMPEG_GRADFUN_ENABLED, dF.filters.gradfun),
                    gradfunStrength = values.safeFloat(
                        KEY_FFMPEG_GRADFUN_STRENGTH, dF.filters.gradfunStrength
                    ),
                    gradfunRadius = values.safeInt(KEY_FFMPEG_GRADFUN_RADIUS, dF.filters.gradfunRadius)
                ),
                cropLeft = values.safeFloat(KEY_FFMPEG_CROP_LEFT, dF.cropLeft),
                cropTop = values.safeFloat(KEY_FFMPEG_CROP_TOP, dF.cropTop),
                cropRight = values.safeFloat(KEY_FFMPEG_CROP_RIGHT, dF.cropRight),
                cropBottom = values.safeFloat(KEY_FFMPEG_CROP_BOTTOM, dF.cropBottom)
            )

            val gifskiConfig = GifskiConfig(
                quality = values.safeInt(KEY_GIFSKI_QUALITY, dG.quality),
                motionQuality = values.safeInt(KEY_GIFSKI_MOTION_QUALITY, dG.motionQuality),
                repeat = values.safeInt(KEY_GIFSKI_REPEAT, dG.repeat),
                fastMode = values.safeBoolean(KEY_GIFSKI_FAST_MODE, dG.fastMode),
                lossyQuality = values.safeInt(KEY_GIFSKI_LOSSY_QUALITY, dG.lossyQuality),
                speed = values.safeFloat(KEY_GIFSKI_SPEED, dG.speed)
            )

            // 旧 prefs 可能存有滑杆范围外的值（fps=60/宽=4096/线程=32 等），
            // 返回前统一钳制对齐，设置页给 Slider 赋值不再抛异常打不开
            return AppConfig(ffmpegConfig, gifskiConfig).sanitized()
        }
    }

    /**
     * 保存配置到 SharedPreferences
     */
    fun toPrefs(editor: SharedPreferences.Editor) {
        // 落盘前先钳制对齐，保证存下的值与设置页滑杆显示一致、读回不越界
        val config = sanitized()
        val ffmpeg = config.ffmpeg
        val gifski = config.gifski
        // 保存 FFmpeg 配置
        editor.putInt(KEY_FFMPEG_FPS, ffmpeg.fps)
        editor.putInt(KEY_FFMPEG_RESOLUTION, ffmpeg.resolution)
        editor.putBoolean(KEY_FFMPEG_USE_ORIGINAL_RESOLUTION, ffmpeg.useOriginalResolution)
        editor.putInt(KEY_FFMPEG_THREADS, ffmpeg.threads)
        editor.putBoolean(KEY_FFMPEG_AUTO_FPS, ffmpeg.autoFpsFromSource)
        editor.putString(KEY_FFMPEG_SCALE_ALGORITHM, ffmpeg.scaleAlgorithm.name)
        editor.putString(KEY_FFMPEG_ZSCALE_DITHER, ffmpeg.zscaleDither.name)
        editor.putString(KEY_FFMPEG_ASPECT_RATIO, ffmpeg.aspectRatio.name)
        
        // 保存降噪滤镜配置
        val denoise = ffmpeg.filters.denoise
        editor.putBoolean(KEY_FFMPEG_DENOISE_ENABLED, denoise != null)
        denoise?.let {
            editor.putFloat(KEY_FFMPEG_DENOISE_LUMA_NOISE, it.lumaNoise.finiteOr(FFmpegConfig.DenoiseConfig().lumaNoise))
            editor.putFloat(KEY_FFMPEG_DENOISE_CHROMA_NOISE, it.chromaNoise.finiteOr(FFmpegConfig.DenoiseConfig().chromaNoise))
            editor.putFloat(KEY_FFMPEG_DENOISE_LUMA_THRESHOLD, it.lumaThreshold.finiteOr(FFmpegConfig.DenoiseConfig().lumaThreshold))
            editor.putFloat(KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD, it.chromaThreshold.finiteOr(FFmpegConfig.DenoiseConfig().chromaThreshold))
        }
        
        // 保存锐化滤镜配置
        val sharpen = ffmpeg.filters.sharpen
        editor.putBoolean(KEY_FFMPEG_SHARPEN_ENABLED, sharpen != null)
        sharpen?.let {
            editor.putInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_X, it.lumaSizeX)
            editor.putInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, it.lumaSizeY)
            editor.putFloat(KEY_FFMPEG_SHARPEN_LUMA_AMOUNT, it.lumaAmount.finiteOr(FFmpegConfig.SharpenConfig().lumaAmount))
            editor.putInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, it.chromaSizeX)
            editor.putInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y, it.chromaSizeY)
            editor.putFloat(KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT, it.chromaAmount.finiteOr(FFmpegConfig.SharpenConfig().chromaAmount))
        }
        
        // 保存去色带滤镜配置
        val deband = ffmpeg.filters.deband
        editor.putBoolean(KEY_FFMPEG_DEBAND_ENABLED, deband != null)
        deband?.let {
            editor.putFloat(KEY_FFMPEG_DEBAND_THRESHOLD, it.threshold.finiteOr(FFmpegConfig.DebandConfig().threshold))
            editor.putInt(KEY_FFMPEG_DEBAND_RANGE, it.range)
            editor.putInt(KEY_FFMPEG_DEBAND_GRAIN, it.grain)
        }
        
        // 保存调色滤镜配置
        val colorAdjust = ffmpeg.filters.colorAdjust
        editor.putBoolean(KEY_FFMPEG_COLOR_ADJUST_ENABLED, colorAdjust != null)
        colorAdjust?.let {
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS, it.brightness.finiteOr(FFmpegConfig.ColorAdjustConfig().brightness))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_CONTRAST, it.contrast.finiteOr(FFmpegConfig.ColorAdjustConfig().contrast))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_SATURATION, it.saturation.finiteOr(FFmpegConfig.ColorAdjustConfig().saturation))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_GAMMA, it.gamma.finiteOr(FFmpegConfig.ColorAdjustConfig().gamma))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_HUE, it.hue.finiteOr(FFmpegConfig.ColorAdjustConfig().hue))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_GAIN, it.gain.finiteOr(FFmpegConfig.ColorAdjustConfig().gain))
        }
        
        editor.putBoolean(KEY_FFMPEG_GRADFUN_ENABLED, ffmpeg.filters.gradfun)
        editor.putFloat(KEY_FFMPEG_GRADFUN_STRENGTH, ffmpeg.filters.gradfunStrength.finiteOr(FFmpegConfig().filters.gradfunStrength))
        editor.putInt(KEY_FFMPEG_GRADFUN_RADIUS, ffmpeg.filters.gradfunRadius)
        editor.putFloat(KEY_FFMPEG_CROP_LEFT, ffmpeg.cropLeft.finiteOr(0f))
        editor.putFloat(KEY_FFMPEG_CROP_TOP, ffmpeg.cropTop.finiteOr(0f))
        editor.putFloat(KEY_FFMPEG_CROP_RIGHT, ffmpeg.cropRight.finiteOr(1f))
        editor.putFloat(KEY_FFMPEG_CROP_BOTTOM, ffmpeg.cropBottom.finiteOr(1f))

        // 保存 Gifski 配置
        editor.putInt(KEY_GIFSKI_QUALITY, gifski.quality)
        editor.putInt(KEY_GIFSKI_MOTION_QUALITY, gifski.motionQuality)
        editor.putInt(KEY_GIFSKI_REPEAT, gifski.repeat)
        editor.putBoolean(KEY_GIFSKI_FAST_MODE, gifski.fastMode)
        editor.putInt(KEY_GIFSKI_LOSSY_QUALITY, gifski.lossyQuality)
        editor.putFloat(KEY_GIFSKI_SPEED, gifski.speed.finiteOr(GifskiConfig().speed))
    }
}