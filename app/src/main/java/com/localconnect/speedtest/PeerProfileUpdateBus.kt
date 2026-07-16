package com.localconnect.speedtest

/**
 * Process-local handoff for progressively loading an incoming requester's BLE profile.
 *
 * The consent Activity must open immediately with the small request payload, while the radar's
 * existing [com.localconnect.speedtest.ble.BleScanner] keeps reading the avatar preview. Keeping
 * this state out of an Intent also avoids copying a potentially large base64 preview through
 * Binder. Entries live only for the lifetime of the consent screen.
 */
object PeerProfileUpdateBus {
    data class State(val profileJson: String?, val loading: Boolean)

    private data class Entry(
        var state: State,
        var observer: ((State) -> Unit)? = null,
    )

    private val entries = mutableMapOf<String, Entry>()

    @Synchronized
    fun begin(requestId: String, fallbackJson: String?) {
        entries[requestId] = Entry(State(fallbackJson, loading = true))
    }

    fun observe(requestId: String, observer: (State) -> Unit): Boolean {
        val state = synchronized(this) {
            val entry = entries[requestId] ?: return false
            entry.observer = observer
            entry.state
        }
        observer(state)
        return true
    }

    fun complete(requestId: String, profileJson: String?) {
        val notification = synchronized(this) {
            val entry = entries[requestId] ?: return
            entry.state = State(profileJson ?: entry.state.profileJson, loading = false)
            entry.observer?.let { it to entry.state }
        }
        notification?.first?.invoke(notification.second)
    }

    @Synchronized
    fun removeObserver(requestId: String) {
        entries[requestId]?.observer = null
    }

    @Synchronized
    fun clear(requestId: String) {
        entries.remove(requestId)
    }
}
