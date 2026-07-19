package com.localconnect.speedtest.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EarlySendResultBufferTest {
    @Test
    fun preservesEarlyAckWithNullError() {
        val buffer = EarlySendResultBuffer()

        buffer.record("file-ack", ok = true, error = null)

        assertEquals(
            EarlySendResultBuffer.Result(ok = true, error = null),
            buffer.take("file-ack"),
        )
        assertNull(buffer.take("file-ack"))
    }

    @Test
    fun preservesEarlyNackReason() {
        val buffer = EarlySendResultBuffer()

        buffer.record("file-nack", ok = false, error = "checksum")

        assertEquals(
            EarlySendResultBuffer.Result(ok = false, error = "checksum"),
            buffer.take("file-nack"),
        )
    }
}
