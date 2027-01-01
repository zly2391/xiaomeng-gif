package com.example.gifconverter.config

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AppConfig prefs 往返测试（重构阶段1 安全网）：手写假 SharedPreferences，
 * 不引入 Robolectric。钉住 fromPrefs/toPrefs 的键名、默认值、越界钳制与
 * 滤镜开关与子参数分离语义、降噪旧量程迁移、裁剪不持久化。
 */
class AppConfigPrefsTest {

    /** 内存版 SharedPreferences：Editor 先缓冲，apply/commit 才落入 map（与真机一致） */
    private class FakeSharedPreferences : SharedPreferences {
        val map = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)

        override fun getString(key: String?, defValue: String?): String? {
            val value = map[key] ?: return defValue
            return value as String
        }

        override fun getStringSet(
            key: String?,
            defValues: MutableSet<String>?
        ): MutableSet<String>? {
            val value = map[key] ?: return defValues
            @Suppress("UNCHECKED_CAST")
            return value as MutableSet<String>
        }

        override fun getInt(key: String?, defValue: Int): Int {
            val value = map[key] ?: return defValue
            return value as Int
        }

        override fun getLong(key: String?, defValue: Long): Long {
            val value = map[key] ?: return defValue
            return value as Long
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            val value = map[key] ?: return defValue
            return value as Float
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            val value = map[key] ?: return defValue
            return value as Boolean
        }

        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(
                key: String?,
                value: String?
            ): SharedPreferences.Editor = apply { pending[key!!] = value }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?
            ): SharedPreferences.Editor = apply { pending[key!!] = values }

            override fun putInt(
                key: String?,
                value: Int
            ): SharedPreferences.Editor = apply { pending[key!!] = value }

            override fun putLong(
                key: String?,
                value: Long
            ): SharedPreferences.Editor = apply { pending[key!!] = value }

            override fun putFloat(
                key: String?,
                value: Float
            ): SharedPreferences.Editor = apply { pending[key!!] = value }

            override fun putBoolean(
                key: String?,
                value: Boolean
            ): SharedPreferences.Editor = apply { pending[key!!] = value }

            override fun remove(key: String?): SharedPreferences.Editor =
                apply { pending[key!!] = null }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                flush()
                return true
            }

            override fun apply() = flush()

            private fun flush() {
                if (clearAll) map.clear()
                for ((key, value) in pending) {
                    if (value == null) map.remove(key) else map[key] = value
                }
                pending.clear()
                clearAll = false
            }
        }
    }

    private fun roundTrip(config: AppConfig): Pair<AppConfig, FakeSharedPreferences> {
        val prefs = FakeSharedPreferences()
        // toPrefs 只填 Editor，须 apply 才落盘（与真机调用方一致）
        val editor = prefs.edit()
        config.toPrefs(editor)
        editor.apply()
        return AppConfig.fromPrefs(prefs) to prefs
    }

    @Test
    fun emptyPrefsYieldDefaultConfig() {
        assertEquals(AppConfig(), AppConfig.fromPrefs(FakeSharedPreferences()))
    }

    @Test
    fun fullCustomConfigRoundTripsExactly() {
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                fps = 24, resolution = 720, useOriginalResolution = true,
                threads = 8,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE64,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION,
                autoFpsFromSource = true,
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(2.5f, 3f, 4.5f, 5f),
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(7, 9, 1.2f, 5, 3, 0.6f),
                    debandEnabled = true,
                    deband = AppConfig.FFmpegConfig.DebandConfig(0.35f, 15, 30),
                    colorAdjustEnabled = true,
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(
                        brightness = 0.1f, contrast = 1.2f, saturation = 1.3f,
                        gamma = 1.1f, hue = -30f, gain = 1.1f
                    ),
                    gradfun = false, gradfunStrength = 3.5f, gradfunRadius = 20
                ),
                aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16
            ),
            gifski = AppConfig.GifskiConfig(
                quality = 85, motionQuality = 75, repeat = 3,
                fastMode = true, lossyQuality = 60, speed = 1.5f
            )
        )
        val (restored, _) = roundTrip(config)
        assertEquals(config, restored)
    }

    @Test
    fun disabledFiltersWriteEnabledAndParameterKeys() {
        // 关闭保存时子参数一并落盘，重进再开恢复（不再变默认）
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(
                        5f, 4f, 6f, 4.5f
                    ),
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(
                        7, 7, 1f, 5, 5, 0.4f
                    ),
                    deband = AppConfig.FFmpegConfig.DebandConfig(0.25f, 8, 10),
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(
                        brightness = 0.05f, hue = 20f
                    )
                )
            )
        )
        val (restored, prefs) = roundTrip(config)
        assertEquals(config, restored)
        assertFalse(restored.ffmpeg.filters.denoiseEnabled)
        assertEquals(false, prefs.map["ffmpeg_denoise_enabled"])
        assertEquals(false, prefs.map["ffmpeg_sharpen_enabled"])
        assertEquals(false, prefs.map["ffmpeg_deband_enabled"])
        assertEquals(false, prefs.map["ffmpeg_color_adjust_enabled"])
        assertEquals(5f, prefs.map["ffmpeg_denoise_luma_noise"])
        assertEquals(20f, prefs.map["ffmpeg_color_adjust_hue"])
        assertEquals(2, prefs.map["ffmpeg_denoise_scale_version"])
    }

    @Test
    fun defaultConfigWritesExactKeySet() {
        val (_, prefs) = roundTrip(AppConfig())
        assertEquals(
            setOf(
                "ffmpeg_fps", "ffmpeg_resolution", "ffmpeg_use_original_resolution",
                "ffmpeg_threads", "ffmpeg_auto_fps_from_source",
                "ffmpeg_scale_algorithm", "ffmpeg_zscale_dither", "ffmpeg_aspect_ratio",
                "ffmpeg_denoise_scale_version", "ffmpeg_denoise_enabled",
                "ffmpeg_denoise_luma_noise", "ffmpeg_denoise_chroma_noise",
                "ffmpeg_denoise_luma_threshold", "ffmpeg_denoise_chroma_threshold",
                "ffmpeg_sharpen_enabled", "ffmpeg_sharpen_luma_size_x",
                "ffmpeg_sharpen_luma_size_y", "ffmpeg_sharpen_luma_amount",
                "ffmpeg_sharpen_chroma_size_x", "ffmpeg_sharpen_chroma_size_y",
                "ffmpeg_sharpen_chroma_amount",
                "ffmpeg_deband_enabled", "ffmpeg_deband_threshold",
                "ffmpeg_deband_range", "ffmpeg_deband_grain",
                "ffmpeg_color_adjust_enabled", "ffmpeg_color_adjust_brightness",
                "ffmpeg_color_adjust_contrast", "ffmpeg_color_adjust_saturation",
                "ffmpeg_color_adjust_gamma", "ffmpeg_color_adjust_hue",
                "ffmpeg_color_adjust_gain",
                "ffmpeg_gradfun_enabled", "ffmpeg_gradfun_strength",
                "ffmpeg_gradfun_radius",
                "gifski_quality", "gifski_motion_quality", "gifski_repeat",
                "gifski_fast_mode", "gifski_lossy_quality", "gifski_speed"
            ),
            prefs.map.keys
        )
        // 枚举按 name 持久化（改名即破坏旧设置，此断言钉住）
        assertEquals("ZSCALE_SPLINE36", prefs.map["ffmpeg_scale_algorithm"])
        assertEquals("NONE", prefs.map["ffmpeg_zscale_dither"])
        assertEquals("AUTO", prefs.map["ffmpeg_aspect_ratio"])
    }

    @Test
    fun allFiltersEnabledWritesParameterKeys() {
        val config = AppConfig(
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
        val (_, prefs) = roundTrip(config)
        // 开关与子参数全写：共 41 键（裁剪四坐标不落盘）
        assertEquals(41, prefs.map.size)
        assertEquals(true, prefs.map["ffmpeg_denoise_enabled"])
        assertEquals(2f, prefs.map["ffmpeg_denoise_luma_noise"])
        assertEquals(5, prefs.map["ffmpeg_sharpen_luma_size_x"])
        assertEquals(0.5f, prefs.map["ffmpeg_deband_threshold"])
        assertEquals(0.02f, prefs.map["ffmpeg_color_adjust_brightness"])
    }

    @Test
    fun legacyOutOfRangeValuesClampedOnLoad() {
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_fps"] = 60
        prefs.map["ffmpeg_resolution"] = 4096
        prefs.map["ffmpeg_threads"] = 32
        prefs.map["gifski_quality"] = 10
        prefs.map["gifski_motion_quality"] = 200
        prefs.map["gifski_repeat"] = -1
        prefs.map["gifski_lossy_quality"] = 55
        prefs.map["gifski_speed"] = 10f
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(30, config.ffmpeg.fps)
        assertEquals(1080, config.ffmpeg.resolution)
        assertEquals(8, config.ffmpeg.threads)
        assertEquals(30, config.gifski.quality)
        assertEquals(100, config.gifski.motionQuality)
        assertEquals(0, config.gifski.repeat)
        // lossy 步长 5：55 本就在格点上保留
        assertEquals(55, config.gifski.lossyQuality)
        assertEquals(3f, config.gifski.speed)
    }

    @Test
    fun offStepValuesAlignedToSliderGridOnLoad() {
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_resolution"] = 270
        prefs.map["gifski_speed"] = 1.54f
        prefs.map["ffmpeg_gradfun_strength"] = 1.26f
        val config = AppConfig.fromPrefs(prefs)
        // 分辨率 240 起步长 40：270→280
        assertEquals(280, config.ffmpeg.resolution)
        assertEquals(1.5f, config.gifski.speed)
        assertEquals(1.3f, config.ffmpeg.filters.gradfunStrength)
    }

    @Test
    fun unknownEnumNamesFallBackToDefaults() {
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_scale_algorithm"] = "ZSCALE_REMOVED"
        prefs.map["ffmpeg_zscale_dither"] = ""
        prefs.map["ffmpeg_aspect_ratio"] = "21:9"
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            config.ffmpeg.scaleAlgorithm
        )
        assertEquals(
            AppConfig.FFmpegConfig.ZscaleDither.NONE,
            config.ffmpeg.zscaleDither
        )
        assertEquals(
            AppConfig.FFmpegConfig.AspectRatio.AUTO,
            config.ffmpeg.aspectRatio
        )
    }

    @Test
    fun nonFiniteFloatsFallBackToDefaultsOnLoad() {
        val prefs = FakeSharedPreferences()
        prefs.map["gifski_speed"] = Float.NaN
        prefs.map["ffmpeg_crop_left"] = Float.POSITIVE_INFINITY
        prefs.map["ffmpeg_gradfun_strength"] = Float.NaN
        prefs.map["ffmpeg_denoise_enabled"] = true
        prefs.map["ffmpeg_denoise_luma_noise"] = Float.NaN
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(1f, config.gifski.speed)
        assertEquals(0f, config.ffmpeg.cropLeft)
        assertEquals(1.2f, config.ffmpeg.filters.gradfunStrength)
        assertEquals(2f, config.ffmpeg.filters.denoise.lumaSpatial)
    }

    @Test
    fun legacyCropKeysInPrefsAreIgnored() {
        // 裁剪四坐标不再持久化：旧键不读（恒全幅等编辑页回传）、
        // 保存不写新键、旧键原样留着忽略不报错
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_crop_left"] = 0.8f
        prefs.map["ffmpeg_crop_right"] = 0.2f
        prefs.map["ffmpeg_crop_top"] = 0.1f
        prefs.map["ffmpeg_crop_bottom"] = 0.9f
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(0f, config.ffmpeg.cropLeft)
        assertEquals(0f, config.ffmpeg.cropTop)
        assertEquals(1f, config.ffmpeg.cropRight)
        assertEquals(1f, config.ffmpeg.cropBottom)
        val cropped = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                cropLeft = 0.1f, cropTop = 0.2f,
                cropRight = 0.9f, cropBottom = 0.8f
            )
        )
        val (restored, written) = roundTrip(cropped)
        assertEquals(0f, restored.ffmpeg.cropLeft)
        assertEquals(1f, restored.ffmpeg.cropRight)
        assertFalse(written.map.keys.any { it.startsWith("ffmpeg_crop_") })
        assertFalse(AppConfig.allPrefsKeys.any { it.startsWith("ffmpeg_crop_") })
    }

    @Test
    fun staleFilterParamsRestoredWhileDisabled() {
        // 旧版关闭保存后残留的参数键读回保留，重新开启恢复原参数；
        // 降噪旧值 0.9 按旧量程迁移为空间强度 9.0
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_denoise_enabled"] = false
        prefs.map["ffmpeg_denoise_luma_noise"] = 0.9f
        prefs.map["ffmpeg_sharpen_enabled"] = false
        prefs.map["ffmpeg_sharpen_luma_amount"] = 1.5f
        val config = AppConfig.fromPrefs(prefs)
        assertFalse(config.ffmpeg.filters.denoiseEnabled)
        assertEquals(9f, config.ffmpeg.filters.denoise.lumaSpatial, 0f)
        assertEquals(1.5f, config.ffmpeg.filters.sharpen.lumaAmount, 0f)
        val editor = prefs.edit()
        config.toPrefs(editor)
        editor.apply()
        assertEquals(9f, prefs.map["ffmpeg_denoise_luma_noise"])
        assertEquals(2, prefs.map["ffmpeg_denoise_scale_version"])
    }

    @Test
    fun legacyDenoiseScaleMigratesProportionally() {
        // 旧量程 0-1（默认 0.1）无版本标记：按相对位置等比映射，
        // 空间 ×10、时域 ×15，老用户效果不失效不突变
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_denoise_enabled"] = true
        prefs.map["ffmpeg_denoise_luma_noise"] = 0.1f
        prefs.map["ffmpeg_denoise_chroma_noise"] = 0.5f
        prefs.map["ffmpeg_denoise_luma_threshold"] = 0.1f
        prefs.map["ffmpeg_denoise_chroma_threshold"] = 1f
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(1f, config.ffmpeg.filters.denoise.lumaSpatial, 0f)
        assertEquals(5f, config.ffmpeg.filters.denoise.chromaSpatial, 0f)
        assertEquals(1.5f, config.ffmpeg.filters.denoise.lumaTemporal, 0f)
        assertEquals(15f, config.ffmpeg.filters.denoise.chromaTemporal, 0f)
        // 未保存前重复加载映射一致（prefs 仍是旧值）
        assertEquals(config, AppConfig.fromPrefs(prefs))
        // 保存后写新量程+标记，再读不二次放大
        val editor = prefs.edit()
        config.toPrefs(editor)
        editor.apply()
        assertEquals(1f, prefs.map["ffmpeg_denoise_luma_noise"])
        assertEquals(config, AppConfig.fromPrefs(prefs))
    }

    @Test
    fun newDenoiseScaleNotRemigrated() {
        // 已有版本标记：≤1 的新量程小值原样读，不被误放大
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_denoise_scale_version"] = 2
        prefs.map["ffmpeg_denoise_enabled"] = true
        prefs.map["ffmpeg_denoise_luma_noise"] = 0.5f
        prefs.map["ffmpeg_denoise_luma_threshold"] = 1f
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(0.5f, config.ffmpeg.filters.denoise.lumaSpatial, 0f)
        assertEquals(1f, config.ffmpeg.filters.denoise.lumaTemporal, 0f)
        // 无标记但值 >1 不可能是旧滑杆值，按新量程原样读
        val prefs2 = FakeSharedPreferences()
        prefs2.map["ffmpeg_denoise_luma_noise"] = 4f
        assertEquals(
            4f, AppConfig.fromPrefs(prefs2).ffmpeg.filters.denoise.lumaSpatial, 0f
        )
        // 无参数键（新装/从未开过降噪）走新默认值，不迁移
        val fresh = AppConfig.fromPrefs(FakeSharedPreferences())
        assertEquals(2f, fresh.ffmpeg.filters.denoise.lumaSpatial, 0f)
        assertEquals(3f, fresh.ffmpeg.filters.denoise.lumaTemporal, 0f)
    }

    @Test
    fun legacyDebandThresholdAboveHalfClampsOnLoad() {
        // 旧滑杆 0.6-1.0 死区值读入钳到 FFmpeg 上限 0.5
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_deband_enabled"] = true
        prefs.map["ffmpeg_deband_threshold"] = 0.8f
        assertEquals(
            0.5f, AppConfig.fromPrefs(prefs).ffmpeg.filters.deband.threshold, 0f
        )
        prefs.map["ffmpeg_deband_threshold"] = 1f
        assertEquals(
            0.5f, AppConfig.fromPrefs(prefs).ffmpeg.filters.deband.threshold, 0f
        )
    }

    @Test
    fun toPrefsDoesNotPersistUntilApply() {
        val prefs = FakeSharedPreferences()
        val editor = prefs.edit()
        AppConfig(ffmpeg = AppConfig.FFmpegConfig(fps = 24)).toPrefs(editor)
        // 未 apply 前 prefs 仍为空，调用方负责落盘
        assertTrue(prefs.map.isEmpty())
        editor.apply()
        assertEquals(24, prefs.map["ffmpeg_fps"])
    }

    @Test
    fun typeMismatchInPrefsNoLongerThrowsClassCast() {
        // 阶段4 已修（原特征测试钉的是抛 ClassCastException 的现状）：
        // 异类型值安全转型/回退默认，读入永不崩
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_fps"] = "20"
        prefs.map["ffmpeg_threads"] = "not-a-number"
        prefs.map["gifski_speed"] = 2
        prefs.map["gifski_fast_mode"] = "true"
        prefs.map["ffmpeg_scale_algorithm"] = 42
        prefs.map["ffmpeg_denoise_enabled"] = "yes"
        val config = AppConfig.fromPrefs(prefs)
        assertEquals(20, config.ffmpeg.fps)
        assertEquals(4, config.ffmpeg.threads)
        assertEquals(2f, config.gifski.speed)
        assertEquals(true, config.gifski.fastMode)
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            config.ffmpeg.scaleAlgorithm
        )
        assertFalse(config.ffmpeg.filters.denoiseEnabled)
    }

    @Test
    fun gradfunDisabledStillRoundTripsParameters() {
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    gradfun = false, gradfunStrength = 5f, gradfunRadius = 24
                )
            )
        )
        val (restored, prefs) = roundTrip(config)
        assertEquals(config, restored)
        assertEquals(false, prefs.map["ffmpeg_gradfun_enabled"])
        assertEquals(5f, prefs.map["ffmpeg_gradfun_strength"])
    }

    @Test
    fun prefsAndStateCodecAgree() {
        // prefs 与 onSaveInstanceState 编解码两条通路结果一致，
        // 阶段4 改造任一条都不能让两边漂移
        val config = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                fps = 20, resolution = 640,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS,
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig()
                )
            ),
            gifski = AppConfig.GifskiConfig(quality = 95, speed = 0.8f)
        )
        val (fromPrefs, _) = roundTrip(config)
        val fromState = AppConfig.decodeState(AppConfig.encodeState(config))
        assertEquals(fromPrefs, fromState)
        assertEquals(config, fromState)
    }

    @Test
    fun everyScaleAlgorithmAndDitherRoundTripsByName() {
        for (algorithm in AppConfig.FFmpegConfig.ScaleAlgorithm.values()) {
            val config = AppConfig(
                ffmpeg = AppConfig.FFmpegConfig(scaleAlgorithm = algorithm)
            )
            val (restored, prefs) = roundTrip(config)
            assertEquals(algorithm.name, prefs.map["ffmpeg_scale_algorithm"])
            assertEquals(algorithm, restored.ffmpeg.scaleAlgorithm)
        }
        for (dither in AppConfig.FFmpegConfig.ZscaleDither.values()) {
            val config = AppConfig(
                ffmpeg = AppConfig.FFmpegConfig(zscaleDither = dither)
            )
            val (restored, _) = roundTrip(config)
            assertEquals(dither, restored.ffmpeg.zscaleDither)
        }
        for (ratio in AppConfig.FFmpegConfig.AspectRatio.values()) {
            val config = AppConfig(
                ffmpeg = AppConfig.FFmpegConfig(aspectRatio = ratio)
            )
            val (restored, _) = roundTrip(config)
            assertEquals(ratio, restored.ffmpeg.aspectRatio)
        }
    }
}
