package com.localconnect.speedtest.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerIdentityTest {

    @Test
    fun `v2 identity round trips stable id role and utf8 name`() {
        val payload = PeerIdentity.pack("0102a0ff", "😀 rui", PeerIdentity.Role.HOST)

        assertTrue(payload.size <= 19)
        assertEquals(
            PeerIdentity.AdvInfo("0102a0ff", "😀 rui", PeerIdentity.Role.HOST),
            PeerIdentity.unpack(payload),
        )
    }

    @Test
    fun `name truncation never splits an utf8 code point`() {
        val info = PeerIdentity.unpack(
            PeerIdentity.pack("01020304", "你好世界你好世界", PeerIdentity.Role.PRESENCE),
        )

        assertEquals("你好世界", info.name)
        assertEquals(PeerIdentity.Role.PRESENCE, info.role)
    }

    @Test
    fun `v1 service data remains readable with unknown role`() {
        val payload = byteArrayOf(0x01, 0x01, 0x02, 0x03, 0x04) + "rui".toByteArray()

        assertEquals(
            PeerIdentity.AdvInfo("01020304", "rui", PeerIdentity.Role.UNKNOWN),
            PeerIdentity.unpack(payload),
        )
    }

    @Test
    fun `primary routing hint identifies host without scan response`() {
        val payload = PeerIdentity.packRouting("0102a0ff", PeerIdentity.Role.HOST)

        assertEquals(5, payload.size)
        assertEquals(
            PeerIdentity.AdvInfo("0102a0ff", "", PeerIdentity.Role.HOST),
            PeerIdentity.unpackRouting(payload),
        )
    }
}
