package com.example.gifconverter.settings

import com.example.gifconverter.R
import com.example.gifconverter.config.AppConfig

/**
 * 设置页全部数值参数表（29 个滑杆）与参数预设（阶段4 表驱动）。
 *
 * 范围/步长/默认值与改造前滑杆布局、AppConfig.sanitized/validate、
 * 数字输入对话框逐项一致；prefs 键名、预设数值、页面版面不变。
 * 表项顺序与旧 validate 报错顺序一致。
 */
object SettingsParams {

    private fun AppConfig.withFilters(
        transform: (AppConfig.FFmpegConfig.FilterConfig) -> AppConfig.FFmpegConfig.FilterConfig
    ): AppConfig = copy(ffmpeg = ffmpeg.copy(filters = transform(ffmpeg.filters)))

    val specs: List<ParamSpec> = listOf(
        ParamSpec(
            key = "fps", title = "输入帧率",
            sliderId = R.id.slider_fps, valueId = R.id.tv_fps_value,
            min = 5f, max = 30f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 15f, errorMessage = "帧率必须在 5-30 之间",
            read = { it.ffmpeg.fps.toFloat() },
            write = { c, v -> c.copy(ffmpeg = c.ffmpeg.copy(fps = v.toInt())) },
            // 手动调整帧率即退出极致画质的自动帧率
            userWrite = { c, v ->
                c.copy(ffmpeg = c.ffmpeg.copy(fps = v.toInt(), autoFpsFromSource = false))
            }
        ),
        ParamSpec(
            key = "resolution", title = "输入最大输出宽度", label = "最大输出宽度",
            sliderId = R.id.slider_resolution, valueId = R.id.tv_resolution_value,
            min = 240f, max = 1080f, step = 40f, decimals = 0, isInteger = true,
            defaultValue = 480f, errorMessage = "最大输出宽度必须在 240-1080 之间",
            read = { it.ffmpeg.resolution.toFloat() },
            write = { c, v -> c.copy(ffmpeg = c.ffmpeg.copy(resolution = v.toInt())) }
        ),
        ParamSpec(
            key = "threads", title = "输入处理线程数", label = "处理线程数",
            sliderId = R.id.slider_threads, valueId = R.id.tv_threads_value,
            min = 1f, max = 8f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 4f, errorMessage = "处理线程数必须在 1-8 之间",
            read = { it.ffmpeg.threads.toFloat() },
            write = { c, v -> c.copy(ffmpeg = c.ffmpeg.copy(threads = v.toInt())) }
        ),
        ParamSpec(
            key = "quality", title = "输入质量", label = "Gifski 质量",
            sliderId = R.id.slider_gifski_quality, valueId = R.id.tv_gifski_quality_value,
            // 下限放开到 30：小体积可更极致，低档画质明显崩坏
            // （设置页注脚提示）；小体积预设仍 70，不跟随下探
            min = 30f, max = 100f, step = 5f, decimals = 0, isInteger = true,
            defaultValue = 90f, errorMessage = "Gifski 质量必须在 30-100 之间",
            read = { it.gifski.quality.toFloat() },
            write = { c, v -> c.copy(gifski = c.gifski.copy(quality = v.toInt())) }
        ),
        ParamSpec(
            key = "motionQuality", title = "输入运动质量",
            sliderId = R.id.slider_motion_quality, valueId = R.id.tv_motion_quality_value,
            min = 50f, max = 100f, step = 5f, decimals = 0, isInteger = true,
            defaultValue = 100f, errorMessage = "Gifski 运动质量必须在 50-100 之间",
            read = { it.gifski.motionQuality.toFloat() },
            write = { c, v -> c.copy(gifski = c.gifski.copy(motionQuality = v.toInt())) }
        ),
        ParamSpec(
            key = "repeat", title = "输入循环次数",
            sliderId = R.id.slider_repeat, valueId = R.id.tv_repeat_value,
            min = 0f, max = 10f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 0f, errorMessage = "循环次数必须在 0-10 之间",
            formatOverride = { v -> if (v.toInt() == 0) "无限" else "${v.toInt()}" },
            read = { it.gifski.repeat.toFloat() },
            write = { c, v -> c.copy(gifski = c.gifski.copy(repeat = v.toInt())) }
        ),
        ParamSpec(
            key = "lossyQuality", title = "输入有损压缩质量（越低体积越小）",
            label = "有损压缩质量",
            sliderId = R.id.slider_lossy, valueId = R.id.tv_lossy_value,
            // 步长 10 细化到 5：体积/画质可更细调（旧值均为 10 的
            // 倍数，仍在新步长格点上，无迁移问题）
            min = 0f, max = 100f, step = 5f, decimals = 0, isInteger = true,
            defaultValue = 100f, errorMessage = "有损压缩质量必须在 0-100 之间",
            read = { it.gifski.lossyQuality.toFloat() },
            write = { c, v -> c.copy(gifski = c.gifski.copy(lossyQuality = v.toInt())) }
        ),
        ParamSpec(
            key = "speed", title = "播放速度",
            sliderId = R.id.slider_speed, valueId = R.id.tv_speed_value,
            min = 0.5f, max = 3f, step = 0.1f, decimals = 1, isInteger = false,
            defaultValue = 1f, errorMessage = "播放速度必须在 0.5x-3x 之间",
            suffix = "x",
            read = { it.gifski.speed },
            write = { c, v -> c.copy(gifski = c.gifski.copy(speed = v)) }
        ),
        // gradfun 参数常驻配置；validate 仅在开启时校验（旧口径）
        ParamSpec(
            key = "gradfunStrength", title = "渐变修复·强度",
            sliderId = R.id.slider_gradfun_strength, valueId = R.id.tv_gradfun_strength_value,
            min = 0.6f, max = 16f, step = 0.1f, decimals = 1, isInteger = false,
            defaultValue = 1.2f, errorMessage = "渐变修复强度必须在 0.6-16 之间",
            group = ParamGroup.GRADFUN,
            validateWhen = { it.ffmpeg.filters.gradfun },
            read = { it.ffmpeg.filters.gradfunStrength },
            write = { c, v -> c.withFilters { it.copy(gradfunStrength = v) } }
        ),
        ParamSpec(
            key = "gradfunRadius", title = "渐变修复·半径",
            sliderId = R.id.slider_gradfun_radius, valueId = R.id.tv_gradfun_radius_value,
            min = 8f, max = 32f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 10f, errorMessage = "渐变修复半径必须在 8-32 之间",
            group = ParamGroup.GRADFUN,
            validateWhen = { it.ffmpeg.filters.gradfun },
            read = { it.ffmpeg.filters.gradfunRadius.toFloat() },
            write = { c, v -> c.withFilters { it.copy(gradfunRadius = v.toInt()) } }
        ),
        // 降噪 hqdn3d：空间强度 0-10、时域强度 0-15（FFmpeg 默认
        // 4/3/6/4.5，默认取约一半温和值）；旧 0-1 量程 prefs 迁移
        // 见 AppConfig.fromPrefs。0 表示该通道近乎关闭（命令层映射
        // 0.01，避开 hqdn3d 把 0 当默认推导的语义）
        ParamSpec(
            key = "denoiseLumaSpatial", title = "降噪·亮度空间强度",
            sliderId = R.id.slider_denoise_luma_spatial,
            valueId = R.id.tv_denoise_luma_spatial_value,
            min = 0f, max = 10f, step = 0.5f, decimals = 1, isInteger = false,
            defaultValue = 2f, errorMessage = "降噪空间强度必须在 0-10 之间",
            group = ParamGroup.DENOISE,
            validateWhen = { it.ffmpeg.filters.denoiseEnabled },
            read = { it.ffmpeg.filters.denoise.lumaSpatial },
            write = { c, v ->
                c.withFilters {
                    it.copy(denoise = it.denoise.copy(lumaSpatial = v))
                }
            }
        ),
        ParamSpec(
            key = "denoiseChromaSpatial", title = "降噪·色度空间强度",
            sliderId = R.id.slider_denoise_chroma_spatial,
            valueId = R.id.tv_denoise_chroma_spatial_value,
            min = 0f, max = 10f, step = 0.5f, decimals = 1, isInteger = false,
            defaultValue = 1.5f, errorMessage = "降噪空间强度必须在 0-10 之间",
            group = ParamGroup.DENOISE,
            validateWhen = { it.ffmpeg.filters.denoiseEnabled },
            read = { it.ffmpeg.filters.denoise.chromaSpatial },
            write = { c, v ->
                c.withFilters {
                    it.copy(denoise = it.denoise.copy(chromaSpatial = v))
                }
            }
        ),
        ParamSpec(
            key = "denoiseLumaTemporal", title = "降噪·亮度时域强度",
            sliderId = R.id.slider_denoise_luma_temporal,
            valueId = R.id.tv_denoise_luma_temporal_value,
            min = 0f, max = 15f, step = 0.5f, decimals = 1, isInteger = false,
            defaultValue = 3f, errorMessage = "降噪时域强度必须在 0-15 之间",
            group = ParamGroup.DENOISE,
            validateWhen = { it.ffmpeg.filters.denoiseEnabled },
            read = { it.ffmpeg.filters.denoise.lumaTemporal },
            write = { c, v ->
                c.withFilters {
                    it.copy(denoise = it.denoise.copy(lumaTemporal = v))
                }
            }
        ),
        ParamSpec(
            key = "denoiseChromaTemporal", title = "降噪·色度时域强度",
            sliderId = R.id.slider_denoise_chroma_temporal,
            valueId = R.id.tv_denoise_chroma_temporal_value,
            min = 0f, max = 15f, step = 0.5f, decimals = 1, isInteger = false,
            defaultValue = 2.5f, errorMessage = "降噪时域强度必须在 0-15 之间",
            group = ParamGroup.DENOISE,
            validateWhen = { it.ffmpeg.filters.denoiseEnabled },
            read = { it.ffmpeg.filters.denoise.chromaTemporal },
            write = { c, v ->
                c.withFilters {
                    it.copy(denoise = it.denoise.copy(chromaTemporal = v))
                }
            }
        ),
        // 锐化：尺寸 3-11 奇数（步长 2），强度 0-2
        ParamSpec(
            key = "sharpenLumaSizeX", title = "锐化·亮度矩阵大小X",
            sliderId = R.id.slider_sharpen_luma_size_x,
            valueId = R.id.tv_sharpen_luma_size_x_value,
            min = 3f, max = 11f, step = 2f, decimals = 0, isInteger = true,
            defaultValue = 5f, errorMessage = "锐化尺寸必须是 3-11 之间的奇数",
            group = ParamGroup.SHARPEN, validateAligned = true,
            validateWhen = { it.ffmpeg.filters.sharpenEnabled },
            read = { it.ffmpeg.filters.sharpen.lumaSizeX.toFloat() },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        sharpen = it.sharpen.copy(lumaSizeX = v.toInt())
                    )
                }
            }
        ),
        ParamSpec(
            key = "sharpenLumaSizeY", title = "锐化·亮度矩阵大小Y",
            sliderId = R.id.slider_sharpen_luma_size_y,
            valueId = R.id.tv_sharpen_luma_size_y_value,
            min = 3f, max = 11f, step = 2f, decimals = 0, isInteger = true,
            defaultValue = 5f, errorMessage = "锐化尺寸必须是 3-11 之间的奇数",
            group = ParamGroup.SHARPEN, validateAligned = true,
            validateWhen = { it.ffmpeg.filters.sharpenEnabled },
            read = { it.ffmpeg.filters.sharpen.lumaSizeY.toFloat() },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        sharpen = it.sharpen.copy(lumaSizeY = v.toInt())
                    )
                }
            }
        ),
        ParamSpec(
            key = "sharpenChromaSizeX", title = "锐化·色度矩阵大小X",
            sliderId = R.id.slider_sharpen_chroma_size_x,
            valueId = R.id.tv_sharpen_chroma_size_x_value,
            min = 3f, max = 11f, step = 2f, decimals = 0, isInteger = true,
            defaultValue = 3f, errorMessage = "锐化尺寸必须是 3-11 之间的奇数",
            group = ParamGroup.SHARPEN, validateAligned = true,
            validateWhen = { it.ffmpeg.filters.sharpenEnabled },
            read = { it.ffmpeg.filters.sharpen.chromaSizeX.toFloat() },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        sharpen = it.sharpen.copy(chromaSizeX = v.toInt())
                    )
                }
            }
        ),
        ParamSpec(
            key = "sharpenChromaSizeY", title = "锐化·色度矩阵大小Y",
            sliderId = R.id.slider_sharpen_chroma_size_y,
            valueId = R.id.tv_sharpen_chroma_size_y_value,
            min = 3f, max = 11f, step = 2f, decimals = 0, isInteger = true,
            defaultValue = 3f, errorMessage = "锐化尺寸必须是 3-11 之间的奇数",
            group = ParamGroup.SHARPEN, validateAligned = true,
            validateWhen = { it.ffmpeg.filters.sharpenEnabled },
            read = { it.ffmpeg.filters.sharpen.chromaSizeY.toFloat() },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        sharpen = it.sharpen.copy(chromaSizeY = v.toInt())
                    )
                }
            }
        ),
        ParamSpec(
            key = "sharpenLumaAmount", title = "锐化·亮度强度",
            sliderId = R.id.slider_sharpen_luma_amount,
            valueId = R.id.tv_sharpen_luma_amount_value,
            min = 0f, max = 2f, step = 0.1f, decimals = 1, isInteger = false,
            defaultValue = 0.5f, errorMessage = "锐化强度必须在 0-2 之间",
            group = ParamGroup.SHARPEN,
            validateWhen = { it.ffmpeg.filters.sharpenEnabled },
            read = { it.ffmpeg.filters.sharpen.lumaAmount },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        sharpen = it.sharpen.copy(lumaAmount = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "sharpenChromaAmount", title = "锐化·色度强度",
            sliderId = R.id.slider_sharpen_chroma_amount,
            valueId = R.id.tv_sharpen_chroma_amount_value,
            min = 0f, max = 2f, step = 0.1f, decimals = 1, isInteger = false,
            defaultValue = 0.2f, errorMessage = "锐化强度必须在 0-2 之间",
            group = ParamGroup.SHARPEN,
            validateWhen = { it.ffmpeg.filters.sharpenEnabled },
            read = { it.ffmpeg.filters.sharpen.chromaAmount },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        sharpen = it.sharpen.copy(chromaAmount = v)
                    )
                }
            }
        ),
        // 色彩调整
        ParamSpec(
            key = "brightness", title = "调色·亮度",
            sliderId = R.id.slider_brightness, valueId = R.id.tv_brightness_value,
            min = -1f, max = 1f, step = 0.01f, decimals = 2, isInteger = false,
            defaultValue = 0.02f, errorMessage = "亮度必须在 -1~1 之间",
            group = ParamGroup.COLOR_ADJUST,
            validateWhen = { it.ffmpeg.filters.colorAdjustEnabled },
            read = { it.ffmpeg.filters.colorAdjust.brightness },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        colorAdjust = it.colorAdjust.copy(brightness = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "contrast", title = "调色·对比度",
            sliderId = R.id.slider_contrast, valueId = R.id.tv_contrast_value,
            min = 0f, max = 3f, step = 0.01f, decimals = 2, isInteger = false,
            defaultValue = 1.08f, errorMessage = "对比度必须在 0~3 之间",
            group = ParamGroup.COLOR_ADJUST,
            validateWhen = { it.ffmpeg.filters.colorAdjustEnabled },
            read = { it.ffmpeg.filters.colorAdjust.contrast },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        colorAdjust = it.colorAdjust.copy(contrast = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "saturation", title = "调色·饱和度",
            sliderId = R.id.slider_saturation, valueId = R.id.tv_saturation_value,
            min = 0f, max = 3f, step = 0.01f, decimals = 2, isInteger = false,
            defaultValue = 1.1f, errorMessage = "饱和度必须在 0~3 之间",
            group = ParamGroup.COLOR_ADJUST,
            validateWhen = { it.ffmpeg.filters.colorAdjustEnabled },
            read = { it.ffmpeg.filters.colorAdjust.saturation },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        colorAdjust = it.colorAdjust.copy(saturation = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "gamma", title = "调色·伽马",
            sliderId = R.id.slider_gamma, valueId = R.id.tv_gamma_value,
            min = 0.1f, max = 3f, step = 0.01f, decimals = 2, isInteger = false,
            defaultValue = 1.02f, errorMessage = "伽马必须在 0.1~3 之间",
            group = ParamGroup.COLOR_ADJUST,
            validateWhen = { it.ffmpeg.filters.colorAdjustEnabled },
            read = { it.ffmpeg.filters.colorAdjust.gamma },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        colorAdjust = it.colorAdjust.copy(gamma = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "hue", title = "调色·色调",
            sliderId = R.id.slider_hue, valueId = R.id.tv_hue_value,
            min = -180f, max = 180f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 0f, errorMessage = "色相必须在 -180~180 之间",
            group = ParamGroup.COLOR_ADJUST,
            validateWhen = { it.ffmpeg.filters.colorAdjustEnabled },
            read = { it.ffmpeg.filters.colorAdjust.hue },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        colorAdjust = it.colorAdjust.copy(hue = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "gain", title = "调色·增益",
            sliderId = R.id.slider_gain, valueId = R.id.tv_gain_value,
            min = 0f, max = 3f, step = 0.01f, decimals = 2, isInteger = false,
            defaultValue = 1f, errorMessage = "增益必须在 0~3 之间",
            group = ParamGroup.COLOR_ADJUST,
            validateWhen = { it.ffmpeg.filters.colorAdjustEnabled },
            read = { it.ffmpeg.filters.colorAdjust.gain },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        colorAdjust = it.colorAdjust.copy(gain = v)
                    )
                }
            }
        ),
        // 去色带
        ParamSpec(
            key = "debandThreshold", title = "去色带·阈值", label = "去色带阈值",
            sliderId = R.id.slider_deband_threshold,
            valueId = R.id.tv_deband_threshold_value,
            // FFmpeg deband 阈值硬上限 0.5：滑杆范围与之对齐，
            // 不再有 0.6-1.0 死区（旧 prefs 超限值读入钳到 0.5）
            min = 0f, max = 0.5f, step = 0.05f, decimals = 2, isInteger = false,
            defaultValue = 0.5f, errorMessage = "去色带阈值必须在 0-0.5 之间",
            group = ParamGroup.DEBAND,
            validateWhen = { it.ffmpeg.filters.debandEnabled },
            read = { it.ffmpeg.filters.deband.threshold },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        deband = it.deband.copy(threshold = v)
                    )
                }
            }
        ),
        ParamSpec(
            key = "debandRange", title = "去色带·范围", label = "去色带范围",
            sliderId = R.id.slider_deband_range, valueId = R.id.tv_deband_range_value,
            min = 1f, max = 20f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 10f, errorMessage = "去色带范围必须在 1-20 之间",
            group = ParamGroup.DEBAND,
            validateWhen = { it.ffmpeg.filters.debandEnabled },
            read = { it.ffmpeg.filters.deband.range.toFloat() },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        deband = it.deband.copy(range = v.toInt())
                    )
                }
            }
        ),
        ParamSpec(
            key = "debandGrain", title = "去色带·颗粒", label = "去色带颗粒",
            sliderId = R.id.slider_deband_grain, valueId = R.id.tv_deband_grain_value,
            min = 0f, max = 100f, step = 1f, decimals = 0, isInteger = true,
            defaultValue = 0f, errorMessage = "去色带颗粒必须在 0-100 之间",
            group = ParamGroup.DEBAND,
            validateWhen = { it.ffmpeg.filters.debandEnabled },
            read = { it.ffmpeg.filters.deband.grain.toFloat() },
            write = { c, v ->
                c.withFilters {
                    it.copy(
                        deband = it.deband.copy(grain = v.toInt())
                    )
                }
            }
        )
    )

    fun spec(key: String): ParamSpec = specs.first { it.key == key }

    /**
     * 保存/旋转前把滑杆当前位置同步进配置（纯函数）：滤镜关闭时
     * 子参数常驻，滑杆显示值照常写回保留（enabled 不动，不擅自
     * 开启）；帧率未变时保留自动帧率，变了才退出，避免误清
     * 极致画质预设。结果经 sanitized 钳制对齐。
     */
    fun syncSliders(config: AppConfig, values: Map<String, Float>): AppConfig {
        var result = config
        for (spec in specs) {
            val value = values[spec.key] ?: continue
            result = if (spec.key == "fps") {
                result.copy(
                    ffmpeg = result.ffmpeg.copy(
                        fps = value.toInt(),
                        autoFpsFromSource = result.ffmpeg.autoFpsFromSource &&
                            value.toInt() == result.ffmpeg.fps
                    )
                )
            } else {
                spec.write(result, value)
            }
        }
        return result.sanitized()
    }

    /** 参数预设：一键套用常用组合，仍需点击保存生效；不含滤镜/速度/循环等参数。 */
    data class PresetSpec(
        val key: String,
        val buttonId: Int,
        val fps: Int,
        val resolution: Int,
        val quality: Int,
        val motionQuality: Int,
        val lossyQuality: Int,
        val fastMode: Boolean,
        val scaleAlgorithm: AppConfig.FFmpegConfig.ScaleAlgorithm,
        val zscaleDither: AppConfig.FFmpegConfig.ZscaleDither,
        val autoFpsFromSource: Boolean = false
    ) {
        fun applyTo(config: AppConfig): AppConfig = config.copy(
            ffmpeg = config.ffmpeg.copy(
                fps = fps,
                resolution = resolution,
                // 预设宽度须真正生效：套用即关原分辨率，否则宽度
                // 被原分辨率覆盖、高亮也对不上（见 matches）
                useOriginalResolution = false,
                scaleAlgorithm = scaleAlgorithm,
                zscaleDither = zscaleDither,
                autoFpsFromSource = autoFpsFromSource
            ),
            gifski = config.gifski.copy(
                quality = quality,
                motionQuality = motionQuality,
                lossyQuality = lossyQuality,
                fastMode = fastMode
            )
        )

        /**
         * 当前配置是否正好等于本预设（预设高亮判定；只比预设覆盖的
         * 字段）。原分辨率开启时宽度失效，高亮必须熄灭不误导。
         */
        fun matches(config: AppConfig): Boolean =
            !config.ffmpeg.useOriginalResolution &&
                config.ffmpeg.fps == fps &&
                config.ffmpeg.resolution == resolution &&
                config.ffmpeg.scaleAlgorithm == scaleAlgorithm &&
                config.ffmpeg.zscaleDither == zscaleDither &&
                config.ffmpeg.autoFpsFromSource == autoFpsFromSource &&
                config.gifski.quality == quality &&
                config.gifski.motionQuality == motionQuality &&
                config.gifski.lossyQuality == lossyQuality &&
                config.gifski.fastMode == fastMode
    }

    // 预设数值：标准档缩放升 spline36 与默认配置对齐（保默认画质，
    // 新装/重置即高亮标准；spline16 仍可手动选）；小体积质量保持
    // 70 不随质量下限下探到 30（低档崩坏，极致小体积手动调）
    val presets: List<PresetSpec> = listOf(
        PresetSpec(
            key = "small", buttonId = R.id.btn_preset_small,
            fps = 10, resolution = 240, quality = 70, motionQuality = 70,
            lossyQuality = 70, fastMode = true,
            scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR,
            zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.NONE
        ),
        PresetSpec(
            key = "standard", buttonId = R.id.btn_preset_standard,
            fps = 15, resolution = 480, quality = 90, motionQuality = 100,
            lossyQuality = 100, fastMode = false,
            scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.NONE
        ),
        PresetSpec(
            key = "high", buttonId = R.id.btn_preset_high,
            fps = 24, resolution = 720, quality = 100, motionQuality = 100,
            lossyQuality = 100, fastMode = false,
            scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ORDERED
        ),
        // 极致画质：zscale spline36 + 640 宽 + Gifski 全满，
        // 帧率转换时按源整除选取（上限 24），fps=15 只是占位/回退
        PresetSpec(
            key = "ultimate", buttonId = R.id.btn_preset_ultimate,
            fps = 15, resolution = 640, quality = 100, motionQuality = 100,
            lossyQuality = 100, fastMode = false,
            scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION,
            autoFpsFromSource = true
        )
    )
}
