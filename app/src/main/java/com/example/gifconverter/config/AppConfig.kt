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
        val scaleAlgorithm: ScaleAlgorithm = ScaleAlgorithm.LANCZOS,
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
        enum class ScaleAlgorithm(val filterName: String) {
            LANCZOS("lanczos"),
            SPLINE("spline"),
            BICUBIC("bicubic"),
            GAUSS("gauss"),
            SINC("sinc"),
            BILINEAR("bilinear"),
            AREA("area"),
            NEAREST("neighbor")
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
            errors.add("分辨率必须在 100-4096 之间")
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
        if (gifski.speed < 0.5f || gifski.speed > 3f) {
            errors.add("播放速度必须在 0.5x-3x 之间")
        }
        if (ffmpeg.filters.gradfun) {
            if (ffmpeg.filters.gradfunStrength < 0.51f || ffmpeg.filters.gradfunStrength > 16f) {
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
        // 帧率与速度相乘后不超过 GIF 支持的 50fps
        if (ffmpeg.fps * gifski.speed > 50f) {
            errors.add("帧率 × 播放速度 不能超过 50fps（GIF 上限），请降低帧率或速度")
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
        private const val KEY_FFMPEG_SCALE_ALGORITHM = "ffmpeg_scale_algorithm"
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
         * 从 SharedPreferences 加载配置
         */
        fun fromPrefs(prefs: SharedPreferences): AppConfig {
            val ffmpegConfig = FFmpegConfig(
                fps = prefs.getInt(KEY_FFMPEG_FPS, 15),
                resolution = prefs.getInt(KEY_FFMPEG_RESOLUTION, 480),
                useOriginalResolution = prefs.getBoolean(KEY_FFMPEG_USE_ORIGINAL_RESOLUTION, false),
                threads = prefs.getInt(KEY_FFMPEG_THREADS, 4),
                scaleAlgorithm = try {
                    FFmpegConfig.ScaleAlgorithm.valueOf(
                        prefs.getString(KEY_FFMPEG_SCALE_ALGORITHM, "LANCZOS") ?: "LANCZOS"
                    )
                } catch (e: IllegalArgumentException) {
                    FFmpegConfig.ScaleAlgorithm.LANCZOS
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
                            lumaNoise = prefs.getFloat(KEY_FFMPEG_DENOISE_LUMA_NOISE, 0.1f),
                            chromaNoise = prefs.getFloat(KEY_FFMPEG_DENOISE_CHROMA_NOISE, 0.1f),
                            lumaThreshold = prefs.getFloat(KEY_FFMPEG_DENOISE_LUMA_THRESHOLD, 0.1f),
                            chromaThreshold = prefs.getFloat(KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD, 0.1f)
                        )
                    } else null,
                    sharpen = if (prefs.getBoolean(KEY_FFMPEG_SHARPEN_ENABLED, false)) {
                        FFmpegConfig.SharpenConfig(
                            lumaSizeX = prefs.getInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_X, 5),
                            lumaSizeY = prefs.getInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, 5),
                            lumaAmount = prefs.getFloat(KEY_FFMPEG_SHARPEN_LUMA_AMOUNT, 0.8f),
                            chromaSizeX = prefs.getInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, 3),
                            chromaSizeY = prefs.getInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y, 3),
                            chromaAmount = prefs.getFloat(KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT, 0.4f)
                        )
                    } else null,
                    deband = if (prefs.getBoolean(KEY_FFMPEG_DEBAND_ENABLED, false)) {
                        FFmpegConfig.DebandConfig(
                            threshold = prefs.getFloat(KEY_FFMPEG_DEBAND_THRESHOLD, 0.5f),
                            range = prefs.getInt(KEY_FFMPEG_DEBAND_RANGE, 10),
                            grain = prefs.getInt(KEY_FFMPEG_DEBAND_GRAIN, 0)
                        )
                    } else null,
                    colorAdjust = if (prefs.getBoolean(KEY_FFMPEG_COLOR_ADJUST_ENABLED, false)) {
                        FFmpegConfig.ColorAdjustConfig(
                            brightness = prefs.getFloat(KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS, 0f),
                            contrast = prefs.getFloat(KEY_FFMPEG_COLOR_ADJUST_CONTRAST, 1f),
                            saturation = prefs.getFloat(KEY_FFMPEG_COLOR_ADJUST_SATURATION, 1f),
                            gamma = prefs.getFloat(KEY_FFMPEG_COLOR_ADJUST_GAMMA, 1f),
                            hue = prefs.getFloat(KEY_FFMPEG_COLOR_ADJUST_HUE, 0f),
                            gain = prefs.getFloat(KEY_FFMPEG_COLOR_ADJUST_GAIN, 1f)
                        )
                    } else null,
                    gradfun = prefs.getBoolean(KEY_FFMPEG_GRADFUN_ENABLED, true),
                    gradfunStrength = prefs.getFloat(KEY_FFMPEG_GRADFUN_STRENGTH, 1.2f),
                    gradfunRadius = prefs.getInt(KEY_FFMPEG_GRADFUN_RADIUS, 10)
                ),
                cropLeft = prefs.getFloat(KEY_FFMPEG_CROP_LEFT, 0f),
                cropTop = prefs.getFloat(KEY_FFMPEG_CROP_TOP, 0f),
                cropRight = prefs.getFloat(KEY_FFMPEG_CROP_RIGHT, 1f),
                cropBottom = prefs.getFloat(KEY_FFMPEG_CROP_BOTTOM, 1f)
            )

            val gifskiConfig = GifskiConfig(
                quality = prefs.getInt(KEY_GIFSKI_QUALITY, 90),
                motionQuality = prefs.getInt(KEY_GIFSKI_MOTION_QUALITY, 100),
                repeat = prefs.getInt(KEY_GIFSKI_REPEAT, 0),
                fastMode = prefs.getBoolean(KEY_GIFSKI_FAST_MODE, false),
                lossyQuality = prefs.getInt(KEY_GIFSKI_LOSSY_QUALITY, 100),
                speed = prefs.getFloat(KEY_GIFSKI_SPEED, 1.0f)
            )

            return AppConfig(ffmpegConfig, gifskiConfig)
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
        editor.putString(KEY_FFMPEG_SCALE_ALGORITHM, ffmpeg.scaleAlgorithm.name)
        editor.putString(KEY_FFMPEG_ASPECT_RATIO, ffmpeg.aspectRatio.name)
        
        // 保存降噪滤镜配置
        val denoise = ffmpeg.filters.denoise
        editor.putBoolean(KEY_FFMPEG_DENOISE_ENABLED, denoise != null)
        denoise?.let {
            editor.putFloat(KEY_FFMPEG_DENOISE_LUMA_NOISE, it.lumaNoise)
            editor.putFloat(KEY_FFMPEG_DENOISE_CHROMA_NOISE, it.chromaNoise)
            editor.putFloat(KEY_FFMPEG_DENOISE_LUMA_THRESHOLD, it.lumaThreshold)
            editor.putFloat(KEY_FFMPEG_DENOISE_CHROMA_THRESHOLD, it.chromaThreshold)
        }
        
        // 保存锐化滤镜配置
        val sharpen = ffmpeg.filters.sharpen
        editor.putBoolean(KEY_FFMPEG_SHARPEN_ENABLED, sharpen != null)
        sharpen?.let {
            editor.putInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_X, it.lumaSizeX)
            editor.putInt(KEY_FFMPEG_SHARPEN_LUMA_SIZE_Y, it.lumaSizeY)
            editor.putFloat(KEY_FFMPEG_SHARPEN_LUMA_AMOUNT, it.lumaAmount)
            editor.putInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_X, it.chromaSizeX)
            editor.putInt(KEY_FFMPEG_SHARPEN_CHROMA_SIZE_Y, it.chromaSizeY)
            editor.putFloat(KEY_FFMPEG_SHARPEN_CHROMA_AMOUNT, it.chromaAmount)
        }
        
        // 保存去色带滤镜配置
        val deband = ffmpeg.filters.deband
        editor.putBoolean(KEY_FFMPEG_DEBAND_ENABLED, deband != null)
        deband?.let {
            editor.putFloat(KEY_FFMPEG_DEBAND_THRESHOLD, it.threshold)
            editor.putInt(KEY_FFMPEG_DEBAND_RANGE, it.range)
            editor.putInt(KEY_FFMPEG_DEBAND_GRAIN, it.grain)
        }
        
        // 保存调色滤镜配置
        val colorAdjust = ffmpeg.filters.colorAdjust
        editor.putBoolean(KEY_FFMPEG_COLOR_ADJUST_ENABLED, colorAdjust != null)
        colorAdjust?.let {
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_BRIGHTNESS, it.brightness)
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_CONTRAST, it.contrast)
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_SATURATION, it.saturation)
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_GAMMA, it.gamma)
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_HUE, it.hue)
            editor.putFloat(KEY_FFMPEG_COLOR_ADJUST_GAIN, it.gain)
        }
        
        editor.putBoolean(KEY_FFMPEG_GRADFUN_ENABLED, ffmpeg.filters.gradfun)
        editor.putFloat(KEY_FFMPEG_GRADFUN_STRENGTH, ffmpeg.filters.gradfunStrength)
        editor.putInt(KEY_FFMPEG_GRADFUN_RADIUS, ffmpeg.filters.gradfunRadius)
        editor.putFloat(KEY_FFMPEG_CROP_LEFT, ffmpeg.cropLeft)
        editor.putFloat(KEY_FFMPEG_CROP_TOP, ffmpeg.cropTop)
        editor.putFloat(KEY_FFMPEG_CROP_RIGHT, ffmpeg.cropRight)
        editor.putFloat(KEY_FFMPEG_CROP_BOTTOM, ffmpeg.cropBottom)

        // 保存 Gifski 配置
        editor.putInt(KEY_GIFSKI_QUALITY, gifski.quality)
        editor.putInt(KEY_GIFSKI_MOTION_QUALITY, gifski.motionQuality)
        editor.putInt(KEY_GIFSKI_REPEAT, gifski.repeat)
        editor.putBoolean(KEY_GIFSKI_FAST_MODE, gifski.fastMode)
        editor.putInt(KEY_GIFSKI_LOSSY_QUALITY, gifski.lossyQuality)
        editor.putFloat(KEY_GIFSKI_SPEED, gifski.speed)
    }
}