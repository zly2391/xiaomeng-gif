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

    fun initWithVideo(uri: Uri, durationMs: Long) {
        videoDurationMs = durationMs
        videoStartTimeMs = 0
        videoEndTimeMs = durationMs
        
        clip = Clip(
            id = "clip_${System.currentTimeMillis()}",
            uri = uri,
            contentLength = 0,
            position = 0,
            trimRange = TimeRange(0, durationMs)
        )
        
        segments.clear()
        segments.add(VideoSegment.create(startTime = 0, endTime = durationMs))
        selectedSegmentIndex = 0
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

    sealed class UndoAction {
        data class Delete(val segment: VideoSegment, val position: Int) : UndoAction()
        data class Split(val segment1: VideoSegment, val segment2: VideoSegment, val position: Int) : UndoAction()
        data class Crop(val oldStartTime: Long, val oldEndTime: Long, val newStartTime: Long, val newEndTime: Long) : UndoAction()
    }
}