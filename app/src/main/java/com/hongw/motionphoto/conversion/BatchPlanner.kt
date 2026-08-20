package com.hongw.motionphoto.conversion

object BatchPlanner {
    const val MAX_ITEMS = 30
    const val MAX_DURATION_US = 4_000_000L

    fun outputDurationUs(inputDurationUs: Long): Long {
        require(inputDurationUs > 0) { "视频时长无效" }
        return inputDurationUs.coerceAtMost(MAX_DURATION_US)
    }
}
