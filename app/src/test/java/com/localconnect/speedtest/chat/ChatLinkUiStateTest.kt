package com.localconnect.speedtest.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLinkUiStateTest {
    @Test
    fun disconnectedStatesShowBannerAndDisableCalls() {
        listOf(ChatLinkUiState.CONNECTING, ChatLinkUiState.RECOVERING).forEach { state ->
            assertTrue(state.showBanner)
            assertFalse(state.peerOnline)
            assertFalse(state.callsAvailable)
        }
    }

    @Test
    fun connectedSocketCanCallWhileProfileFinishes() {
        assertTrue(ChatLinkUiState.SYNCING_PROFILE.peerOnline)
        assertTrue(ChatLinkUiState.SYNCING_PROFILE.callsAvailable)
        assertFalse(ChatLinkUiState.SYNCING_PROFILE.showBanner)
    }

    @Test
    fun fullyConnectedStateUsesCompactHeaderOnly() {
        assertTrue(ChatLinkUiState.CONNECTED.peerOnline)
        assertTrue(ChatLinkUiState.CONNECTED.callsAvailable)
        assertFalse(ChatLinkUiState.CONNECTED.showBanner)
    }
}
