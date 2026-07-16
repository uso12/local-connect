package com.localconnect.speedtest

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PeerProfileUpdateBusTest {
    private val requestId = "request"

    @After
    fun tearDown() {
        PeerProfileUpdateBus.clear(requestId)
    }

    @Test
    fun observerGetsFallbackThenCompletedProfile() {
        val states = mutableListOf<PeerProfileUpdateBus.State>()
        PeerProfileUpdateBus.begin(requestId, "fallback")

        PeerProfileUpdateBus.observe(requestId, states::add)
        PeerProfileUpdateBus.complete(requestId, "full")

        assertEquals(
            listOf(
                PeerProfileUpdateBus.State("fallback", loading = true),
                PeerProfileUpdateBus.State("full", loading = false),
            ),
            states,
        )
    }

    @Test
    fun completionWhileDetachedIsDeliveredWhenObserverReturns() {
        val states = mutableListOf<PeerProfileUpdateBus.State>()
        PeerProfileUpdateBus.begin(requestId, "fallback")
        PeerProfileUpdateBus.complete(requestId, "full")

        PeerProfileUpdateBus.observe(requestId, states::add)

        assertEquals(listOf(PeerProfileUpdateBus.State("full", loading = false)), states)
    }

    @Test
    fun failedFetchKeepsFallbackAndStopsLoading() {
        val states = mutableListOf<PeerProfileUpdateBus.State>()
        PeerProfileUpdateBus.begin(requestId, "fallback")
        PeerProfileUpdateBus.observe(requestId, states::add)

        PeerProfileUpdateBus.complete(requestId, null)

        assertEquals(PeerProfileUpdateBus.State("fallback", loading = false), states.last())
    }

    @Test
    fun missingRequestCannotBeObservedAfterProcessRecreation() {
        assertFalse(PeerProfileUpdateBus.observe(requestId) { })
    }
}
