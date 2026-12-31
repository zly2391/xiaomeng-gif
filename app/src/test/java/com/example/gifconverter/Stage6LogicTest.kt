package com.example.gifconverter

import com.example.gifconverter.editor.FrameTable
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
}
