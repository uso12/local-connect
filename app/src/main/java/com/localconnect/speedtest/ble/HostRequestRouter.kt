package com.localconnect.speedtest.ble

/**
 * Routes an incoming "please host" request to whichever screen can act on it. The presence
 * advertiser lives in the Discover home, but the request may arrive while THIS phone is itself
 * mid-connect (both users tapped each other) — the home is stopped behind the connect screen then,
 * and silently dropping the request deadlocks both sides in "waiting". The connect screen registers
 * here to arbitrate that crossed case (lexicographically smaller profile name becomes the host,
 * which both phones compute identically from the same two names).
 */
object HostRequestRouter {

    /** Returns true if the request was consumed (no consent page should be shown). */
    @Volatile
    private var handler: ((deviceAddress: String, requesterJson: String?) -> Boolean)? = null

    fun register(h: (String, String?) -> Boolean) {
        handler = h
    }

    fun unregister(h: (String, String?) -> Boolean) {
        if (handler === h) handler = null
    }

    fun dispatch(deviceAddress: String, requesterJson: String?): Boolean =
        handler?.invoke(deviceAddress, requesterJson) == true

    /**
     * Consent gate registered by the Discover home while it's on screen. Returns true if the
     * request was surfaced to the user; false lets the presence service fall back to a
     * notification (app in background / screen locked).
     */
    @Volatile
    var consentHandler: ((deviceAddress: String, requesterJson: String?) -> Boolean)? = null

    fun requestConsent(deviceAddress: String, requesterJson: String?): Boolean =
        consentHandler?.invoke(deviceAddress, requesterJson) == true
}
