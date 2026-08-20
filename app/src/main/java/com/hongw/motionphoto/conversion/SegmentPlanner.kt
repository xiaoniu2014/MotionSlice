package com.hongw.motionphoto.conversion

import kotlin.math.ceil

data class TimeRange(val startUs: Long, val endUs: Long) {
    val durationUs: Long get() = endUs - startUs
}

object SegmentPlanner {
    fun idealBoundaries(durationUs: Long, targetDurationUs: Long): List<Long> {
        require(durationUs > 0) { "视频时长无效" }
        require(targetDurationUs > 0) { "片段时长无效" }
        val count = ceil(durationUs.toDouble() / targetDurationUs).toInt().coerceAtLeast(1)
        return (0..count).map { index ->
            if (index == count) durationUs else durationUs * index / count
        }
    }

    fun fromBoundaries(boundaries: List<Long>): List<TimeRange> =
        boundaries.zipWithNext { start, end -> TimeRange(start, end) }
            .filter { it.durationUs > 0 }
}
