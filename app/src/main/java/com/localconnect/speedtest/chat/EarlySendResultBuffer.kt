package com.localconnect.speedtest.chat

import java.util.Collections

/**
 * Holds an ACK/NACK that arrives before the media sender registers its completion callback.
 *
 * Success cannot be represented by a nullable map value: `Map.remove(key)?.let { ... }` cannot
 * distinguish a missing key from a present key whose value is null. Keeping the status in a
 * non-null value preserves early ACKs instead of turning them into false timeout failures.
 */
internal class EarlySendResultBuffer {
    data class Result(val ok: Boolean, val error: String?)

    private val results = Collections.synchronizedMap(mutableMapOf<String, Result>())

    fun record(fileId: String, ok: Boolean, error: String?) {
        results[fileId] = Result(ok, error)
    }

    fun take(fileId: String): Result? = results.remove(fileId)
}
