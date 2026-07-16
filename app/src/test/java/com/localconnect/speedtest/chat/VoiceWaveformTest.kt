package com.localconnect.speedtest.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWaveformTest {
    @Test
    fun normalizationKeepsRealRelativeShapeAndBoundsSize() {
        val raw = List(96) { index -> if (index in 40..55) 20_000 else 800 }
        val bars = VoiceWaveform.normalize(raw)

        assertEquals(VoiceWaveform.MAX_BARS, bars.size)
        assertTrue(bars.all { it in 0f..1f })
        assertTrue(bars.sliceArray(20..27).average() > bars.sliceArray(0..7).average())
    }

    @Test
    fun boundedHexEncodingRoundTrips() {
        val source = floatArrayOf(0.08f, 0.25f, 0.5f, 0.75f, 1f)
        val encoded = VoiceWaveform.encode(source)
        val decoded = VoiceWaveform.decode(encoded)

        assertTrue(VoiceWaveform.isValidEncoding(encoded))
        assertNotNull(decoded)
        assertEquals(source.size, decoded?.size)
        source.indices.forEach { index ->
            assertEquals(source[index].toDouble(), decoded!![index].toDouble(), 1.0 / 255.0)
        }
    }

    @Test
    fun malformedOrOversizedMetadataIsRejected() {
        assertEquals(null, VoiceWaveform.decode(""))
        assertEquals(null, VoiceWaveform.decode("xyz"))
        assertEquals(null, VoiceWaveform.decode("aa".repeat(VoiceWaveform.MAX_BARS + 1)))
    }
}
