package com.localconnect.speedtest.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RadarCapacityPolicyTest {
    @Test
    fun crowdWithinCapacityShowsEveryPeer() {
        assertEquals(RadarCapacity(8, 0), RadarCapacityPolicy.calculate(8))
    }

    @Test
    fun overflowReservesOneSlotForTruthfulCount() {
        assertEquals(RadarCapacity(7, 3), RadarCapacityPolicy.calculate(10))
    }

    @Test
    fun emptyAndNegativeInputAreSafe() {
        assertEquals(RadarCapacity(0, 0), RadarCapacityPolicy.calculate(-2))
    }
}
