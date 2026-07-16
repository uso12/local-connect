package com.localconnect.speedtest.chat

/** User-facing chat connection states; protocol/debug messages never become header copy. */
internal enum class ChatLinkUiState(
    val peerOnline: Boolean,
    val showBanner: Boolean,
    val callsAvailable: Boolean,
) {
    CONNECTING(peerOnline = false, showBanner = true, callsAvailable = false),
    SYNCING_PROFILE(peerOnline = true, showBanner = false, callsAvailable = true),
    CONNECTED(peerOnline = true, showBanner = false, callsAvailable = true),
    RECOVERING(peerOnline = false, showBanner = true, callsAvailable = false),
}
