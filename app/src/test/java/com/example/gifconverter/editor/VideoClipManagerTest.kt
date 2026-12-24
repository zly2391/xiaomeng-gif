package com.example.gifconverter.editor

import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoClipManagerTest {

    /**
     * JVM 单元测试里 android.net.Uri 是 stub，Uri.parse 会抛异常。
     * 被测代码只保存 Uri 引用、从不调用它的方法，故用 Unsafe 分配一个
     * 不调用构造函数的空实例充当占位，避免引入 Robolectric 等新依赖。
     * 注意 Uri 本身是抽象类，直接 allocateInstance(Uri) 会抛
     * InstantiationException，必须分配其具体子类 StringUri。
     */
    private fun fakeUri(): Uri {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val stringUriClass = Class.forName("android.net.Uri\$StringUri")
        return allocate.invoke(unsafe, stringUriClass) as Uri
    }

    private fun manager(durationMs: Long = 10_000L): VideoClipManager {
        val m = VideoClipManager()
        m.initWithVideo(fakeUri(), durationMs)
        return m
    }

    private fun times(m: VideoClipManager): List<Pair<Long, Long>> =
        m.getSegments().map { it.startTime to it.endTime }

    @Test
    fun initCreatesSingleFullSegment() {
        val m = manager()
        assertEquals(listOf(0L to 10_000L), times(m))
        assertEquals(0, m.getSelectedSegmentIndex())
        assertEquals(0L, m.getTrimRange().start)
        assertEquals(10_000L, m.getTrimRange().end)
        assertFalse(m.canUndo())
        assertFalse(m.canRedo())
    }

    @Test
    fun initWithRangeUsesRangeAsFirstSegment() {
        val m = VideoClipManager()
        m.initWithVideo(fakeUri(), 10_000L, startMs = 2_000L, endMs = 6_000L)
        assertEquals(listOf(2_000L to 6_000L), times(m))
        assertEquals(2_000L, m.getTrimRange().start)
        assertEquals(6_000L, m.getTrimRange().end)
    }

    @Test
    fun initWithStartBeyondDurationFallsBackToFull() {
        val m = VideoClipManager()
        m.initWithVideo(fakeUri(), 10_000L, startMs = 20_000L, endMs = 10_000L)
        assertEquals(listOf(0L to 10_000L), times(m))
    }

    @Test
    fun reinitClearsUndoHistory() {
        val m = manager()
        assertTrue(m.splitAtComposition(4_000L))
        assertTrue(m.canUndo())
        m.initWithVideo(fakeUri(), 8_000L)
        assertEquals(listOf(0L to 8_000L), times(m))
        assertFalse(m.canUndo())
        assertFalse(m.canRedo())
    }

    @Test
    fun splitAtCompositionSplitsSegment() {
        val m = manager()
        assertTrue(m.splitAtComposition(4_000L))
        assertEquals(listOf(0L to 4_000L, 4_000L to 10_000L), times(m))
        assertEquals(0, m.getSelectedSegmentIndex())
        assertTrue(m.canUndo())
    }

    @Test
    fun splitAtBoundariesFails() {
        val m = manager()
        assertFalse(m.splitAtComposition(0L))
        assertFalse(m.splitAtComposition(10_000L))
        assertFalse(m.splitAtComposition(-1L))
        assertEquals(1, m.getSegments().size)
    }

    @Test
    fun deleteSelectedThenUndoRedo() {
        val m = manager()
        m.splitAtComposition(4_000L)
        m.selectSegment(1)
        assertTrue(m.deleteSelectedSegment())
        assertEquals(listOf(0L to 4_000L), times(m))

        assertTrue(m.undo())
        assertEquals(listOf(0L to 4_000L, 4_000L to 10_000L), times(m))

        assertTrue(m.redo())
        assertEquals(listOf(0L to 4_000L), times(m))
    }

    @Test
    fun deleteOnlySegmentFails() {
        val m = manager()
        assertFalse(m.deleteSelectedSegment())
        assertEquals(1, m.getSegments().size)
    }

    @Test
    fun deleteWithNoSelectionFails() {
        val m = manager()
        m.splitAtComposition(4_000L)
        m.selectSegment(-1)
        assertEquals(-1, m.getSelectedSegmentIndex())
        assertNull(m.getSelectedSegment())
        assertFalse(m.deleteSelectedSegment())
        assertEquals(2, m.getSegments().size)
    }

    @Test
    fun selectOutOfRangeIsIgnored() {
        val m = manager()
        m.selectSegment(5)
        assertEquals(0, m.getSelectedSegmentIndex())
        m.selectSegment(-2)
        assertEquals(0, m.getSelectedSegmentIndex())
    }

    @Test
    fun undoRedoOnEmptyHistoryFails() {
        val m = manager()
        assertFalse(m.undo())
        assertFalse(m.redo())
    }

    @Test
    fun newActionClearsRedoStack() {
        val m = manager()
        m.splitAtComposition(4_000L)
        assertTrue(m.undo())
        assertTrue(m.canRedo())
        assertTrue(m.splitAtComposition(6_000L))
        assertFalse(m.canRedo())
        assertFalse(m.redo())
    }

    @Test
    fun cropToSelectedSegmentUndoRedoRestoresTrim() {
        val m = manager()
        m.splitAtComposition(4_000L)
        m.selectSegment(1)
        assertTrue(m.cropToSelectedSegment())
        assertEquals(4_000L, m.getTrimRange().start)
        assertEquals(10_000L, m.getTrimRange().end)

        assertTrue(m.undo())
        assertEquals(0L, m.getTrimRange().start)
        assertEquals(10_000L, m.getTrimRange().end)

        assertTrue(m.redo())
        assertEquals(4_000L, m.getTrimRange().start)
    }

    @Test
    fun compositionMappingWithGap() {
        val m = VideoClipManager()
        val restored = m.restoreState(
            uri = fakeUri(),
            durationMs = 10_000L,
            segmentTimes = longArrayOf(0L, 2_000L, 5_000L, 8_000L),
            selectedIndex = 1,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            undoData = null,
            redoData = null
        )
        assertTrue(restored)
        assertEquals(5_000L, m.getCompositionDurationMs())
        assertEquals(0L, m.getCompositionStart(0))
        assertEquals(2_000L, m.getCompositionStart(1))
        // 源时间落在间隙 (2000..5000) 时停在间隙之前
        assertEquals(2_000L, m.sourceToComposition(3_000L))
        assertEquals(3_000L, m.sourceToComposition(6_000L))
        assertEquals(5_500L, m.compositionToSource(2_500L))
        // 超出合成时长钳到最后片段结尾
        assertEquals(8_000L, m.compositionToSource(99_999L))
    }

    @Test
    fun encodeRestoreRoundTripIncludingUndoStack() {
        val m = manager()
        m.splitAtComposition(4_000L)
        m.selectSegment(1)

        val restored = VideoClipManager()
        val ok = restored.restoreState(
            uri = fakeUri(),
            durationMs = 10_000L,
            segmentTimes = m.encodeSegments(),
            selectedIndex = m.getSelectedSegmentIndex(),
            trimStartMs = m.getTrimRange().start,
            trimEndMs = m.getTrimRange().end,
            undoData = m.encodeUndoStack(),
            redoData = m.encodeRedoStack()
        )
        assertTrue(ok)
        assertEquals(times(m), times(restored))
        assertEquals(1, restored.getSelectedSegmentIndex())
        assertTrue(restored.canUndo())

        // 恢复出的撤销栈可用：撤销分割回到单片段
        assertTrue(restored.undo())
        assertEquals(listOf(0L to 10_000L), times(restored))
    }

    @Test
    fun encodeSegmentsIsFlatStartEndPairs() {
        val m = manager()
        m.splitAtComposition(4_000L)
        assertArrayEquals(longArrayOf(0L, 4_000L, 4_000L, 10_000L), m.encodeSegments())
    }

    @Test
    fun restoreRejectsInvalidData() {
        val m = VideoClipManager()
        assertFalse(m.restoreState(fakeUri(), 0L, longArrayOf(0L, 1_000L), 0, 0L, 1_000L, null, null))
        assertFalse(m.restoreState(fakeUri(), 10_000L, null, 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(fakeUri(), 10_000L, longArrayOf(0L), 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(fakeUri(), 10_000L, longArrayOf(5_000L, 5_000L), 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(fakeUri(), 10_000L, longArrayOf(0L, 20_000L), 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(fakeUri(), 10_000L, longArrayOf(-1L, 5_000L), 0, 0L, 10_000L, null, null))
    }

    @Test
    fun restoreClampsSelectedIndex() {
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                fakeUri(), 10_000L, longArrayOf(0L, 4_000L, 4_000L, 10_000L),
                selectedIndex = 99, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = null, redoData = null
            )
        )
        assertEquals(1, m.getSelectedSegmentIndex())

        val m2 = VideoClipManager()
        assertTrue(
            m2.restoreState(
                fakeUri(), 10_000L, longArrayOf(0L, 10_000L),
                selectedIndex = -1, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = null, redoData = null
            )
        )
        assertEquals(-1, m2.getSelectedSegmentIndex())
    }

    @Test
    fun splitVideoUsesSourceTime() {
        val m = manager()
        assertTrue(m.splitVideo(3_000L))
        assertEquals(listOf(0L to 3_000L, 3_000L to 10_000L), times(m))
    }
}
