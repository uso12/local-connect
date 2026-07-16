package com.localconnect.speedtest.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Reads one UTF-8 line without allowing BufferedReader.readLine() to grow without a limit. */
object BoundedLineReader {
    @Throws(IOException::class)
    fun readUtf8Line(input: InputStream, maxBytes: Int): String? {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val bytes = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        while (true) {
            when (val next = input.read()) {
                -1 -> {
                    if (bytes.size() == 0) return null
                    return decode(bytes.toByteArray())
                }
                '\n'.code -> {
                    val raw = bytes.toByteArray()
                    val length = if (raw.isNotEmpty() && raw.last() == '\r'.code.toByte()) {
                        raw.size - 1
                    } else {
                        raw.size
                    }
                    return decode(raw.copyOf(length))
                }
                0 -> throw IOException("NUL is not allowed in a signal line")
                else -> {
                    if (bytes.size() >= maxBytes) {
                        throw IOException("signal line exceeds $maxBytes bytes")
                    }
                    bytes.write(next)
                }
            }
        }
    }

    private fun decode(bytes: ByteArray): String =
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
}

/** Cheap checks that run before a JSON parser sees attacker-controlled nesting or huge tokens. */
object JsonSafety {
    fun requireSafeEnvelope(
        json: String,
        maxUtf8Bytes: Int,
        maxDepth: Int,
        maxStringChars: Int,
        maxStructuralTokens: Int,
    ) {
        require(utf8Length(json) <= maxUtf8Bytes) { "JSON exceeds $maxUtf8Bytes UTF-8 bytes" }
        require(maxDepth > 0 && maxStringChars >= 0 && maxStructuralTokens > 0)

        var depth = 0
        var tokens = 0
        var inString = false
        var escaped = false
        var stringChars = 0
        var sawRoot = false

        for (ch in json) {
            if (inString) {
                if (escaped) {
                    escaped = false
                    continue
                }
                when (ch) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                    else -> {
                        require(ch.code >= 0x20) { "unescaped control character in JSON string" }
                        stringChars++
                        require(stringChars <= maxStringChars) {
                            "JSON string exceeds $maxStringChars characters"
                        }
                    }
                }
                continue
            }

            when (ch) {
                '"' -> {
                    inString = true
                    stringChars = 0
                }
                '{', '[' -> {
                    if (!sawRoot) {
                        require(ch == '{') { "JSON root must be an object" }
                        sawRoot = true
                    }
                    depth++
                    tokens++
                    require(depth <= maxDepth) { "JSON nesting exceeds $maxDepth" }
                }
                '}', ']' -> {
                    depth--
                    tokens++
                    require(depth >= 0) { "unbalanced JSON closing token" }
                }
                ',', ':' -> tokens++
            }
            require(tokens <= maxStructuralTokens) {
                "JSON structure exceeds $maxStructuralTokens tokens"
            }
        }

        require(sawRoot && depth == 0 && !inString && !escaped) { "incomplete JSON object" }
    }

    fun utf8Length(value: String): Int {
        var bytes = 0
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when {
                ch.code <= 0x7f -> bytes += 1
                ch.code <= 0x7ff -> bytes += 2
                Character.isHighSurrogate(ch) -> {
                    require(i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                        "unpaired UTF-16 surrogate"
                    }
                    bytes += 4
                    i++
                }
                Character.isLowSurrogate(ch) -> throw IllegalArgumentException("unpaired UTF-16 surrogate")
                else -> bytes += 3
            }
            i++
        }
        return bytes
    }
}
