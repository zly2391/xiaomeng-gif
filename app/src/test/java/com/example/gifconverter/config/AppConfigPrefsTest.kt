package com.example.gifconverter.config

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AppConfig prefs 往返测试（重构阶段1 安全网）：手写假 SharedPreferences，
 * 不引入 Robolectric。钉住 fromPrefs/toPrefs 的键名、默认值、越界钳制与
 * 滤镜开关语义，阶段4 设置页表驱动改造时以此证明持久化格式不变。
 * 断言的是当前真实行为（特征测试），现状瑕疵只记录不修。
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
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(0.2f, 0.3f, 0.4f, 0.5f),
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(7, 9, 1.2f, 5, 3, 0.6f),
                    deband = AppConfig.FFmpegConfig.DebandConfig(0.7f, 15, 30),
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(
                        brightness = 0.1f, contrast = 1.2f, saturation = 1.3f,
                        gamma = 1.1f, hue = -30f, gain = 1.1f
                    ),
                    gradfun = false, gradfunStrength = 3.5f, gradfunRadius = 20
                ),
                aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16,
                cropLeft = 0.1f, cropTop = 0.2f, cropRight = 0.9f, cropBottom = 0.8f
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
    fun disabledFiltersStayNullAndWriteOnlyEnabledKeys() {
        val (restored, prefs) = roundTrip(AppConfig())
        assertNull(restored.ffmpeg.filters.denoise)
        assertNull(restored.ffmpeg.filters.sharpen)
        assertNull(restored.ffmpeg.filters.deband)
        assertNull(restored.ffmpeg.filters.colorAdjust)
        assertEquals(false, prefs.map["ffmpeg_denoise_enabled"])
        assertEquals(false, prefs.map["ffmpeg_sharpen_enabled"])
        assertEquals(false, prefs.map["ffmpeg_deband_enabled"])
        assertEquals(false, prefs.map["ffmpeg_color_adjust_enabled"])
        // 关闭时不写参数键
        assertFalse(prefs.map.containsKey("ffmpeg_denoise_luma_noise"))
        assertFalse(prefs.map.containsKey("ffmpeg_color_adjust_hue"))
    }

    @Test
    fun defaultConfigWritesExactKeySet() {
        val (_, prefs) = roundTrip(AppConfig())
        assertEquals(
            setOf(
                "ffmpeg_fps", "ffmpeg_resolution", "ffmpeg_use_original_resolution",
                "ffmpeg_threads", "ffmpeg_auto_fps_from_source",
                "ffmpeg_scale_algorithm", "ffmpeg_zscale_dither", "ffmpeg_aspect_ratio",
                "ffmpeg_denoise_enabled", "ffmpeg_sharpen_enabled",
                "ffmpeg_deband_enabled", "ffmpeg_color_adjust_enabled",
                "ffmpeg_gradfun_enabled", "ffmpeg_gradfun_strength",
                "ffmpeg_gradfun_radius",
                "ffmpeg_crop_left", "ffmpeg_crop_top",
                "ffmpeg_crop_right", "ffmpeg_crop_bottom",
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
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(),
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(),
                    deband = AppConfig.FFmpegConfig.DebandConfig(),
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig()
                )
            )
        )
        val (_, prefs) = roundTrip(config)
        // 默认 25 键 + 降噪4 + 锐化6 + 去色带3 + 调色6
        assertEquals(44, prefs.map.size)
        assertEquals(true, prefs.map["ffmpeg_denoise_enabled"])
        assertEquals(0.1f, prefs.map["ffmpeg_denoise_luma_noise"])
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
        assertEquals(50, config.gifski.quality)
        assertEquals(100, config.gifski.motionQuality)
        assertEquals(0, config.gifski.repeat)
        // lossy 步长 10 对齐：55→60
        assertEquals(60, config.gifski.lossyQuality)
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
        assertEquals(0.1f, config.ffmpeg.filters.denoise!!.lumaNoise)
    }

    @Test
    fun invertedCropInPrefsFallsBackToFullFrame() {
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
    }

    @Test
    fun staleFilterParamsIgnoredWhileDisabledAndKeptInPrefs() {
        // 特征测试：滤镜关闭时旧参数键留在 prefs 里不读也不清，
        // 重新开启走的是设置页缓存/默认值而非这批旧值（现状记录）
        val prefs = FakeSharedPreferences()
        prefs.map["ffmpeg_denoise_enabled"] = false
        prefs.map["ffmpeg_denoise_luma_noise"] = 0.9f
        val config = AppConfig.fromPrefs(prefs)
        assertNull(config.ffmpeg.filters.denoise)
        val editor = prefs.edit()
        config.toPrefs(editor)
        editor.apply()
        assertEquals(0.9f, prefs.map["ffmpeg_denoise_luma_noise"])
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
        assertNull(config.ffmpeg.filters.denoise)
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
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig()
                ),
                cropLeft = 0.25f, cropRight = 0.75f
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
