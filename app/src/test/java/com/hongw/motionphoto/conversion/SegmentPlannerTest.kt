package com.hongw.motionphoto.conversion

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentPlannerTest {
    @Test
    fun tenSecondsAtThreeSecondsCreatesFourEqualSegments() {
        val boundaries = SegmentPlanner.idealBoundaries(10_000_000, 3_000_000)
        assertEquals(listOf(0L, 2_500_000L, 5_000_000L, 7_500_000L, 10_000_000L), boundaries)
    }

    @Test
    fun shortVideoStillCreatesOneSegment() {
        assertEquals(listOf(0L, 800_000L), SegmentPlanner.idealBoundaries(800_000, 3_000_000))
    }
}
