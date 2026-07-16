package com.localconnect.speedtest.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatProtocolTest {
    @Test
    fun controlFramesDoNotInheritMediaLimit() {
        assertEquals(16 * 1024, ChatProtocol.maxPayloadFor(ChatProtocol.TYPE_HELLO))
        assertEquals(16 * 1024, ChatProtocol.maxPayloadFor(ChatProtocol.TYPE_TEXT))
        assertEquals(1024, ChatProtocol.maxPayloadFor(ChatProtocol.TYPE_CALL_SIGNAL))
        assertEquals(256 * 1024 * 1024, ChatProtocol.maxPayloadFor(ChatProtocol.TYPE_VIDEO))
    }

    @Test
    fun invalidLengthsAreRejectedBeforeAllocation() {
        assertFalse(ChatProtocol.isPayloadLengthValid(ChatProtocol.TYPE_TEXT, -1))
        assertFalse(
            ChatProtocol.isPayloadLengthValid(
                ChatProtocol.TYPE_TEXT,
                ChatProtocol.MAX_TEXT_PAYLOAD + 1,
            ),
        )
        assertFalse(ChatProtocol.isPayloadLengthValid(ChatProtocol.TYPE_VOICE, 3))
        assertTrue(ChatProtocol.isPayloadLengthValid(ChatProtocol.TYPE_VOICE, 4))
        assertFalse(
            ChatProtocol.isPayloadLengthValid(
                99,
                ChatProtocol.MAX_UNKNOWN_PAYLOAD + 1,
            ),
        )
    }

    @Test
    fun callSignalsAreAllowlisted() {
        assertTrue(ChatProtocol.isKnownCallSignal(ChatProtocol.CALL_INVITE_AUDIO))
        assertTrue(ChatProtocol.isKnownCallSignal(ChatProtocol.CALL_BYE_VIDEO))
        assertFalse(ChatProtocol.isKnownCallSignal("START_ARBITRARY_COMMAND"))
    }

    @Test
    fun fileChunkLayoutBoundsHeaderBeforeAllocation() {
        assertTrue(ChatProtocol.isFileChunkLayoutValid(4 + 32 + 64, 32))
        assertFalse(ChatProtocol.isFileChunkLayoutValid(4 + 32, 32))
        assertFalse(
            ChatProtocol.isFileChunkLayoutValid(
                4 + ChatProtocol.MAX_FILE_HEADER_PAYLOAD + 1,
                ChatProtocol.MAX_FILE_HEADER_PAYLOAD + 1,
            ),
        )
        assertFalse(ChatProtocol.isFileChunkLayoutValid(Int.MAX_VALUE, 32))
    }
}
