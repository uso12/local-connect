package com.localconnect.speedtest.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatJsonValidatorTest {
    @Test
    fun parsesBoundedHello() {
        val features = ChatJsonValidator.parseHello(
            """{"type":"HELLO","protocol":4,"platform":"android","role":"host","features":["file_chunk"]}""",
        )
        assertEquals(setOf("file_chunk"), features)
    }

    @Test
    fun rejectsUnknownHelloFieldsAndRoles() {
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseHello(
                """{"type":"HELLO","protocol":4,"platform":"android","role":"admin","features":[]}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseHello(
                """{"type":"HELLO","protocol":4,"platform":"android","role":"host","features":[],"extra":1}""",
            )
        }
    }

    @Test
    fun fileControlHasAnAllowlistedCommandAndOffset() {
        val request = ChatJsonValidator.parseFileControl(
            """{"cmd":"REQUEST","fileId":"profile-123","offset":64}""",
        )
        assertEquals("REQUEST", request.command)
        assertEquals(64L, request.offset)

        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileControl(
                """{"cmd":"DELETE","fileId":"profile-123","offset":0}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileControl(
                """{"cmd":"REQUEST","fileId":"profile-123","offset":-1}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileControl(
                """{"cmd":"REQUEST","fileId":"profile-123","offset":1.5}""",
            )
        }
    }

    @Test
    fun fileControlAcceptsNackWithoutOffset() {
        val nack = ChatJsonValidator.parseFileControl(
            """{"cmd":"NACK","fileId":"abc-123"}""",
        )
        assertEquals("NACK", nack.command)
        assertEquals("abc-123", nack.fileId)

        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileControl(
                """{"cmd":"NACK","fileId":"abc-123","offset":0}""",
            )
        }
    }

    @Test
    fun fileChunkHeaderChecksRangesAndPurpose() {
        val header = ChatJsonValidator.parseFileChunkHeader(
            """{"fileId":"profile-123","kind":"image","offset":0,"total":10,"sha256":"","purpose":"profile","mediaId":"123"}""",
        )
        assertTrue(header.total == 10L && header.purpose == "profile")

        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileChunkHeader(
                """{"fileId":"x","kind":"image","offset":11,"total":10,"sha256":""}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileChunkHeader(
                """{"fileId":"x","kind":"archive","offset":0,"total":10,"sha256":""}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileChunkHeader(
                """{"fileId":"x","kind":"image","offset":0,"total":${ChatProtocol.MAX_FILE_BYTES + 1},"sha256":""}""",
            )
        }
    }

    @Test
    fun voiceWaveformIsBoundedAndOnlyAllowedOnVoiceChunks() {
        val waveform = VoiceWaveform.encode(floatArrayOf(0.1f, 0.5f, 1f))
        val header = ChatJsonValidator.parseFileChunkHeader(
            """{"fileId":"voice-1","kind":"voice","offset":0,"total":10,"sha256":"","durationMs":900,"waveform":"$waveform"}""",
        )
        assertEquals(waveform, header.waveform)

        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileChunkHeader(
                """{"fileId":"image-1","kind":"image","offset":0,"total":10,"sha256":"","waveform":"$waveform"}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChatJsonValidator.parseFileChunkHeader(
                """{"fileId":"voice-1","kind":"voice","offset":0,"total":10,"sha256":"","waveform":"zz"}""",
            )
        }
    }
}
