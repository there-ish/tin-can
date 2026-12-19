package com.thereish.tincan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DelayTrackerTest {
    @Test fun emptyHasNoValue() = assertNull(DelayTracker().smoothed)

    @Test fun medianOfWindow() {
        val t = DelayTracker(window = 3)
        listOf(10.0, 4.0, 3.0, 5.0).forEach { t.add(it) } // 10 drops out of the window
        assertEquals(4.0, t.smoothed!!, 1e-9)
    }

    @Test fun evenCountAveragesMiddle() {
        val t = DelayTracker(window = 4)
        listOf(2.0, 4.0, 6.0, 8.0).forEach { t.add(it) }
        assertEquals(5.0, t.smoothed!!, 1e-9)
    }

    @Test fun ignoresImplausibleSamples() {
        val t = DelayTracker()
        t.add(3.0); t.add(500.0); t.add(-30.0); t.add(Double.NaN)
        assertEquals(3.0, t.smoothed!!, 1e-9)
    }

    @Test fun resetClears() {
        val t = DelayTracker(); t.add(3.0); t.reset()
        assertNull(t.smoothed)
    }
}
