package com.localconnect.speedtest.chat

import kotlin.math.sqrt

/** Converts recorder amplitude samples into bounded, transport-safe waveform bars. */
object VoiceWaveform {
    const val MAX_BARS = 48
    private const val MIN_VISIBLE_BAR = 0.08f
    private val HEX = Regex("[0-9a-f]+")

    fun normalize(samples: List<Int>, maxBars: Int = MAX_BARS): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        val limit = maxBars.coerceIn(1, MAX_BARS)
        val cleaned = samples.map { it.coerceIn(0, 32_767) }
        val bucketed = if (cleaned.size <= limit) {
            cleaned
        } else {
            List(limit) { index ->
                val start = index * cleaned.size / limit
                val end = ((index + 1) * cleaned.size / limit).coerceAtLeast(start + 1)
                cleaned.subList(start, end).maxOrNull() ?: 0
            }
        }
        val peak = bucketed.maxOrNull()?.coerceAtLeast(1) ?: 1
        return FloatArray(bucketed.size) { index ->
            val relative = bucketed[index].toFloat() / peak
            (MIN_VISIBLE_BAR + sqrt(relative) * (1f - MIN_VISIBLE_BAR)).coerceIn(
                MIN_VISIBLE_BAR,
                1f,
            )
        }
    }

    /** Two lowercase hex characters per bar; 48 bars stay under 100 metadata characters. */
    fun encode(bars: FloatArray): String = bars
        .take(MAX_BARS)
        .joinToString(separator = "") { value ->
            (value.coerceIn(0f, 1f) * 255f).toInt().toString(16).padStart(2, '0')
        }

    fun decode(encoded: String): FloatArray? {
        if (!isValidEncoding(encoded)) return null
        return FloatArray(encoded.length / 2) { index ->
            encoded.substring(index * 2, index * 2 + 2).toInt(16) / 255f
        }
    }

    fun isValidEncoding(encoded: String): Boolean =
        encoded.length in 2..(MAX_BARS * 2) && encoded.length % 2 == 0 && HEX.matches(encoded)

    /** Honest visual fallback for legacy messages that carry no amplitude metadata. */
    fun unavailableBars(): FloatArray = FloatArray(MAX_BARS) { MIN_VISIBLE_BAR }
}
