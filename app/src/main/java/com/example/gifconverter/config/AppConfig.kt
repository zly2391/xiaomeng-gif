package com.example.gifconverter.config

import android.content.SharedPreferences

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
            // gradfun 参数：strength 0.51-16，radius 8-32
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
            val chromaAmount: Float = 0.25f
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

    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        
        if (ffmpeg.fps < 1 || ffmpeg.fps > 60) {
            errors.add("帧率必须在 1-60 之间")
        }
        if (ffmpeg.resolution < 100 || ffmpeg.resolution > 4096) {
            errors.add("最大输出宽度必须在 100-4096 之间")
        }
        if (ffmpeg.threads < 1 || ffmpeg.threads > 32) {
            errors.add("线程数必须在 1-32 之间")
        }
        if (gifski.quality < 1 || gifski.quality > 100) {
            errors.add("Gifski 质量必须在 1-100 之间")
        }
        if (gifski.motionQuality < 1 || gifski.motionQuality > 100) {
            errors.add("Gifski 运动质量必须在 1-100 之间")
        }
        if (gifski.repeat < 0 || gifski.repeat > 65535) {
            errors.add("循环次数必须在 0-65535 之间")
        }
        if (gifski.lossyQuality < 0 || gifski.lossyQuality > 100) {
            errors.add("有损压缩质量必须在 0-100 之间")
        }
        // NaN 与任何数比较均为 false，只写范围比较会让 NaN/Infinity 穿透
        // 拼出 --fps NaN 之类的非法命令，故浮点项一律先查 isFinite
        if (!gifski.speed.isFinite() || gifski.speed < 0.5f || gifski.speed > 3f) {
            errors.add("播放速度必须在 0.5x-3x 之间")
        }
        if (ffmpeg.filters.gradfun) {
            if (!ffmpeg.filters.gradfunStrength.isFinite() ||
                ffmpeg.filters.gradfunStrength < 0.51f || ffmpeg.filters.gradfunStrength > 16f
            ) {
                errors.add("渐变修复强度必须在 0.51-16 之间")
            }
            if (ffmpeg.filters.gradfunRadius < 8 || ffmpeg.filters.gradfunRadius > 32) {
                errors.add("渐变修复半径必须在 8-32 之间")
            }
        }
        // 降噪：hqdn3d 各项超过 30 会明显抹平细节
        ffmpeg.filters.denoise?.let { d ->
            if (d.lumaNoise !in 0f..30f || d.chromaNoise !in 0f..30f ||
                d.lumaThreshold !in 0f..30f || d.chromaThreshold !in 0f..30f
            ) {
                errors.add("降噪强度必须在 0-30 之间")
            }
        }
        // 锐化：尺寸必须为 3-13 的奇数，强度超过 2 会出现明显边缘振铃
        ffmpeg.filters.sharpen?.let { s ->
            val sizesValid = listOf(s.lumaSizeX, s.lumaSizeY, s.chromaSizeX, s.chromaSizeY)
                .all { it in 3..13 && it % 2 == 1 }
            if (!sizesValid) {
                errors.add("锐化尺寸必须是 3-13 之间的奇数")
            }
            if (s.lumaAmount !in 0f..2f || s.chromaAmount !in 0f..2f) {
                errors.add("锐化强度必须在 0-2 之间")
            }
        }
        // 色彩调整：超出范围会造成黑场压缩或溢色
        ffmpeg.filters.colorAdjust?.let { c ->
            if (c.brightness !in -1f..1f) errors.add("亮度必须在 -1~1 之间")
            if (c.contrast !in 0.5f..3f) errors.add("对比度必须在 0.5~3 之间")
            if (c.saturation !in 0f..3f) errors.add("饱和度必须在 0~3 之间")
            if (c.gamma !in 0.2f..3f) errors.add("伽马必须在 0.2~3 之间")
            if (c.hue !in -180f..180f) errors.add("色相必须在 -180~180 之间")
            if (c.gain !in 0f..3f) errors.add("增益必须在 0~3 之间")
        }
        // 去色带：threshold 与设置页滑杆一致为 0-1（拼滤镜时再钳制到 ffmpeg 上限），
        // range 为 ffmpeg deband 的 1-64，grain 与滑杆一致为 0-100
        ffmpeg.filters.deband?.let { d ->
            if (!d.threshold.isFinite() || d.threshold !in 0f..1f) {
                errors.add("去色带阈值必须在 0-1 之间")
            }
            if (d.range !in 1..64) {
                errors.add("去色带范围必须在 1-64 之间")
            }
            if (d.grain !in 0..100) {
                errors.add("去色带颗粒必须在 0-100 之间")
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
         * 读取浮点偏好并清洗 NaN/Infinity：旧版本或异常写入的非有限值
         * 会穿透范围比较拼出非法命令，读到时回退默认值。
         */
        private fun SharedPreferences.getFiniteFloat(key: String, default: Float): Float {
            val value = getFloat(key, default)
            return if (value.isFinite()) value else default
        }

        /** 保存前同样清洗，避免把 NaN/Infinity 写回偏好。 */
        private fun Float.finiteOr(default: Float): Float =
            if (isFinite()) this else default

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
            if (sourceFps <= AUTO_FPS_CAP) {
                return kotlin.math.floor(sourceFps + 0.5f).toInt().coerceAtLeast(1)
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
                return w.coerceAtLeast(0) to h.coerceAtLeast(0)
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
            return w.coerceAtLeast(0) to h.coerceAtLeast(0)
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
         * 从 SharedPreferences 加载配置
         */
        fun fromPrefs(prefs: SharedPreferences): AppConfig {
            val ffmpegConfig = FFmpegConfig(
                fps = prefs.getInt(KEY_FFMPEG_FPS, 15),
                resolution = prefs.getInt(KEY_FFMPEG_RESOLUTION, 480),
                useOriginalResolution = prefs.getBoolean(KEY_FFMPEG_USE_ORIGINAL_RESOLUTION, false),
                threads = prefs.getInt(KEY_FFMPEG_THREADS, 4),
                autoFpsFromSource = prefs.getBoolean(KEY_FFMPEG_AUTO_FPS, false),
                scaleAlgorithm = try {
                    FFmpegConfig.ScaleAlgorithm.valueOf(
                        prefs.getString(KEY_FFMPEG_SCALE_ALGORITHM, "ZSCALE_SPLINE36")
                            ?: "ZSCALE_SPLINE36"
                    )
                } catch (e: IllegalArgumentException) {
                    FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36
                },
                zscaleDither = try {
                    FFmpegConfig.ZscaleDither.valueOf(
                        prefs.getString(KEY_FFMPEG_ZSCALE_DITHER, "NONE") ?: "NONE"
                    )
                } catch (e: IllegalArgumentException) {
                    FFmpegConfig.ZscaleDither.NONE
                },
                aspectRatio = try {
                    FFmpegConfig.AspectRatio.valueOf(
                        prefs.getString(KEY_FFMPEG_ASPECT_RATIO, "AUTO") ?: "AUTO"
                    )
                } catch (e: IllegalArgumentException) {
                    FFmpegConfig.AspectRatio.AUTO
                },
                filters = FFmpegConfig.FilterConfig(
                    denoise = if (prefs.getBoolean(KEY_FFMPEG_DENOISE_ENABLED, false)) {
                        FFmpegConfig.DenoiseConfig(
                            lumaNoise = prefs.getFiniteFloat(KEY_FFMPEG_DENOISE_LUMA_NOISE, 0.1f),
                            chromaNoise = prefs.getFiniteFloat(KEY_FFMPEG_DENOISE_CHROMA_NOISE, 0.1f),
                            lumaThreshold = prefs.getFiniteFloat(KEY_FFMPEG_DENOISE_LUMA_THRESHOLD, 0.1f),
                            chromaThreshold = prefs.getFiniteFloat(KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD, 0.1f)
                        )
                    } else null,
                    sharpen = if (prefs.getBoolean(KEY_FFMPEG_SHARPEN_ENABLED, false)) {
                        FFmpegConfig.SharpenConfig(
                            lumaSizeX = prefs.getInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_X, 5),
                            lumaSizeY = prefs.getInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, 5),
                            lumaAmount = prefs.getFiniteFloat(KEY_FFMPEG_SHARPEN_LUMA_AMOUNT, 0.8f),
                            chromaSizeX = prefs.getInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, 3),
                            chromaSizeY = prefs.getInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y, 3),
                            chromaAmount = prefs.getFiniteFloat(KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT, 0.4f)
                        )
                    } else null,
                    deband = if (prefs.getBoolean(KEY_FFMPEG_DEBAND_ENABLED, false)) {
                        FFmpegConfig.DebandConfig(
                            threshold = prefs.getFiniteFloat(KEY_FFMPEG_DEBAND_THRESHOLD, 0.5f),
                            range = prefs.getInt(KEY_FFMPEG_DEBAND_RANGE, 10),
                            grain = prefs.getInt(KEY_FFMPEG_DEBAND_GRAIN, 0)
                        )
                    } else null,
                    colorAdjust = if (prefs.getBoolean(KEY_FFMPEG_COLOR_ADJUST_ENABLED, false)) {
                        FFmpegConfig.ColorAdjustConfig(
                            brightness = prefs.getFiniteFloat(KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS, 0f),
                            contrast = prefs.getFiniteFloat(KEY_FFMPEG_COLOR_ADJUST_CONTRAST, 1f),
                            saturation = prefs.getFiniteFloat(KEY_FFMPEG_COLOR_ADJUST_SATURATION, 1f),
                            gamma = prefs.getFiniteFloat(KEY_FFMPEG_COLOR_ADJUST_GAMMA, 1f),
                            hue = prefs.getFiniteFloat(KEY_FFMPEG_COLOR_ADJUST_HUE, 0f),
                            gain = prefs.getFiniteFloat(KEY_FFMPEG_COLOR_ADJUST_GAIN, 1f)
                        )
                    } else null,
                    gradfun = prefs.getBoolean(KEY_FFMPEG_GRADFUN_ENABLED, true),
                    gradfunStrength = prefs.getFiniteFloat(KEY_FFMPEG_GRADFUN_STRENGTH, 1.2f),
                    gradfunRadius = prefs.getInt(KEY_FFMPEG_GRADFUN_RADIUS, 10)
                ),
                cropLeft = prefs.getFiniteFloat(KEY_FFMPEG_CROP_LEFT, 0f),
                cropTop = prefs.getFiniteFloat(KEY_FFMPEG_CROP_TOP, 0f),
                cropRight = prefs.getFiniteFloat(KEY_FFMPEG_CROP_RIGHT, 1f),
                cropBottom = prefs.getFiniteFloat(KEY_FFMPEG_CROP_BOTTOM, 1f)
            )

            val gifskiConfig = GifskiConfig(
                quality = prefs.getInt(KEY_GIFSKI_QUALITY, 90),
                motionQuality = prefs.getInt(KEY_GIFSKI_MOTION_QUALITY, 100),
                repeat = prefs.getInt(KEY_GIFSKI_REPEAT, 0),
                fastMode = prefs.getBoolean(KEY_GIFSKI_FAST_MODE, false),
                lossyQuality = prefs.getInt(KEY_GIFSKI_LOSSY_QUALITY, 100),
                speed = prefs.getFiniteFloat(KEY_GIFSKI_SPEED, 1.0f)
            )

            // 裁剪坐标钳制到 0-1；顺序颠倒（右<=左或下<=上）时整组回退全幅，
            // 避免旧数据拼出负宽高的 crop 滤镜
            val cropLeft = ffmpegConfig.cropLeft.coerceIn(0f, 1f)
            val cropTop = ffmpegConfig.cropTop.coerceIn(0f, 1f)
            val cropRight = ffmpegConfig.cropRight.coerceIn(0f, 1f)
            val cropBottom = ffmpegConfig.cropBottom.coerceIn(0f, 1f)
            val sanitizedFfmpeg = if (cropRight > cropLeft && cropBottom > cropTop) {
                ffmpegConfig.copy(
                    cropLeft = cropLeft, cropTop = cropTop,
                    cropRight = cropRight, cropBottom = cropBottom
                )
            } else {
                ffmpegConfig.copy(cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f)
            }

            return AppConfig(sanitizedFfmpeg, gifskiConfig)
        }
    }

    /**
     * 保存配置到 SharedPreferences
     */
    fun toPrefs(editor: SharedPreferences.Editor) {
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
            editor.putFloat(KEY_FFMPEG_DENOISE_LUMA_NOISE, it.lumaNoise.finiteOr(0f))
            editor.putFloat(KEY_FFMPEG_DENOISE_CHROMA_NOISE, it.chromaNoise.finiteOr(0f))
            editor.putFloat(KEY_FFMPEG_DENOISE_LUMA_THRESHOLD, it.lumaThreshold.finiteOr(0f))
            editor.putFloat(KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD, it.chromaThreshold.finiteOr(0f))
        }
        
        // 保存锐化滤镜配置
        val sharpen = ffmpeg.filters.sharpen
        editor.putBoolean(KEY_FFMPEG_SHARPEN_ENABLED, sharpen != null)
        sharpen?.let {
            editor.putInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_X, it.lumaSizeX)
            editor.putInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, it.lumaSizeY)
            editor.putFloat(KEY_FFMPEG_SHARPEN_LUMA_AMOUNT, it.lumaAmount.finiteOr(0f))
            editor.putInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, it.chromaSizeX)
            editor.putInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y, it.chromaSizeY)
            editor.putFloat(KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT, it.chromaAmount.finiteOr(0f))
        }
        
        // 保存去色带滤镜配置
        val deband = ffmpeg.filters.deband
        editor.putBoolean(KEY_FFMPEG_DEBAND_ENABLED, deband != null)
        deband?.let {
            editor.putFloat(KEY_FFMPEG_DEBAND_THRESHOLD, it.threshold.finiteOr(0.5f))
            editor.putInt(KEY_FFMPEG_DEBAND_RANGE, it.range)
            editor.putInt(KEY_FFMPEG_DEBAND_GRAIN, it.grain)
        }
        
        // 保存调色滤镜配置
        val colorAdjust = ffmpeg.filters.colorAdjust
        editor.putBoolean(KEY_FFMPEG_COLOR_ADJUST_ENABLED, colorAdjust != null)
        colorAdjust?.let {
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS, it.brightness.finiteOr(0f))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_CONTRAST, it.contrast.finiteOr(1f))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_SATURATION, it.saturation.finiteOr(1f))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_GAMMA, it.gamma.finiteOr(1f))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_HUE, it.hue.finiteOr(0f))
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_GAIN, it.gain.finiteOr(1f))
        }
        
        editor.putBoolean(KEY_FFMPEG_GRADFUN_ENABLED, ffmpeg.filters.gradfun)
        editor.putFloat(KEY_FFMPEG_GRADFUN_STRENGTH, ffmpeg.filters.gradfunStrength.finiteOr(1.2f))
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
        editor.putFloat(KEY_GIFSKI_SPEED, gifski.speed.finiteOr(1f))
    }
}