package com.localconnect.speedtest.ble

/**
 * Process-wide ownership for BLE scans.
 *
 * Android exposes one scanner per adapter, while the radar and connection screens each own a
 * [BleScanner]. Transitions between those screens used to leave two low-latency scans briefly
 * active. A new owner now synchronously revokes the previous lease before touching the adapter.
 */
internal object ScanCoordinator {
    private data class Lease(val owner: Any, val onRevoked: () -> Unit)

    private val lock = Any()
    private var active: Lease? = null

    fun acquire(owner: Any, onRevoked: () -> Unit) {
        val previous = synchronized(lock) {
            val current = active
            if (current?.owner === owner) {
                active = Lease(owner, onRevoked)
                null
            } else {
                active = Lease(owner, onRevoked)
                current
            }
        }
        previous?.onRevoked?.invoke()
    }

    fun release(owner: Any) {
        synchronized(lock) {
            if (active?.owner === owner) active = null
        }
    }

    internal fun resetForTest() {
        synchronized(lock) { active = null }
    }
}
