package com.example.gifconverter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页 UI 纯函数抽测：脏状态标题、导出保存失败文案
 * （Activity 行为层其余靠真机，纯文案/判定在此钉住）。
 */
class SettingsUiLogicTest {

    @Test
    fun dirtyTitleAddsStarOnlyWhenDirty() {
        assertEquals("设置", dirtyTitle(false))
        assertEquals("设置 *", dirtyTitle(true))
    }

    @Test
    fun exportSaveErrorExplainsUnsavedAndExit() {
        val noSelection = exportSaveErrorMessage(
            exportEnabled = true, hasPendingUri = false, pendingPathEmpty = true
        )
        assertTrue(noSelection.contains("请选择导出目录"))
        assertTrue(noSelection.contains("参数尚未保存"))

        val authFailed = exportSaveErrorMessage(
            exportEnabled = true, hasPendingUri = true, pendingPathEmpty = false
        )
        assertTrue(authFailed.contains("参数尚未保存"))
        assertTrue(authFailed.contains("重新选择"))
        assertTrue(authFailed.contains("默认路径"))

        val defaultFailed = exportSaveErrorMessage(
            exportEnabled = false, hasPendingUri = false, pendingPathEmpty = true
        )
        assertTrue(defaultFailed.contains("参数尚未保存"))
    }
}
