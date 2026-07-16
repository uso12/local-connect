package com.localconnect.speedtest.ble

internal enum class AdvertiserState {
    STOPPED,
    STARTING,
    STARTED,
    FAILED,
}

internal data class AdvertiserHealthSnapshot(
    val state: AdvertiserState,
    val stateChangedAtMs: Long,
    val completedProfileGeneration: Long,
    val lastProfileCompletedAtMs: Long,
    val connectedClients: Int,
    val lastClientDisconnectedAtMs: Long,
)

internal enum class AdvertiserRecoveryReason {
    START_CALLBACK_TIMEOUT,
    START_FAILED,
    PROFILE_SESSION_COMPLETED,
}

/** Pure policy kept separate from Android BLE APIs so recovery decisions are deterministic. */
internal class AdvertiserRecoveryPolicy(
    private val startCallbackTimeoutMs: Long = 10_000L,
    private val failedRetryDelayMs: Long = 20_000L,
    private val profileQuietPeriodMs: Long = 3_000L,
    private val connectedClientGraceMs: Long = 10_000L,
) {
    private var recoveredProfileGeneration = 0L

    fun recoveryReason(snapshot: AdvertiserHealthSnapshot, nowMs: Long): AdvertiserRecoveryReason? {
        val stateAge = (nowMs - snapshot.stateChangedAtMs).coerceAtLeast(0L)
        when (snapshot.state) {
            AdvertiserState.STARTING -> if (stateAge >= startCallbackTimeoutMs) {
                return AdvertiserRecoveryReason.START_CALLBACK_TIMEOUT
            }
            AdvertiserState.FAILED -> if (stateAge >= failedRetryDelayMs) {
                return AdvertiserRecoveryReason.START_FAILED
            }
            AdvertiserState.STOPPED -> return null
            AdvertiserState.STARTED -> Unit
        }

        if (snapshot.completedProfileGeneration <= recoveredProfileGeneration) return null
        val sessionSettledAt = maxOf(
            snapshot.lastProfileCompletedAtMs,
            snapshot.lastClientDisconnectedAtMs,
        )
        val sessionSettled = if (snapshot.connectedClients == 0) {
            nowMs - sessionSettledAt >= profileQuietPeriodMs
        } else {
            nowMs - snapshot.lastProfileCompletedAtMs >= connectedClientGraceMs
        }
        return if (sessionSettled) AdvertiserRecoveryReason.PROFILE_SESSION_COMPLETED else null
    }

    fun markRecoveryAttempt(snapshot: AdvertiserHealthSnapshot) {
        recoveredProfileGeneration = maxOf(
            recoveredProfileGeneration,
            snapshot.completedProfileGeneration,
        )
    }
}
