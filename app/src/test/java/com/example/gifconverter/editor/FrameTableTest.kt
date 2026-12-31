package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTableTest {

    private fun table(frameCount: Int = 301, durationMs: Long = 33L): FrameTable =
        FrameTable().apply {
            timestampsMs = LongArray(frameCount) { it * durationMs }
            frameDurationMs = durationMs
        }

    private fun seg(start: Long, end: Long) = VideoSegment.create(start, end)

    private fun compToSource(segments: List<VideoSegment>): (Long) -> Long = { comp ->
        var acc = 0L
        var result = segments.last().endTime
        for (segment in segments) {
            val length = segment.endTime - segment.startTime
            if (comp < acc + length) {
                result = segment.startTime + (comp - acc)
                break
            }
            acc += length
        }
        result
    }

    @Test
    fun snapCompositionAlignsToNearestFrame() {
        val segments = listOf(seg(0L, 9_900L))
        // 100ms 距帧 99 最近
        assertEquals(99L, table().snapComposition(segments, 100L))
        // 115ms 距 99 为 16、距 132 为 17，仍归 99
        assertEquals(99L, table().snapComposition(segments, 115L))
        assertEquals(132L, table().snapComposition(segments, 116L))
    }

    @Test
    fun snapCompositionAtSegmentBoundaryBelongsToNextSegment() {
        // 两段拼接，合成 990 恰为第二段起点（源 3300=帧边界）
        val segments = listOf(seg(0L, 990L), seg(3_300L, 4_290L))
        assertEquals(990L, table().snapComposition(segments, 990L))
        // 边界前 1ms 最近帧是源 990（第一段外第一帧），吸附钳到段界 990，
        // 即第二段起点，不停在界外帧上
        assertEquals(990L, table().snapComposition(segments, 989L))
    }

    @Test
    fun compositionOfSourceFrameEndBoundaryIsOutsideSegment() {
        val segments = listOf(seg(0L, 990L), seg(3_300L, 4_290L))
        // 源 990 是第一段外第一帧（已删区间），不归第一段末端
        assertNull(table().compositionOfSourceFrame(segments, 990L))
        // 源 3300 归第二段起点
        assertEquals(990L, table().compositionOfSourceFrame(segments, 3_300L))
        // 最后一段 end 同样在外
        assertNull(table().compositionOfSourceFrame(segments, 4_290L))
        assertEquals(0L, table().compositionOfSourceFrame(segments, 0L))
    }

    @Test
    fun stepForwardCrossesDeletedGap() {
        val segments = listOf(seg(0L, 990L), seg(3_300L, 4_290L))
        // 合成 957（第一段末帧）向前一步跳过删除区，落第二段首帧合成 990
        val target = table().stepTargetComposition(
            segments, 957L, 1, 9_900L, compToSource(segments)
        )
        assertEquals(990L, target)
    }

    @Test
    fun stepBackwardCrossesDeletedGap() {
        val segments = listOf(seg(0L, 990L), seg(3_300L, 4_290L))
        val target = table().stepTargetComposition(
            segments, 990L, -1, 9_900L, compToSource(segments)
        )
        assertEquals(957L, target)
    }

    @Test
    fun stepAtFirstAndLastFrameReturnsNull() {
        val segments = listOf(seg(0L, 990L))
        assertNull(
            table().stepTargetComposition(
                segments, 0L, -1, 9_900L, compToSource(segments)
            )
        )
        // 末帧 957 向前：下一帧 990 恰为片段 end（界外），再下一步越出
        // 片段且无后续保留段，最终无目标（不把播放头推到总时长触发回绕）
        assertNull(
            table().stepTargetComposition(
                segments, 957L, 1, 990L, compToSource(segments)
            )
        )
    }

    @Test
    fun stepBeyondTableExtrapolatesByAverageDuration() {
        // 帧表只到 990（31 帧），长视频后段按 33ms 外推步进
        val segments = listOf(seg(0L, 99_000L))
        val target = table(frameCount = 31).stepTargetComposition(
            segments, 9_900L, 1, 99_000L, compToSource(segments)
        )
        assertEquals(9_933L, target)
        val back = table(frameCount = 31).stepTargetComposition(
            segments, 9_900L, -1, 99_000L, compToSource(segments)
        )
        assertEquals(9_867L, back)
    }

    @Test
    fun nearestIndexTieGoesToEarlierFrame() {
        val t = FrameTable().apply {
            timestampsMs = longArrayOf(0L, 100L, 200L)
            frameDurationMs = 100L
        }
        assertEquals(0, t.nearestIndex(50L))
        assertEquals(1, t.nearestIndex(51L))
        assertEquals(2, t.nearestIndex(10_000L))
        assertEquals(0, FrameTable().nearestIndex(123L))
    }

    @Test
    fun frameInfoTextInsideOutsideAndEmpty() {
        val t = table(frameCount = 31)
        assertEquals("帧 2/31", t.frameInfoText(33L))
        // 表外（990 之后）估算帧号，不报假总数
        assertEquals("帧 ~41", t.frameInfoText(990L + 330L))
        assertEquals("", FrameTable().frameInfoText(0L))
    }

    @Test
    fun formatEditorTimeHourDoesNotWrap() {
        assertEquals("00:00.00", formatEditorTime(0L))
        assertEquals("59:59.99", formatEditorTime(3_599_999L))
        assertEquals("1:00:00.00", formatEditorTime(3_600_000L))
        assertEquals("2:03:04.05", formatEditorTime(7_384_050L))
        assertEquals("00:00.00", formatEditorTime(-5L))
    }

    @Test
    fun formatTimelineLabelHourUnified() {
        assertEquals("05.0", formatTimelineLabel(5_000L))
        assertEquals("01:05.0", formatTimelineLabel(65_000L))
        assertEquals("1:00:00.0", formatTimelineLabel(3_600_000L))
        assertEquals("1:01:01.5", formatTimelineLabel(3_661_500L))
    }

    @Test
    fun clampPlayheadAvoidsEndedWrap() {
        assertEquals(0L, clampPlayheadMs(0L, 0L))
        assertEquals(0L, clampPlayheadMs(500L, 0L))
        assertEquals(9_999L, clampPlayheadMs(10_000L, 10_000L))
        assertEquals(9_999L, clampPlayheadMs(99_999L, 10_000L))
        assertEquals(0L, clampPlayheadMs(-1L, 10_000L))
        assertEquals(5_000L, clampPlayheadMs(5_000L, 10_000L))
    }
}
