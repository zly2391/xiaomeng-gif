package com.example.gifconverter

import com.example.gifconverter.converter.ConversionOutcomeKind
import com.example.gifconverter.converter.ConversionStage
import com.example.gifconverter.converter.conversionStageText
import com.example.gifconverter.converter.shouldClearSelectionOnOutcome
import com.example.gifconverter.estimator.formatSize
import com.example.gifconverter.editor.TimeRange
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主页纯逻辑：编辑器返回判定、转换结局清选、片段扁平化往返、阶段文案、体积格式。 */
class MainActivityLogicTest {

    @Test
    fun editorReturnAction() {
        assertEquals(
            EditorReturnAction.COMMIT_NEW_SELECTION,
            resolveEditorReturnAction(hasPendingReselect = true, editorConfirmed = true)
        )
        assertEquals(
            EditorReturnAction.ROLLBACK_PREVIOUS_SELECTION,
            resolveEditorReturnAction(hasPendingReselect = true, editorConfirmed = false)
        )
        assertEquals(
            EditorReturnAction.KEEP_CURRENT_SELECTION,
            resolveEditorReturnAction(hasPendingReselect = false, editorConfirmed = false)
        )
        assertEquals(
            EditorReturnAction.COMMIT_NEW_SELECTION,
            resolveEditorReturnAction(hasPendingReselect = false, editorConfirmed = true)
        )
    }

    @Test
    fun onlySuccessClearsSelection() {
        assertTrue(shouldClearSelectionOnOutcome(ConversionOutcomeKind.SUCCESS))
        assertFalse(shouldClearSelectionOnOutcome(ConversionOutcomeKind.EXPORT_FAILED))
        assertFalse(shouldClearSelectionOnOutcome(ConversionOutcomeKind.ERROR))
        assertFalse(shouldClearSelectionOnOutcome(ConversionOutcomeKind.CANCELLED))
        assertFalse(shouldClearSelectionOnOutcome(ConversionOutcomeKind.EXCEPTION))
    }

    @Test
    fun segmentsFlattenRoundTrip() {
        val segments = listOf(TimeRange(0, 1500), TimeRange(2000, 3500))
        assertArrayEquals(longArrayOf(0, 1500, 2000, 3500), flattenSegments(segments))
        assertEquals(segments, parseSegmentArray(flattenSegments(segments)))
        assertEquals(emptyList<TimeRange>(), parseSegmentArray(null))
        assertEquals(emptyList<TimeRange>(), parseSegmentArray(longArrayOf()))
        assertEquals(emptyList<TimeRange>(), parseSegmentArray(longArrayOf(100)))
        // 奇数尾巴丢弃，end<=start 的区间丢弃
        assertEquals(
            listOf(TimeRange(0, 1000)),
            parseSegmentArray(longArrayOf(0, 1000, 500, 500, 900))
        )
    }

    @Test
    fun stageTextCoversAllStages() {
        ConversionStage.values().forEach { stage ->
            assertTrue(conversionStageText(stage).isNotBlank())
        }
    }

    @Test
    fun formatSizeUnits() {
        assertEquals("512 KB", formatSize(512L * 1024))
        assertEquals("1.0 MB", formatSize(1024L * 1024))
        assertEquals("14.9 MB", formatSize(15_613_040L))
    }
}
