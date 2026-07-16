package com.localconnect.speedtest.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertiserRecoveryPolicyTest {
    private val policy = AdvertiserRecoveryPolicy(
        startCallbackTimeoutMs = 100,
        failedRetryDelayMs = 200,
        profileQuietPeriodMs = 30,
        connectedClientGraceMs = 80,
    )

    @Test
    fun healthyIdleAdvertiserIsNeverPeriodicallyRebuilt() {
        assertNull(policy.recoveryReason(snapshot(), nowMs = 10_000))
    }

    @Test
    fun completedProfileWaitsForDisconnectAndQuietPeriod() {
        val reading = snapshot(generation = 1, completedAt = 50, clients = 1)
        assertNull(policy.recoveryReason(reading, nowMs = 100))

        val disconnected = reading.copy(connectedClients = 0, lastClientDisconnectedAtMs = 105)
        assertNull(policy.recoveryReason(disconnected, nowMs = 120))
        assertEquals(
            AdvertiserRecoveryReason.PROFILE_SESSION_COMPLETED,
            policy.recoveryReason(disconnected, nowMs = 135),
        )
    }

    @Test
    fun completedProfileRecoversOnceWhenStackNeverReportsDisconnect() {
        val snapshot = snapshot(generation = 2, completedAt = 50, clients = 1)
        assertEquals(
            AdvertiserRecoveryReason.PROFILE_SESSION_COMPLETED,
            policy.recoveryReason(snapshot, nowMs = 130),
        )
        policy.markRecoveryAttempt(snapshot)
        assertNull(policy.recoveryReason(snapshot, nowMs = 1_000))
    }

    @Test
    fun startTimeoutAndFailureUseIndependentDelays() {
        assertEquals(
            AdvertiserRecoveryReason.START_CALLBACK_TIMEOUT,
            policy.recoveryReason(snapshot(state = AdvertiserState.STARTING), nowMs = 100),
        )
        assertNull(policy.recoveryReason(snapshot(state = AdvertiserState.FAILED), nowMs = 199))
        assertEquals(
            AdvertiserRecoveryReason.START_FAILED,
            policy.recoveryReason(snapshot(state = AdvertiserState.FAILED), nowMs = 200),
        )
    }

    private fun snapshot(
        state: AdvertiserState = AdvertiserState.STARTED,
        generation: Long = 0,
        completedAt: Long = 0,
        clients: Int = 0,
    ) = AdvertiserHealthSnapshot(
        state = state,
        stateChangedAtMs = 0,
        completedProfileGeneration = generation,
        lastProfileCompletedAtMs = completedAt,
        connectedClients = clients,
        lastClientDisconnectedAtMs = 0,
    )
}
