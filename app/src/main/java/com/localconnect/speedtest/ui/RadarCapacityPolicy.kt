package com.localconnect.speedtest.ui

internal data class RadarCapacity(val visiblePeers: Int, val hiddenPeers: Int)

/** Reserves the last radar slot for a truthful +N indicator when the crowd exceeds capacity. */
internal object RadarCapacityPolicy {
    fun calculate(totalPeers: Int, maxSlots: Int = 8): RadarCapacity {
        val total = totalPeers.coerceAtLeast(0)
        val slots = maxSlots.coerceAtLeast(2)
        return if (total <= slots) {
            RadarCapacity(visiblePeers = total, hiddenPeers = 0)
        } else {
            RadarCapacity(visiblePeers = slots - 1, hiddenPeers = total - (slots - 1))
        }
    }
}
