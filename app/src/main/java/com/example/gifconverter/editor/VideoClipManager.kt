package com.example.gifconverter.editor

import android.net.Uri

class VideoClipManager {

    private val segments = mutableListOf<VideoSegment>()
    private var selectedSegmentIndex = -1
    private val undoStack = ArrayDeque<UndoAction>()
    private val redoStack = ArrayDeque<UndoAction>()

    var videoDurationMs: Long = 0L
    var videoStartTimeMs: Long = 0L
    var videoEndTimeMs: Long = 0L
    var clip: Clip? = null

    /**
     * 以 [startMs, endMs) 作为首片段初始化（传入的剪辑范围直接成为片段，
     * 而不是先建 0..duration 再只改 trimRange，避免时间线/预览/回传不一致）。
     * 范围非法时回退为整段；调用方须保证 durationMs > 0。
     */
    fun initWithVideo(uri: Uri, durationMs: Long, startMs: Long = 0L, endMs: Long = durationMs) {
        val rangeStart = startMs.coerceIn(0L, durationMs)
        val rangeEnd = if (endMs > rangeStart && endMs <= durationMs) endMs else durationMs
        // start 落在片尾等退化情况：回退整段，绝不建空片段
        val segStart = if (rangeEnd > rangeStart) rangeStart else 0L
        val segEnd = if (rangeEnd > rangeStart) rangeEnd else durationMs

        videoDurationMs = durationMs
        videoStartTimeMs = segStart
        videoEndTimeMs = segEnd

        clip = Clip(
            id = "clip_${System.currentTimeMillis()}",
            uri = uri,
            contentLength = 0,
            position = 0,
            trimRange = TimeRange(segStart, segEnd)
        )

        segments.clear()
        segments.add(VideoSegment.create(startTime = segStart, endTime = segEnd))
        selectedSegmentIndex = 0
        undoStack.clear()
        redoStack.clear()
    }

    // ---- 状态保存/恢复（旋转、进程重建）：只用基本类型数组，不引入 Parcelable ----

    /** 片段起止时间扁平数组 [start0, end0, start1, end1, ...]（毫秒） */
    fun encodeSegments(): LongArray {
        val result = LongArray(segments.size * 2)
        segments.forEachIndexed { index, segment ->
            result[index * 2] = segment.startTime
            result[index * 2 + 1] = segment.endTime
        }
        return result
    }

    fun encodeUndoStack(): LongArray = encodeStack(undoStack)

    fun encodeRedoStack(): LongArray = encodeStack(redoStack)

    /**
     * 每条动作固定 6 个 Long：[type, position, a, b, c, d]
     * type 0=Delete(a/b=片段起止)；1=Split(a/b=片段1起止, c/d=片段2起止)；
     * type 2=Crop(a/b=旧范围, c/d=新范围)。最多保留最近 [MAX_SAVED_ACTIONS] 条，
     * 避免 Bundle 过大。
     */
    private fun encodeStack(stack: ArrayDeque<UndoAction>): LongArray {
        val actions = stack.takeLast(MAX_SAVED_ACTIONS)
        val result = LongArray(actions.size * ACTION_STRIDE)
        actions.forEachIndexed { index, action ->
            val base = index * ACTION_STRIDE
            when (action) {
                is UndoAction.Delete -> {
                    result[base] = ACTION_DELETE
                    result[base + 1] = action.position.toLong()
                    result[base + 2] = action.segment.startTime
                    result[base + 3] = action.segment.endTime
                }
                is UndoAction.Split -> {
                    result[base] = ACTION_SPLIT
                    result[base + 1] = action.position.toLong()
                    result[base + 2] = action.segment1.startTime
                    result[base + 3] = action.segment1.endTime
                    result[base + 4] = action.segment2.startTime
                    result[base + 5] = action.segment2.endTime
                }
                is UndoAction.Crop -> {
                    result[base] = ACTION_CROP
                    result[base + 2] = action.oldStartTime
                    result[base + 3] = action.oldEndTime
                    result[base + 4] = action.newStartTime
                    result[base + 5] = action.newEndTime
                }
            }
        }
        return result
    }

    private fun decodeStack(data: LongArray?, durationMs: Long): ArrayDeque<UndoAction> {
        val result = ArrayDeque<UndoAction>()
        if (data == null) return result
        var base = 0
        while (base + ACTION_STRIDE <= data.size) {
            val type = data[base]
            val position = data[base + 1]
            val a = data[base + 2]
            val b = data[base + 3]
            val c = data[base + 4]
            val d = data[base + 5]
            base += ACTION_STRIDE
            // 跳过损坏条目，避免恢复出会让 undo/redo 越界的动作
            if (position < 0 || position > Int.MAX_VALUE) continue
            fun validRange(start: Long, end: Long) = start >= 0 && end > start && end <= durationMs
            when (type) {
                ACTION_DELETE -> if (validRange(a, b)) {
                    result.add(UndoAction.Delete(VideoSegment.create(a, b), position.toInt()))
                }
                ACTION_SPLIT -> if (validRange(a, b) && validRange(c, d)) {
                    result.add(
                        UndoAction.Split(
                            VideoSegment.create(a, b),
                            VideoSegment.create(c, d),
                            position.toInt()
                        )
                    )
                }
                ACTION_CROP -> if (validRange(a, b) && validRange(c, d)) {
                    result.add(UndoAction.Crop(a, b, c, d))
                }
            }
        }
        return result
    }

    /**
     * 从保存的状态恢复片段/选中/trim/撤销重做栈。片段数据非法时返回 false，
     * 调用方应回退到 [initWithVideo]。片段 id 重新分配（选中状态按下标恢复，
     * 撤销栈按位置操作，均不依赖旧 id），避免进程重建后 nextId 归零撞 id。
     */
    fun restoreState(
        uri: Uri,
        durationMs: Long,
        segmentTimes: LongArray?,
        selectedIndex: Int,
        trimStartMs: Long,
        trimEndMs: Long,
        undoData: LongArray?,
        redoData: LongArray?
    ): Boolean {
        if (durationMs <= 0 || segmentTimes == null ||
            segmentTimes.size < 2 || segmentTimes.size % 2 != 0
        ) {
            return false
        }
        val restored = mutableListOf<VideoSegment>()
        var i = 0
        while (i < segmentTimes.size) {
            val start = segmentTimes[i]
            val end = segmentTimes[i + 1]
            if (start < 0 || end <= start || end > durationMs) return false
            restored.add(VideoSegment.create(startTime = start, endTime = end))
            i += 2
        }

        videoDurationMs = durationMs
        val trimValid = trimStartMs >= 0 && trimEndMs > trimStartMs && trimEndMs <= durationMs
        videoStartTimeMs = if (trimValid) trimStartMs else restored.first().startTime
        videoEndTimeMs = if (trimValid) trimEndMs else restored.last().endTime
        clip = Clip(
            id = "clip_${System.currentTimeMillis()}",
            uri = uri,
            contentLength = 0,
            position = 0,
            trimRange = TimeRange(videoStartTimeMs, videoEndTimeMs)
        )
        segments.clear()
        segments.addAll(restored)
        selectedSegmentIndex = when {
            selectedIndex in restored.indices -> selectedIndex
            selectedIndex < 0 -> -1
            else -> restored.lastIndex
        }
        undoStack.clear()
        undoStack.addAll(decodeStack(undoData, durationMs))
        redoStack.clear()
        redoStack.addAll(decodeStack(redoData, durationMs))
        return true
    }

    fun getSegments(): List<VideoSegment> = segments.toList()
    
    fun getSelectedSegmentIndex(): Int = selectedSegmentIndex
    
    fun getSelectedSegment(): VideoSegment? {
        return if (selectedSegmentIndex >= 0 && selectedSegmentIndex < segments.size) {
            segments[selectedSegmentIndex]
        } else {
            null
        }
    }

    fun selectSegment(index: Int) {
        if (index >= 0 && index < segments.size) {
            selectedSegmentIndex = index
        }
    }

    fun selectSegmentById(segmentId: Long) {
        val index = segments.indexOfFirst { it.id == segmentId }
        if (index >= 0) {
            selectedSegmentIndex = index
        }
    }

    /** 片段按顺序拼接后的总时长（时间轴使用的时间域） */
    fun getCompositionDurationMs(): Long = segments.sumOf { it.endTime - it.startTime }

    /** 第 index 个片段在合成时间轴上的起始时间 */
    fun getCompositionStart(index: Int): Long {
        var acc = 0L
        for (i in 0 until index.coerceAtMost(segments.size)) {
            acc += segments[i].endTime - segments[i].startTime
        }
        return acc
    }

    /** 源视频时间 → 合成时间轴时间（重叠片段取第一个匹配的；落在片段间隙时停在该间隙之前） */
    fun sourceToComposition(sourceMs: Long): Long {
        var acc = 0L
        for (segment in segments) {
            val length = segment.endTime - segment.startTime
            if (sourceMs < segment.startTime) {
                return acc
            }
            if (sourceMs < segment.endTime) {
                return acc + (sourceMs - segment.startTime)
            }
            acc += length
        }
        return acc
    }

    /** 合成时间轴时间 → 源视频时间（用于播放器 seek） */
    fun compositionToSource(compositionMs: Long): Long {
        var acc = 0L
        for (segment in segments) {
            val length = segment.endTime - segment.startTime
            if (compositionMs < acc + length) {
                return segment.startTime + (compositionMs - acc)
            }
            acc += length
        }
        return segments.lastOrNull()?.endTime ?: 0L
    }

    /** 以合成时间轴位置分割：找到该位置所在片段，再按源时间拆开 */
    fun splitAtComposition(compositionMs: Long): Boolean {
        var acc = 0L
        for ((index, segment) in segments.withIndex()) {
            val length = segment.endTime - segment.startTime
            if (compositionMs > acc && compositionMs < acc + length) {
                return splitSegmentAt(index, segment.startTime + (compositionMs - acc))
            }
            acc += length
        }
        return false
    }

    private fun splitSegmentAt(index: Int, sourceMs: Long): Boolean {
        if (index !in segments.indices) return false
        val segment = segments[index]
        if (sourceMs <= segment.startTime || sourceMs >= segment.endTime) return false

        val newSegment1 = VideoSegment.create(startTime = segment.startTime, endTime = sourceMs)
        val newSegment2 = VideoSegment.create(startTime = sourceMs, endTime = segment.endTime)

        segments.removeAt(index)
        segments.add(index, newSegment2)
        segments.add(index, newSegment1)

        undoStack.add(UndoAction.Split(newSegment1, newSegment2, index))
        redoStack.clear()

        selectedSegmentIndex = index
        return true
    }

    fun splitVideo(currentPositionMs: Long): Boolean = splitAtComposition(sourceToComposition(currentPositionMs))

    fun deleteSelectedSegment(): Boolean {
        if (segments.size <= 1) {
            return false
        }

        if (selectedSegmentIndex < 0 || selectedSegmentIndex >= segments.size) {
            return false
        }

        val deletedSegment = segments.removeAt(selectedSegmentIndex)
        undoStack.add(UndoAction.Delete(deletedSegment, selectedSegmentIndex))
        redoStack.clear()

        selectedSegmentIndex = selectedSegmentIndex.coerceAtMost(segments.size - 1)
        
        updatePlayRangeAfterDelete()
        return true
    }
    
    private fun updatePlayRangeAfterDelete() {
        if (segments.isEmpty()) {
            videoStartTimeMs = 0
            videoEndTimeMs = videoDurationMs
            return
        }
        
        // 检查当前的 videoStartTimeMs 和 videoEndTimeMs 是否仍然有效
        // 如果无效，调整到剩余片段的范围内
        val sortedSegments = segments.sortedBy { it.startTime }
        val minValidTime = sortedSegments.first().startTime
        val maxValidTime = sortedSegments.last().endTime
        
        // 只有在原来的范围超出当前有效范围时才调整
        videoStartTimeMs = videoStartTimeMs.coerceAtLeast(minValidTime)
        videoEndTimeMs = videoEndTimeMs.coerceAtMost(maxValidTime)
        
        // 确保开始时间 < 结束时间
        if (videoStartTimeMs >= videoEndTimeMs) {
            videoStartTimeMs = minValidTime
            videoEndTimeMs = maxValidTime
        }
        
        clip?.trimRange = TimeRange(videoStartTimeMs, videoEndTimeMs)
    }

    fun cropToSelectedSegment(): Boolean {
        val selectedSegment = getSelectedSegment() ?: return false
        
        val oldStartTime = videoStartTimeMs
        val oldEndTime = videoEndTimeMs
        
        videoStartTimeMs = selectedSegment.startTime
        videoEndTimeMs = selectedSegment.endTime
        
        if (clip != null) {
            clip!!.trimRange = TimeRange(videoStartTimeMs, videoEndTimeMs)
        }
        
        undoStack.add(UndoAction.Crop(oldStartTime, oldEndTime, videoStartTimeMs, videoEndTimeMs))
        redoStack.clear()
        
        return true
    }

    fun undo(): Boolean {
        val action = undoStack.removeLastOrNull() ?: return false
        
        when (action) {
            is UndoAction.Delete -> {
                segments.add(action.position, action.segment)
                selectedSegmentIndex = action.position
            }
            is UndoAction.Split -> {
                segments.removeAt(action.position)
                segments.removeAt(action.position)
                segments.add(action.position, VideoSegment.create(action.segment1.startTime, action.segment2.endTime))
                selectedSegmentIndex = action.position
            }
            is UndoAction.Crop -> {
                videoStartTimeMs = action.oldStartTime
                videoEndTimeMs = action.oldEndTime
                clip?.trimRange = TimeRange(action.oldStartTime, action.oldEndTime)
            }
        }
        redoStack.add(action)
        return true
    }

    fun redo(): Boolean {
        val action = redoStack.removeLastOrNull() ?: return false
        
        when (action) {
            is UndoAction.Delete -> {
                segments.removeAt(action.position)
                selectedSegmentIndex = selectedSegmentIndex.coerceAtMost(segments.size - 1)
            }
            is UndoAction.Split -> {
                segments.removeAt(action.position)
                segments.add(action.position, action.segment2)
                segments.add(action.position, action.segment1)
                selectedSegmentIndex = action.position
            }
            is UndoAction.Crop -> {
                videoStartTimeMs = action.newStartTime
                videoEndTimeMs = action.newEndTime
                clip?.trimRange = TimeRange(action.newStartTime, action.newEndTime)
            }
        }
        undoStack.add(action)
        return true
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()
    
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun clearHistory() {
        undoStack.clear()
        redoStack.clear()
    }

    fun getTrimRange(): TimeRange {
        return clip?.trimRange ?: TimeRange(videoStartTimeMs, videoEndTimeMs)
    }

    fun resetTrimRange(start: Long, end: Long) {
        videoStartTimeMs = start
        videoEndTimeMs = end
        clip?.trimRange = TimeRange(start, end)
    }

    private companion object {
        const val ACTION_STRIDE = 6
        const val ACTION_DELETE = 0L
        const val ACTION_SPLIT = 1L
        const val ACTION_CROP = 2L
        const val MAX_SAVED_ACTIONS = 100
    }

    sealed class UndoAction {
        data class Delete(val segment: VideoSegment, val position: Int) : UndoAction()
        data class Split(val segment1: VideoSegment, val segment2: VideoSegment, val position: Int) : UndoAction()
        data class Crop(val oldStartTime: Long, val oldEndTime: Long, val newStartTime: Long, val newEndTime: Long) : UndoAction()
    }
}