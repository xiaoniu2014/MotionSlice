package com.hongw.motionphoto.conversion

import org.junit.Assert.assertEquals
import org.junit.Test

class BatchPlannerTest {
    @Test
    fun keepsVideoShorterThanFourSeconds() {
        assertEquals(2_750_000L, BatchPlanner.outputDurationUs(2_750_000L))
    }

    @Test
    fun truncatesVideoLongerThanFourSeconds() {
        assertEquals(4_000_000L, BatchPlanner.outputDurationUs(8_300_000L))
    }
}
