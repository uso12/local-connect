package com.localconnect.speedtest.ble

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanCoordinatorTest {
    @After
    fun tearDown() = ScanCoordinator.resetForTest()

    @Test
    fun newOwnerSynchronouslyRevokesPreviousOwner() {
        val first = Any()
        var revocations = 0
        ScanCoordinator.acquire(first) { revocations++ }

        ScanCoordinator.acquire(Any()) { }

        assertEquals(1, revocations)
    }

    @Test
    fun releasingOldOwnerDoesNotRevokeCurrentLease() {
        val first = Any()
        val second = Any()
        var secondRevocations = 0
        ScanCoordinator.acquire(first) { }
        ScanCoordinator.acquire(second) { secondRevocations++ }

        ScanCoordinator.release(first)
        ScanCoordinator.acquire(Any()) { }

        assertEquals(1, secondRevocations)
    }

    @Test
    fun reacquiringSameOwnerDoesNotRevokeItself() {
        val owner = Any()
        var revocations = 0
        ScanCoordinator.acquire(owner) { revocations++ }

        ScanCoordinator.acquire(owner) { revocations++ }

        assertEquals(0, revocations)
    }
}
