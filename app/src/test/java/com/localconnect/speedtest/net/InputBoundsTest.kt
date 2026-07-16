package com.localconnect.speedtest.net

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class InputBoundsTest {
    @Test
    fun boundedReaderAcceptsExactLimitAndCrLf() {
        val input = ByteArrayInputStream("hello\nnext\r\n".toByteArray())
        assertEquals("hello", BoundedLineReader.readUtf8Line(input, 5))
        assertEquals("next", BoundedLineReader.readUtf8Line(input, 5))
        assertNull(BoundedLineReader.readUtf8Line(input, 4))
    }

    @Test
    fun boundedReaderRejectsOversizeBeforeNewline() {
        val input = ByteArrayInputStream("123456\n".toByteArray())
        assertThrows(IOException::class.java) {
            BoundedLineReader.readUtf8Line(input, 5)
        }
    }

    @Test
    fun boundedReaderRejectsMalformedUtf8AndNul() {
        assertThrows(IOException::class.java) {
            BoundedLineReader.readUtf8Line(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28, 10)), 8)
        }
        assertThrows(IOException::class.java) {
            BoundedLineReader.readUtf8Line(ByteArrayInputStream(byteArrayOf('a'.code.toByte(), 0, 10)), 8)
        }
    }

    @Test
    fun jsonEnvelopeRejectsDepthAndIncompleteStrings() {
        assertThrows(IllegalArgumentException::class.java) {
            JsonSafety.requireSafeEnvelope("{\"a\":{\"b\":{}}}", 128, 2, 32, 32)
        }
        assertThrows(IllegalArgumentException::class.java) {
            JsonSafety.requireSafeEnvelope("{\"a\":\"unterminated}", 128, 4, 32, 32)
        }
    }

    @Test
    fun utf8LengthCountsSupplementaryCharacters() {
        assertEquals(1, JsonSafety.utf8Length("a"))
        assertEquals(3, JsonSafety.utf8Length("中"))
        assertEquals(4, JsonSafety.utf8Length("😀"))
    }
}
