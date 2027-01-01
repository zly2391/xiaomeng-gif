package com.example.gifconverter

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.FrameTable
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.estimator.SampleEstimator
import com.example.gifconverter.processor.SourceProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段6下半纯逻辑：ELF 预检、诊断脱敏、帧率判定、SAF 路径展示。 */
class Stage6LogicTest {

    private fun elfHeader(
        elfClass: Byte = 2,
        dataEncoding: Byte = 1,
        machine: Int = 183
    ): ByteArray {
        val header = ByteArray(64)
        header[0] = 0x7F
        header[1] = 'E'.code.toByte()
        header[2] = 'L'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = elfClass
        header[5] = dataEncoding
        header[18] = (machine and 0xFF).toByte()
        header[19] = ((machine shr 8) and 0xFF).toByte()
        return header
    }

    @Test
    fun elfHeaderAcceptsAarch64Only() {
        assertNull(BinaryManager.elfHeaderError(elfHeader(), "FFmpeg", "libffmpeg.so"))
        // x86-64 machine=62、32 位、大端、截断头都必须拒绝（S8b）
        assertNotNull(
            BinaryManager.elfHeaderError(elfHeader(machine = 62), "FFmpeg", "x.so")
        )
        assertNotNull(
            BinaryManager.elfHeaderError(elfHeader(elfClass = 1), "FFmpeg", "x.so")
        )
        assertNotNull(
            BinaryManager.elfHeaderError(elfHeader(dataEncoding = 2), "FFmpeg", "x.so")
        )
        assertNotNull(
            BinaryManager.elfHeaderError(byteArrayOf(0x7F, 0x45), "FFmpeg", "x.so")
        )
        assertNotNull(
            BinaryManager.elfHeaderError(ByteArray(64), "FFmpeg", "x.so")
        )
    }

    @Test
    fun sanitizeDiagnosticStripsPathsAndUris() {
        val raw = "Error opening /data/user/0/com.example/cache/temp_video_1.mp4 " +
            "and content://media/external/video/123 failed"
        val cleaned = Logger.sanitizeDiagnostic(raw)
        assertFalse(cleaned.contains("/data/user"))
        assertFalse(cleaned.contains("content://media"))
        assertTrue(cleaned.contains("<path>"))
        // 截断保留尾部
        val long = "x".repeat(5000) + "TAIL"
        val truncated = Logger.sanitizeDiagnostic(long, maxChars = 100)
        assertTrue(truncated.endsWith("TAIL"))
        assertTrue(truncated.length <= 101)
    }

    @Test
    fun resolveSourceFpsDistrustsSlowMotionCaptureRate() {
        // 轨道帧率优先（慢动作播放 30fps，捕获 240fps 不得误判，G14b）
        assertEquals(30f, SourceProbe.resolveSourceFps(30f, 240f))
        assertEquals(24f, SourceProbe.resolveSourceFps(null, 24f))
        assertEquals(60f, SourceProbe.resolveSourceFps(null, 60f))
        assertNull(SourceProbe.resolveSourceFps(null, 240f))
        assertNull(SourceProbe.resolveSourceFps(null, 120f))
        assertNull(SourceProbe.resolveSourceFps(null, null))
        assertNull(SourceProbe.resolveSourceFps(0f, 0f))
    }

    @Test
    fun resolveFrameRatePrefersFrameCountRate() {
        assertEquals(30f, FrameTable.resolveFrameRate(30f, 240f))
        assertEquals(25f, FrameTable.resolveFrameRate(null, 25f))
        assertNull(FrameTable.resolveFrameRate(null, 240f))
        assertNull(FrameTable.resolveFrameRate(null, null))
    }

    @Test
    fun docIdToDisplayPathKeepsColonsInPath() {
        // 路径段含冒号不截断（G43c split limit=2）
        assertEquals(
            "/storage/emulated/0/Movies/a:b/c",
            docIdToDisplayPath("primary:Movies/a:b/c", "/storage/emulated/0")
        )
        assertEquals(
            "/storage/emulated/0",
            docIdToDisplayPath("primary:", "/storage/emulated/0")
        )
        assertEquals(
            "/storage/1234-ABCD/DCIM",
            docIdToDisplayPath("1234-ABCD:DCIM", "/storage/emulated/0")
        )
        assertEquals(
            "/mnt/media_rw/sd/Movies",
            docIdToDisplayPath("raw:/mnt/media_rw/sd/Movies", "/storage/emulated/0")
        )
        assertEquals("", docIdToDisplayPath("nocolon", "/storage/emulated/0"))
    }

    @Test
    fun sanitizeEditorReturnClampsCropAndSegments() {
        // 非有限/颠倒裁剪回退全幅；片段钳时长、丢空段（G41）
        val bad = sanitizeEditorReturn(
            Float.NaN, 0.9f, 0.1f, Float.POSITIVE_INFINITY,
            listOf(TimeRange(-500, 2000), TimeRange(9000, 20000),
                TimeRange(3000, 3000)),
            durationMs = 10000L
        )
        assertEquals(0f, bad.cropLeft, 0f)
        assertEquals(1f, bad.cropRight, 0f)
        assertEquals(0f, bad.cropTop, 0f)
        assertEquals(1f, bad.cropBottom, 0f)
        assertEquals(
            listOf(TimeRange(0, 2000), TimeRange(9000, 10000)), bad.segments
        )
        val ok = sanitizeEditorReturn(
            0.1f, 0.2f, 0.9f, 0.8f,
            listOf(TimeRange(100, 900)), durationMs = 10000L
        )
        assertEquals(0.1f, ok.cropLeft, 0f)
        assertEquals(listOf(TimeRange(100, 900)), ok.segments)
        // 片段上限 64
        val many = sanitizeEditorReturn(
            0f, 0f, 1f, 1f,
            (0 until 100).map { TimeRange(it * 1000L, it * 1000L + 500) },
            durationMs = 0L
        )
        assertEquals(64, many.segments.size)
    }

    @Test
    fun validatePickedVideoRejectsBadPicks() {
        assertNull(SourceProbe.validatePickedVideo("video/mp4", true, 5000))
        assertNull(SourceProbe.validatePickedVideo(null, true, 5000))
        assertNotNull(SourceProbe.validatePickedVideo("image/png", true, 5000))
        assertNotNull(SourceProbe.validatePickedVideo("video/mp4", false, 5000))
        assertNotNull(SourceProbe.validatePickedVideo("video/mp4", true, 0))
    }

    @Test
    fun cacheKeyChangesWithSourceFingerprint() {
        // 同 URI 换内容（大小/mtime 变）旧抽样缓存失效（G4）
        val segments = listOf(TimeRange(0, 5000))
        val ffmpeg = AppConfig.FFmpegConfig()
        val gifski = AppConfig.GifskiConfig()
        val a = SampleEstimator.cacheKey(
            "uri", segments, ffmpeg, gifski, null, "1000:111"
        )
        val b = SampleEstimator.cacheKey(
            "uri", segments, ffmpeg, gifski, null, "2000:222"
        )
        assertFalse(a == b)
        assertEquals(
            a,
            SampleEstimator.cacheKey(
                "uri", segments, ffmpeg, gifski, null, "1000:111"
            )
        )
    }

    @Test
    fun themeModeParseIsTypeSafe() {
        // 异类型旧值不崩：数值互转、字符串解析、其余回退跟随系统
        assertEquals(ThemeMode.DARK, ThemeMode.parseMode(2))
        assertEquals(ThemeMode.LIGHT, ThemeMode.parseMode(1L))
        assertEquals(ThemeMode.DARK, ThemeMode.parseMode("2"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.parseMode("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.parseMode(true))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.parseMode(null))
        assertEquals(ThemeMode.DARK, ThemeMode.parseMode(99))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.parseMode(-1))
    }

}
