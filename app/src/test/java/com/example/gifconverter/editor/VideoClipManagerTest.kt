package com.example.gifconverter.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoClipManagerTest {

    private fun manager(durationMs: Long = 10_000L): VideoClipManager {
        val m = VideoClipManager()
        m.initWithVideo(durationMs)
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
        m.initWithVideo(10_000L, startMs = 2_000L, endMs = 6_000L)
        assertEquals(listOf(2_000L to 6_000L), times(m))
        assertEquals(2_000L, m.getTrimRange().start)
        assertEquals(6_000L, m.getTrimRange().end)
    }

    @Test
    fun initWithStartBeyondDurationFallsBackToFull() {
        val m = VideoClipManager()
        m.initWithVideo(10_000L, startMs = 20_000L, endMs = 10_000L)
        assertEquals(listOf(0L to 10_000L), times(m))
    }

    @Test
    fun reinitClearsUndoHistory() {
        val m = manager()
        assertTrue(m.splitAtComposition(4_000L))
        assertTrue(m.canUndo())
        m.initWithVideo(8_000L)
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
    fun deleteUndoRedoRestoresTrimRange() {
        // 阶段6：cropToSelectedSegment 死代码已删（零生产调用），
        // 原 Crop 撤销用例改测 Delete 动作的 trim 恢复（同一 applyTrimRange 通路）
        val m = manager()
        m.splitAtComposition(4_000L)
        m.selectSegment(1)
        assertTrue(m.deleteSelectedSegment())
        assertEquals(0L, m.getTrimRange().start)
        assertEquals(4_000L, m.getTrimRange().end)

        assertTrue(m.undo())
        assertEquals(0L, m.getTrimRange().start)
        assertEquals(10_000L, m.getTrimRange().end)

        assertTrue(m.redo())
        assertEquals(4_000L, m.getTrimRange().end)
    }

    @Test
    fun compositionMappingWithGap() {
        val m = VideoClipManager()
        val restored = m.restoreState(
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
        assertFalse(m.restoreState(0L, longArrayOf(0L, 1_000L), 0, 0L, 1_000L, null, null))
        assertFalse(m.restoreState(10_000L, null, 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(10_000L, longArrayOf(0L), 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(10_000L, longArrayOf(5_000L, 5_000L), 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(10_000L, longArrayOf(0L, 20_000L), 0, 0L, 10_000L, null, null))
        assertFalse(m.restoreState(10_000L, longArrayOf(-1L, 5_000L), 0, 0L, 10_000L, null, null))
    }

    @Test
    fun restoreClampsSelectedIndex() {
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                10_000L, longArrayOf(0L, 4_000L, 4_000L, 10_000L),
                selectedIndex = 99, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = null, redoData = null
            )
        )
        assertEquals(1, m.getSelectedSegmentIndex())

        val m2 = VideoClipManager()
        assertTrue(
            m2.restoreState(
                10_000L, longArrayOf(0L, 10_000L),
                selectedIndex = -1, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = null, redoData = null
            )
        )
        assertEquals(-1, m2.getSelectedSegmentIndex())
    }

    @Test
    fun splitAtCompositionUsesCompositionTime() {
        // 阶段6：splitVideo（源时间入口）零生产调用已删，改测合成时间入口
        val m = manager()
        assertTrue(m.splitAtComposition(3_000L))
        assertEquals(listOf(0L to 3_000L, 3_000L to 10_000L), times(m))
    }

    @Test
    fun restoreSkipsLegacyCropUndoAction() {
        // 旧版 type=2（Crop）撤销条目：生产方已删，恢复时跳过不崩、其余状态正常
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                10_000L, longArrayOf(0L, 10_000L),
                selectedIndex = 0, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = longArrayOf(2L, 0L, 0L, 10_000L, 4_000L, 10_000L, 0L, 0L, 0L, 0L),
                redoData = null
            )
        )
        assertFalse(m.canUndo())
        assertEquals(listOf(0L to 10_000L), times(m))
    }

    @Test
    fun undoStackCappedAtMaxStepsDroppingOldest() {
        val m = manager(1_000_000L)
        // 反复分割首段：55 次分割后撤销栈只保留最近 50 步
        var splitAt = 900_000L
        repeat(55) {
            assertTrue(m.splitAtComposition(splitAt))
            splitAt -= 1_000L
        }
        var undone = 0
        while (m.undo()) undone++
        assertEquals(VideoClipManager.MAX_UNDO_STEPS, undone)
        assertFalse(m.canUndo())
    }

    @Test
    fun segmentCountCappedAtMaxSegments() {
        val m = manager(10_000_000L)
        var splitAt = 9_000_000L
        repeat(VideoClipManager.MAX_SEGMENTS - 1) {
            assertTrue(m.splitAtComposition(splitAt))
            splitAt -= 1_000L
        }
        assertEquals(VideoClipManager.MAX_SEGMENTS, m.getSegments().size)
        // 已达上限：再分割被拒绝，片段数不变
        assertFalse(m.splitAtComposition(splitAt))
        assertEquals(VideoClipManager.MAX_SEGMENTS, m.getSegments().size)
    }

    @Test
    fun undoSplitRejectsMismatchedSegmentIdentity() {
        // 恢复出一条与当前片段对不上的 Split 撤销动作（段2 末端不符）
        val undoData = longArrayOf(
            1L, 0L, 0L, 4_000L, 4_000L, 9_000L, 0L, 0L, 0L, 0L
        )
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                10_000L, longArrayOf(0L, 4_000L, 4_000L, 10_000L),
                selectedIndex = 0, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = undoData, redoData = null
            )
        )
        assertFalse(m.undo())
        assertEquals(listOf(0L to 4_000L, 4_000L to 10_000L), times(m))
        assertFalse(m.canRedo())
    }

    @Test
    fun undoDeleteRejectsAlreadyPresentSegment() {
        // 被删片段其实还在原位：重复插入会产生重叠片段，必须拒绝
        val undoData = longArrayOf(
            0L, 0L, 0L, 4_000L, 0L, 0L, 0L, 10_000L, 0L, 10_000L
        )
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                10_000L, longArrayOf(0L, 4_000L, 4_000L, 10_000L),
                selectedIndex = 0, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = undoData, redoData = null
            )
        )
        assertFalse(m.undo())
        assertEquals(2, m.getSegments().size)
    }

    @Test
    fun redoDeleteRejectsMismatchedSegmentIdentity() {
        val redoData = longArrayOf(
            0L, 0L, 0L, 3_000L, 0L, 0L, 0L, 10_000L, 0L, 10_000L
        )
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                10_000L, longArrayOf(0L, 4_000L, 4_000L, 10_000L),
                selectedIndex = 0, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = null, redoData = redoData
            )
        )
        assertFalse(m.redo())
        assertEquals(listOf(0L to 4_000L, 4_000L to 10_000L), times(m))
    }

    @Test
    fun restoredUndoStackCapped() {
        // 60 条 Split 动作恢复后只保留最近 50 条（编码上限同步）
        val undoData = LongArray(60 * 10) { index ->
            when (index % 10) {
                0 -> 1L
                2 -> 0L
                3 -> 4_000L
                4 -> 4_000L
                5 -> 10_000L
                else -> 0L
            }
        }
        val m = VideoClipManager()
        assertTrue(
            m.restoreState(
                10_000L, longArrayOf(0L, 4_000L, 4_000L, 10_000L),
                selectedIndex = 0, trimStartMs = 0L, trimEndMs = 10_000L,
                undoData = undoData, redoData = null
            )
        )
        assertEquals(
            VideoClipManager.MAX_UNDO_STEPS * 10, m.encodeUndoStack().size
        )
    }

    @Test
    fun restoreStateRejectsOverSegmentLimit() {
        // 恢复片段数超 64 上限直接拒绝（G20b），调用方回退初始片段
        val m = VideoClipManager()
        val times = LongArray((VideoClipManager.MAX_SEGMENTS + 1) * 2) { i ->
            (i / 2) * 2000L + (i % 2) * 1000L
        }
        assertFalse(
            m.restoreState(1_000_000L, times, 0, 0L, 1_000_000L, null, null)
        )
        val atLimit = LongArray(VideoClipManager.MAX_SEGMENTS * 2) { i ->
            (i / 2) * 2000L + (i % 2) * 1000L
        }
        assertTrue(
            m.restoreState(1_000_000L, atLimit, 0, 0L, 1_000_000L, null, null)
        )
        assertEquals(VideoClipManager.MAX_SEGMENTS, m.getSegments().size)
    }

}
