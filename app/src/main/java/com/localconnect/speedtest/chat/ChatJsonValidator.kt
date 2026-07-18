package com.localconnect.speedtest.chat

import com.localconnect.speedtest.net.JsonSafety
import org.json.JSONArray
import org.json.JSONObject

data class FileControlMessage(val command: String, val fileId: String, val offset: Long)

data class FileChunkHeader(
    val fileId: String,
    val kind: String,
    val total: Long,
    val offset: Long,
    val sha256: String,
    val durationMs: Int,
    val purpose: String,
    val mediaId: String,
    val waveform: String,
)

/** Field/type/range checks for the small JSON objects carried by ChatProtocol. */
object ChatJsonValidator {
    private val helloFields = setOf("type", "protocol", "platform", "role", "features")
    private val controlFields = setOf("cmd", "fileId", "offset")
    private val chunkFields = setOf(
        "fileId", "kind", "mime", "offset", "total", "sha256", "durationMs", "purpose", "mediaId",
        "waveform",
    )
    private val fileKinds = setOf("voice", "image", "video")
    private val purposes = setOf("chat", "profile")
    private val fileCommands = setOf("REQUEST", "ACK", "NACK")

    fun parseHello(json: String): Set<String> {
        requireEnvelope(json, ChatProtocol.MAX_HELLO_PAYLOAD, MAX_HELLO_STRING_CHARS, 128)
        val root = JSONObject(json)
        requireOnlyFields(root, helloFields)
        require(requireString(root, "type", 16) == "HELLO") { "invalid HELLO type" }
        val protocol = requireLong(root, "protocol", 1L..MAX_PROTOCOL_VERSION)
        require(protocol > 0) { "invalid protocol version" }
        requireString(root, "platform", 32)
        val role = requireString(root, "role", 16)
        require(role == "host" || role == "client") { "invalid HELLO role" }
        val features = root.opt("features")
        require(features is JSONArray) { "HELLO features must be an array" }
        require(features.length() <= MAX_FEATURES) { "too many HELLO features" }
        return buildSet {
            for (i in 0 until features.length()) {
                val feature = features.opt(i)
                require(feature is String && feature.isNotBlank() && feature.length <= MAX_FEATURE_CHARS) {
                    "invalid HELLO feature"
                }
                add(feature)
            }
        }
    }

    fun parseFileControl(json: String): FileControlMessage {
        requireEnvelope(json, ChatProtocol.MAX_FILE_CONTROL_PAYLOAD, MAX_CONTROL_STRING_CHARS, 64)
        val root = JSONObject(json)
        requireOnlyFields(root, controlFields)
        val command = requireString(root, "cmd", 16)
        require(command in fileCommands) { "unknown file control command" }
        val fileId = requireIdentifier(root, "fileId")
        val offset = if (command == "REQUEST") {
            requireLong(root, "offset", 0L..ChatProtocol.MAX_FILE_BYTES)
        } else {
            require(!root.has("offset")) { "ACK/NACK must not contain offset" }
            0L
        }
        return FileControlMessage(command, fileId, offset)
    }

    fun parseFileChunkHeader(json: String): FileChunkHeader {
        requireEnvelope(json, ChatProtocol.MAX_FILE_HEADER_PAYLOAD, MAX_CONTROL_STRING_CHARS, 96)
        val root = JSONObject(json)
        requireOnlyFields(root, chunkFields)
        val fileId = requireIdentifier(root, "fileId")
        val kind = requireString(root, "kind", 16)
        require(kind in fileKinds) { "unknown file kind" }
        if (root.has("mime")) requireString(root, "mime", 128)
        val total = requireLong(root, "total", 1L..ChatProtocol.MAX_FILE_BYTES)
        val offset = requireLong(root, "offset", 0L..total)
        val sha256 = requireString(root, "sha256", 64)
        require(sha256.isBlank() || SHA256.matches(sha256)) { "invalid file checksum" }
        val duration = if (root.has("durationMs")) {
            requireLong(root, "durationMs", 0L..MAX_DURATION_MS).toInt()
        } else {
            0
        }
        val purpose = if (root.has("purpose")) requireString(root, "purpose", 16) else "chat"
        require(purpose in purposes) { "unknown file purpose" }
        val mediaId = if (root.has("mediaId")) requireIdentifier(root, "mediaId") else ""
        if (purpose == "profile") require(mediaId.isNotBlank()) { "profile chunk is missing mediaId" }
        val waveform = if (root.has("waveform")) requireString(root, "waveform", VoiceWaveform.MAX_BARS * 2) else ""
        if (waveform.isNotBlank()) {
            require(kind == "voice") { "waveform is only valid for voice files" }
            require(VoiceWaveform.isValidEncoding(waveform)) { "invalid voice waveform" }
        }
        return FileChunkHeader(fileId, kind, total, offset, sha256, duration, purpose, mediaId, waveform)
    }

    private fun requireEnvelope(json: String, maxBytes: Int, maxStringChars: Int, maxTokens: Int) {
        JsonSafety.requireSafeEnvelope(
            json = json,
            maxUtf8Bytes = maxBytes,
            maxDepth = 3,
            maxStringChars = maxStringChars,
            maxStructuralTokens = maxTokens,
        )
    }

    private fun requireOnlyFields(value: JSONObject, allowed: Set<String>) {
        val keys = value.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(key in allowed) { "unknown JSON field: $key" }
        }
    }

    private fun requireIdentifier(value: JSONObject, key: String): String {
        val id = requireString(value, key, MAX_ID_CHARS)
        require(ID.matches(id)) { "invalid $key" }
        return id
    }

    private fun requireString(value: JSONObject, key: String, maxChars: Int): String {
        require(value.has(key)) { "$key is required" }
        val raw = value.opt(key)
        require(raw is String && raw.length <= maxChars) { "$key must be a bounded string" }
        return raw
    }

    private fun requireLong(value: JSONObject, key: String, range: LongRange): Long {
        require(value.has(key)) { "$key is required" }
        val raw = value.opt(key)
        require(raw is Number) { "$key must be a number" }
        val number = raw.toLong()
        require(raw.toDouble().isFinite() && raw.toDouble() == number.toDouble()) {
            "$key must be an integer"
        }
        require(number in range) { "$key is out of range" }
        return number
    }

    private const val MAX_PROTOCOL_VERSION = 255L
    private const val MAX_FEATURES = 32
    private const val MAX_FEATURE_CHARS = 64
    private const val MAX_HELLO_STRING_CHARS = 128
    private const val MAX_CONTROL_STRING_CHARS = 256
    private const val MAX_ID_CHARS = 128
    private const val MAX_DURATION_MS = 24L * 60 * 60 * 1000
    private val ID = Regex("[A-Za-z0-9._-]{1,$MAX_ID_CHARS}")
    private val SHA256 = Regex("[0-9a-fA-F]{64}")
}
