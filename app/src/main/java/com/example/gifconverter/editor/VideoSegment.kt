package com.example.gifconverter.editor

data class VideoSegment(
    val id: Long,
    val startTime: Long,
    val endTime: Long,
    var isSelected: Boolean = false
) {
    val duration: Long
        get() = endTime - startTime

    companion object {
        private var nextId = 0L

        fun create(startTime: Long, endTime: Long): VideoSegment {
            return VideoSegment(id = nextId++, startTime = startTime, endTime = endTime)
        }
    }
}