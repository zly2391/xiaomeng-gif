package com.example.gifconverter.settings

import com.example.gifconverter.config.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 参数表完整性测试（重构阶段4）：29 个滑杆参数的范围/步长/格式化往返、
 * sanitized/validate 与表一致、预设落在表范围内、滑杆同步口径。
 */
class SettingsParamsTest {

    private val specs = SettingsParams.specs

    /** 全部滤镜开启的配置 */
    private fun allFiltersConfig() = AppConfig(
        ffmpeg = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
                denoiseEnabled = true,
                denoise = AppConfig.FFmpegConfig.DenoiseConfig(),
                sharpenEnabled = true,
                sharpen = AppConfig.FFmpegConfig.SharpenConfig(),
                debandEnabled = true,
                deband = AppConfig.FFmpegConfig.DebandConfig(),
                colorAdjustEnabled = true,
                colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig()
            )
        )
    )

    @Test
    fun tableHas29UniqueParams() {
        assertEquals(29, specs.size)
        assertEquals(29, specs.map { it.key }.toSet().size)
        // sliderId/valueId 唯一性由布局 aapt 编译保证（JVM 单测里 R 值不可靠，不在此断言）
    }

    @Test
    fun everyRangeStepAndDefaultIsSane() {
        for (spec in specs) {
            assertTrue(spec.key, spec.min < spec.max)
            assertTrue(spec.key, spec.step > 0f)
            // (max-min) 须为步长整数倍，滑杆两端都可达
            val steps = (spec.max - spec.min) / spec.step
            assertEquals(spec.key, steps.toInt().toFloat(), steps, 0.001f)
            assertTrue(spec.key, spec.defaultValue in spec.min..spec.max)
            assertEquals(spec.key, spec.defaultValue, spec.align(spec.defaultValue), 0.0001f)
        }
    }

    @Test
    fun defaultsMatchDataClassDefaults() {
        val config = allFiltersConfig()
        for (spec in specs) {
            assertEquals(spec.key, spec.defaultValue, spec.read(config)!!, 0.0001f)
        }
    }

    @Test
    fun alignClampsAndAlignsEveryParam() {
        for (spec in specs) {
            assertEquals(spec.key, spec.min, spec.align(spec.min - 1000f), 0.0001f)
            assertEquals(spec.key, spec.max, spec.align(spec.max + 1000f), 0.0001f)
            // 非有限值一律回退默认值（sanitized 旧口径），不钳到端点
            assertEquals(spec.key, spec.defaultValue, spec.align(Float.NaN), 0.0001f)
            assertEquals(
                spec.key, spec.defaultValue, spec.align(Float.POSITIVE_INFINITY), 0.0001f
            )
            assertEquals(
                spec.key, spec.defaultValue, spec.align(Float.NEGATIVE_INFINITY), 0.0001f
            )
        }
    }

    @Test
    fun historicalCrashValuesAlignSafely() {
        // 锐化尺寸输入 10/11、有损质量 55 等历史崩溃值
        val sharpen = SettingsParams.spec("sharpenLumaSizeX")
        assertEquals(11f, sharpen.align(10f), 0f)
        assertEquals(11f, sharpen.align(11f), 0f)
        assertEquals(55f, SettingsParams.spec("lossyQuality").align(57f), 0f)
        assertEquals(280f, SettingsParams.spec("resolution").align(270f), 0f)
    }

    @Test
    fun formatRoundTripsThroughDialogText() {
        for (spec in specs) {
            for (value in listOf(spec.min, spec.defaultValue, spec.max)) {
                val text = spec.formatForDialog(value)
                assertEquals(
                    "${spec.key} $text", spec.align(value), spec.parseInput(text)!!, 0.0001f
                )
            }
        }
    }

    @Test
    fun formatUsesDotDecimalAndSpecialCases() {
        assertEquals("1.5x", SettingsParams.spec("speed").format(1.5f))
        assertEquals("无限", SettingsParams.spec("repeat").format(0f))
        assertEquals("3", SettingsParams.spec("repeat").format(3f))
        assertEquals("0.10", SettingsParams.spec("brightness").format(0.1f))
        assertEquals("-30", SettingsParams.spec("hue").format(-30f))
        assertEquals("15", SettingsParams.spec("fps").format(15f))
    }

    @Test
    fun parseInputAcceptsCommaDecimalAndRejectsGarbage() {
        val speed = SettingsParams.spec("speed")
        assertEquals(1.5f, speed.parseInput("1,5")!!, 0.0001f)
        assertEquals(1.5f, speed.parseInput(" 1.5 ")!!, 0.0001f)
        assertNull(speed.parseInput(""))
        assertNull(speed.parseInput("abc"))
        assertNull(speed.parseInput("NaN"))
        assertNull(speed.parseInput("Infinity"))
        // 越界输入钳制对齐而非报错（旧对话框口径）
        assertEquals(3f, speed.parseInput("99")!!, 0f)
    }

    @Test
    fun writeThenReadRoundTripsEveryParam() {
        var config = allFiltersConfig()
        for (spec in specs) {
            val target = spec.align(spec.min + spec.step)
            config = spec.write(config, target)
            assertEquals(spec.key, target, spec.read(config)!!, 0.0001f)
        }
    }

    @Test
    fun disabledFilterParamsRetainedAndWriteKeepsDisabled() {
        // 开关与参数分离：关闭时 read 返回保留值，write 只改参数不开启
        val config = AppConfig()
        val denoiseSpecs = specs.filter { it.group == ParamGroup.DENOISE }
        assertEquals(4, denoiseSpecs.size)
        for (spec in denoiseSpecs) {
            assertEquals(spec.key, spec.defaultValue, spec.read(config)!!, 0f)
        }
        val written = denoiseSpecs[0].write(config, 4f)
        assertEquals(4f, written.ffmpeg.filters.denoise.lumaSpatial, 0f)
        assertFalse(written.ffmpeg.filters.denoiseEnabled)
        // 其余字段保留默认，不串扰
        assertEquals(1.5f, written.ffmpeg.filters.denoise.chromaSpatial, 0f)
    }

    @Test
    fun sanitizedAlignsEveryParamToTable() {
        var config = allFiltersConfig()
        for (spec in specs) {
            config = spec.write(config, spec.max + 1000f)
        }
        val sanitized = config.sanitized()
        for (spec in specs) {
            assertEquals(spec.key, spec.max, spec.read(sanitized)!!, 0.0001f)
        }
        var low = allFiltersConfig()
        for (spec in specs) {
            low = spec.write(low, spec.min - 1000f)
        }
        val sanitizedLow = low.sanitized()
        for (spec in specs) {
            assertEquals(spec.key, spec.min, spec.read(sanitizedLow)!!, 0.0001f)
        }
    }

    @Test
    fun sanitizedKeepsDisabledFiltersOffAndAutoFps() {
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(autoFpsFromSource = true)
        ).sanitized()
        assertFalse(config.ffmpeg.filters.denoiseEnabled)
        assertFalse(config.ffmpeg.filters.sharpenEnabled)
        assertTrue(config.ffmpeg.autoFpsFromSource)
    }

    @Test
    fun validateRejectsOutOfRangeEveryParam() {
        for (spec in specs) {
            val config = spec.write(allFiltersConfig(), spec.max + spec.step)
            assertFalse(spec.key, config.isValid())
            assertTrue(spec.key, spec.errorMessage in config.validate())
        }
    }

    @Test
    fun validateAcceptsBoundaryValuesEveryParam() {
        for (spec in specs) {
            // 速度取上限时帧率须低，避免 fps×speed 组合校验干扰
            val base = allFiltersConfig().copy(
                ffmpeg = allFiltersConfig().ffmpeg.copy(fps = 5)
            )
            assertTrue(spec.key, spec.write(base, spec.min).isValid())
            assertTrue(spec.key, spec.write(base, spec.max).isValid())
        }
    }

    @Test
    fun validateSharpenSizesMustBeOddButAmountsNeedNotAlign() {
        val even = SettingsParams.spec("sharpenLumaSizeX")
            .write(allFiltersConfig(), 10f)
        assertFalse(even.isValid())
        val offStepAmount = SettingsParams.spec("sharpenLumaAmount")
            .write(allFiltersConfig(), 0.15f)
        assertTrue(offStepAmount.isValid())
    }

    @Test
    fun validateGradfunOnlyWhenEnabled() {
        val disabled = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    gradfun = false, gradfunStrength = 99f, gradfunRadius = 99
                )
            )
        )
        assertTrue(disabled.isValid())
        val enabled = disabled.copy(
            ffmpeg = disabled.ffmpeg.copy(
                filters = disabled.ffmpeg.filters.copy(gradfun = true)
            )
        )
        assertFalse(enabled.isValid())
    }

    @Test
    fun validateDedupesSharedGroupMessages() {
        var config = allFiltersConfig()
        // 空间两参同文案、时域两参同文案，各只报一次
        for (spec in specs.filter { it.group == ParamGroup.DENOISE }) {
            config = spec.write(config, spec.max + spec.step)
        }
        assertEquals(
            1, config.validate().count { it == "降噪空间强度必须在 0-10 之间" }
        )
        assertEquals(
            1, config.validate().count { it == "降噪时域强度必须在 0-15 之间" }
        )
    }

    @Test
    fun validateIgnoresDisabledFilterParams() {
        // 关闭态保留参数越界不报错（sanitized 会清洗），开启才校验
        var config = AppConfig()
        for (spec in specs.filter { it.group != ParamGroup.NONE }) {
            config = spec.write(config, spec.max + spec.step)
        }
        config = config.copy(
            ffmpeg = config.ffmpeg.copy(
                filters = config.ffmpeg.filters.copy(gradfun = false)
            )
        )
        assertTrue(config.isValid())
    }

    @Test
    fun denoiseAndDebandRangesMatchFfmpegScale() {
        // hqdn3d 空间 0-10/时域 0-15，默认温和有效值
        assertEquals(10f, SettingsParams.spec("denoiseLumaSpatial").max, 0f)
        assertEquals(2f, SettingsParams.spec("denoiseLumaSpatial").defaultValue, 0f)
        assertEquals(15f, SettingsParams.spec("denoiseLumaTemporal").max, 0f)
        assertEquals(3f, SettingsParams.spec("denoiseLumaTemporal").defaultValue, 0f)
        // deband 阈值对齐 FFmpeg 硬上限 0.5，无死区
        val deband = SettingsParams.spec("debandThreshold")
        assertEquals(0.5f, deband.max, 0f)
        assertEquals(0.5f, deband.align(0.8f), 0f)
        assertEquals(0.5f, deband.align(1f), 0f)
    }

    @Test
    fun presetsFallInsideTableRanges() {
        for (preset in SettingsParams.presets) {
            val config = preset.applyTo(allFiltersConfig())
            for (spec in specs) {
                val value = spec.read(config) ?: continue
                assertTrue("${preset.key}/${spec.key}", spec.isInRange(value))
                assertEquals(
                    "${preset.key}/${spec.key}", value, spec.align(value), 0.0001f
                )
            }
            assertTrue(preset.key, config.isValid())
            assertTrue(preset.key, preset.matches(config))
        }
    }

    @Test
    fun presetMatchBreaksOnCoveredFieldChangeOnly() {
        val ultimate = SettingsParams.presets.first { it.key == "ultimate" }
        val config = ultimate.applyTo(AppConfig())
        assertTrue(ultimate.matches(config))
        // 预设未覆盖字段（速度）变化不影响高亮判定
        assertTrue(
            ultimate.matches(config.copy(gifski = config.gifski.copy(speed = 2f)))
        )
        // 覆盖字段变化即不再匹配
        assertFalse(
            ultimate.matches(config.copy(gifski = config.gifski.copy(quality = 90)))
        )
        assertFalse(
            ultimate.matches(
                config.copy(
                    ffmpeg = config.ffmpeg.copy(autoFpsFromSource = false)
                )
            )
        )
    }

    @Test
    fun fpsUserWriteClearsAutoFpsButPlainWriteKeepsIt() {
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(fps = 15, autoFpsFromSource = true)
        )
        val fps = SettingsParams.spec("fps")
        assertTrue(fps.write(config, 15f).ffmpeg.autoFpsFromSource)
        assertFalse(fps.userWrite(config, 20f).ffmpeg.autoFpsFromSource)
        assertEquals(20, fps.userWrite(config, 20f).ffmpeg.fps)
    }

    @Test
    fun syncSlidersWritesRetainedParamsWithoutEnablingFilters() {
        val values = specs.associate { it.key to it.align(it.min + it.step) }
        val synced = SettingsParams.syncSliders(AppConfig(), values)
        // 常驻参数已同步
        assertEquals(6, synced.ffmpeg.fps)
        assertEquals(280, synced.ffmpeg.resolution)
        // 关闭的滤镜子参数同步保留，但不被滑杆显示值擅自开启
        assertFalse(synced.ffmpeg.filters.denoiseEnabled)
        assertFalse(synced.ffmpeg.filters.sharpenEnabled)
        assertFalse(synced.ffmpeg.filters.debandEnabled)
        assertFalse(synced.ffmpeg.filters.colorAdjustEnabled)
        assertEquals(0.5f, synced.ffmpeg.filters.denoise.lumaSpatial, 0f)
        assertEquals(0.05f, synced.ffmpeg.filters.deband.threshold, 0.0001f)
        // gradfun 参数常驻，照常同步
        assertEquals(0.7f, synced.ffmpeg.filters.gradfunStrength, 0.0001f)
    }

    @Test
    fun syncSlidersPreservesAutoFpsOnlyWhenFpsUnchanged() {
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(fps = 15, autoFpsFromSource = true)
        )
        val unchanged = SettingsParams.syncSliders(config, mapOf("fps" to 15f))
        assertTrue(unchanged.ffmpeg.autoFpsFromSource)
        val changed = SettingsParams.syncSliders(config, mapOf("fps" to 20f))
        assertFalse(changed.ffmpeg.autoFpsFromSource)
        assertEquals(20, changed.ffmpeg.fps)
    }

    @Test
    fun groupSizesMatchFilterLayout() {
        assertEquals(8, specs.count { it.group == ParamGroup.NONE })
        assertEquals(4, specs.count { it.group == ParamGroup.DENOISE })
        assertEquals(6, specs.count { it.group == ParamGroup.SHARPEN })
        assertEquals(3, specs.count { it.group == ParamGroup.DEBAND })
        assertEquals(6, specs.count { it.group == ParamGroup.COLOR_ADJUST })
        assertEquals(2, specs.count { it.group == ParamGroup.GRADFUN })
    }
    @Test
    fun numberInputDetailedReportsClampAndStep() {
        val speed = SettingsParams.spec("speed")
        assertEquals("范围 0.5-3，步长 0.1", speed.rangeHint())
        val over = speed.parseInputDetailed("99")!!
        assertEquals(3f, over.value, 0f)
        assertTrue(over.outOfRange)
        assertTrue(speed.clampedNotice(over)!!.contains("已调整为 3.0x"))
        val under = speed.parseInputDetailed("-5")!!
        assertEquals(0.5f, under.value, 0f)
        assertTrue(under.outOfRange)
        val stepped = speed.parseInputDetailed("1.26")!!
        assertTrue(stepped.stepAdjusted)
        assertTrue(speed.clampedNotice(stepped)!!.contains("按步长"))
        val exact = speed.parseInputDetailed("1.5")!!
        assertFalse(exact.outOfRange)
        assertFalse(exact.stepAdjusted)
        assertNull(speed.clampedNotice(exact))
        assertNull(speed.parseInputDetailed("abc"))
    }

    @Test
    fun qualityFloorAndLossyStepRefined() {
        val quality = SettingsParams.spec("quality")
        assertEquals(30f, quality.min, 0f)
        assertEquals(30f, quality.align(10f), 0f)
        val lossy = SettingsParams.spec("lossyQuality")
        assertEquals(5f, lossy.step, 0f)
        assertEquals(55f, lossy.align(55f), 0f)
        // 小体积预设不随下限下探
        assertEquals(
            70, SettingsParams.presets.first { it.key == "small" }.quality
        )
    }

    @Test
    fun defaultConfigMatchesStandardPreset() {
        val standard = SettingsParams.presets.first { it.key == "standard" }
        assertTrue(standard.matches(AppConfig()))
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            standard.scaleAlgorithm
        )
    }

    @Test
    fun presetApplyExactSnapshotAllPresets() {
        // applyTo 绑定快照：改预设表数值此处即漂移报警
        data class Expected(
            val fps: Int, val res: Int, val q: Int, val motion: Int,
            val lossy: Int, val fast: Boolean,
            val algo: AppConfig.FFmpegConfig.ScaleAlgorithm,
            val dither: AppConfig.FFmpegConfig.ZscaleDither,
            val autoFps: Boolean
        )
        val expected = mapOf(
            "small" to Expected(
                10, 240, 70, 70, 70, true,
                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR,
                AppConfig.FFmpegConfig.ZscaleDither.NONE, false
            ),
            "standard" to Expected(
                15, 480, 90, 100, 100, false,
                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                AppConfig.FFmpegConfig.ZscaleDither.NONE, false
            ),
            "high" to Expected(
                24, 720, 100, 100, 100, false,
                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                AppConfig.FFmpegConfig.ZscaleDither.ORDERED, false
            ),
            "ultimate" to Expected(
                15, 640, 100, 100, 100, false,
                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION, true
            )
        )
        assertEquals(expected.keys, SettingsParams.presets.map { it.key }.toSet())
        for (preset in SettingsParams.presets) {
            val e = expected.getValue(preset.key)
            // 从原分辨率开的配置套用：应关原分辨率且高亮对上
            val applied = preset.applyTo(
                AppConfig(
                    ffmpeg = AppConfig.FFmpegConfig(
                        useOriginalResolution = true
                    )
                )
            )
            assertEquals(preset.key, e.fps, applied.ffmpeg.fps)
            assertEquals(preset.key, e.res, applied.ffmpeg.resolution)
            assertFalse(preset.key, applied.ffmpeg.useOriginalResolution)
            assertEquals(preset.key, e.algo, applied.ffmpeg.scaleAlgorithm)
            assertEquals(preset.key, e.dither, applied.ffmpeg.zscaleDither)
            assertEquals(preset.key, e.autoFps, applied.ffmpeg.autoFpsFromSource)
            assertEquals(preset.key, e.q, applied.gifski.quality)
            assertEquals(preset.key, e.motion, applied.gifski.motionQuality)
            assertEquals(preset.key, e.lossy, applied.gifski.lossyQuality)
            assertEquals(preset.key, e.fast, applied.gifski.fastMode)
            assertTrue(preset.key, preset.matches(applied))
        }
    }

    @Test
    fun presetHighlightExtinguishesOnOriginalResolution() {
        for (preset in SettingsParams.presets) {
            val applied = preset.applyTo(AppConfig())
            assertTrue(preset.key, preset.matches(applied))
            val original = applied.copy(
                ffmpeg = applied.ffmpeg.copy(useOriginalResolution = true)
            )
            assertFalse(preset.key, preset.matches(original))
        }
    }
}
