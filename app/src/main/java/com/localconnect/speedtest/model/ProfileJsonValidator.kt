package com.localconnect.speedtest.model

import com.localconnect.speedtest.chat.ChatProtocol
import com.localconnect.speedtest.net.JsonSafety
import org.json.JSONArray
import org.json.JSONObject

/** Strict wire schema for profile JSON received from another device. */
object ProfileJsonValidator {
    private val rootFields = setOf(
        "name", "age", "gender", "emoji", "bio", "interests", "school", "work",
        "hometown", "faith", "lookingFor", "futurePlan", "prompts", "media", "blocks",
        "avatar",
    )
    private val promptFields = setOf("key", "answer", "audio")
    private val mediaFields = setOf("kind", "thumb", "mediaId", "mime", "size", "sha256", "label")
    private val blockFields = setOf("kind", "prompt", "media")

    fun requireValid(json: String) {
        JsonSafety.requireSafeEnvelope(
            json = json,
            maxUtf8Bytes = ChatProtocol.MAX_PROFILE_PAYLOAD,
            maxDepth = MAX_DEPTH,
            maxStringChars = MAX_JSON_STRING_CHARS,
            maxStructuralTokens = MAX_STRUCTURAL_TOKENS,
        )
        val root = JSONObject(json)
        requireOnlyFields(root, rootFields)
        requireString(root, "name", MAX_NAME_CHARS)
        requireInt(root, "age", 0..MAX_AGE)
        requireString(root, "gender", MAX_SHORT_CHARS)
        requireString(root, "emoji", MAX_EMOJI_CHARS)
        requireString(root, "bio", MAX_BIO_CHARS)
        requireString(root, "interests", MAX_INTERESTS_CHARS)
        requireString(root, "school", MAX_DETAIL_CHARS)
        requireString(root, "work", MAX_DETAIL_CHARS)
        requireString(root, "hometown", MAX_DETAIL_CHARS)
        requireString(root, "faith", MAX_CHOICE_CHARS)
        requireString(root, "lookingFor", MAX_CHOICE_CHARS)
        requireString(root, "futurePlan", MAX_CHOICE_CHARS)
        requireString(root, "avatar", MAX_AVATAR_BASE64_CHARS)

        root.optJSONArray("prompts")?.let { validatePrompts(it) }
        root.optJSONArray("media")?.let { validateMediaArray(it) }
        root.optJSONArray("blocks")?.let { validateBlocks(it) }
        requireArrayTypeIfPresent(root, "prompts")
        requireArrayTypeIfPresent(root, "media")
        requireArrayTypeIfPresent(root, "blocks")
    }

    private fun validatePrompts(array: JSONArray) {
        require(array.length() <= UserProfile.MAX_PROMPTS) { "too many profile prompts" }
        for (i in 0 until array.length()) {
            val prompt = array.optJSONObject(i) ?: throw IllegalArgumentException("prompt $i is not an object")
            validatePrompt(prompt)
        }
    }

    private fun validatePrompt(prompt: JSONObject) {
        requireOnlyFields(prompt, promptFields)
        requireString(prompt, "key", MAX_KEY_CHARS)
        requireString(prompt, "answer", MAX_PROMPT_ANSWER_CHARS)
        requireString(prompt, "audio", MAX_PROMPT_AUDIO_BASE64_CHARS)
    }

    private fun validateMediaArray(array: JSONArray) {
        require(array.length() <= UserProfile.MAX_MEDIA) { "too many profile media items" }
        for (i in 0 until array.length()) {
            val media = array.optJSONObject(i) ?: throw IllegalArgumentException("media $i is not an object")
            validateMedia(media)
        }
    }

    private fun validateMedia(media: JSONObject) {
        requireOnlyFields(media, mediaFields)
        requireString(media, "kind", MAX_KEY_CHARS)
        val kind = media.optString("kind")
        require(kind.isBlank() || kind == ProfileMedia.KIND_PHOTO || kind == ProfileMedia.KIND_VIDEO) {
            "unknown profile media kind"
        }
        requireString(media, "thumb", MAX_THUMB_BASE64_CHARS)
        requireString(media, "mediaId", MAX_ID_CHARS)
        requireString(media, "mime", MAX_MIME_CHARS)
        requireLong(media, "size", 0L..ChatProtocol.MAX_FILE_BYTES)
        requireString(media, "sha256", MAX_SHA256_CHARS)
        val sha256 = media.optString("sha256")
        require(sha256.isBlank() || SHA256.matches(sha256)) { "invalid profile media checksum" }
        requireString(media, "label", MAX_DETAIL_CHARS)
    }

    private fun validateBlocks(array: JSONArray) {
        require(array.length() <= UserProfile.MAX_PROMPTS + UserProfile.MAX_MEDIA) {
            "too many profile blocks"
        }
        for (i in 0 until array.length()) {
            val block = array.optJSONObject(i) ?: throw IllegalArgumentException("block $i is not an object")
            requireOnlyFields(block, blockFields)
            val kind = requireString(block, "kind", MAX_KEY_CHARS)
            when (kind) {
                ProfileBlock.KIND_PROMPT -> {
                    val prompt = block.optJSONObject("prompt")
                        ?: throw IllegalArgumentException("prompt block is missing prompt")
                    validatePrompt(prompt)
                    require(!block.has("media")) { "prompt block contains media" }
                }
                ProfileBlock.KIND_MEDIA -> {
                    val media = block.optJSONObject("media")
                        ?: throw IllegalArgumentException("media block is missing media")
                    validateMedia(media)
                    require(!block.has("prompt")) { "media block contains prompt" }
                }
                else -> throw IllegalArgumentException("unknown profile block kind")
            }
        }
    }

    private fun requireOnlyFields(value: JSONObject, allowed: Set<String>) {
        val keys = value.keys()
        var count = 0
        while (keys.hasNext()) {
            val key = keys.next()
            require(key in allowed) { "unknown JSON field: $key" }
            count++
        }
        require(count <= allowed.size) { "too many JSON fields" }
    }

    private fun requireArrayTypeIfPresent(value: JSONObject, key: String) {
        if (value.has(key)) require(value.opt(key) is JSONArray) { "$key must be an array" }
    }

    private fun requireString(value: JSONObject, key: String, maxChars: Int): String {
        if (!value.has(key)) return ""
        val raw = value.opt(key)
        require(raw is String) { "$key must be a string" }
        require(raw.length <= maxChars) { "$key exceeds $maxChars characters" }
        return raw
    }

    private fun requireInt(value: JSONObject, key: String, range: IntRange) {
        if (!value.has(key)) return
        val raw = value.opt(key)
        require(raw is Number) { "$key must be a number" }
        val number = raw.toLong()
        require(raw.toDouble().isFinite() && raw.toDouble() == number.toDouble()) {
            "$key must be an integer"
        }
        require(number in range.first.toLong()..range.last.toLong()) { "$key is out of range" }
    }

    private fun requireLong(value: JSONObject, key: String, range: LongRange) {
        if (!value.has(key)) return
        val raw = value.opt(key)
        require(raw is Number) { "$key must be a number" }
        val number = raw.toLong()
        require(raw.toDouble().isFinite() && raw.toDouble() == number.toDouble()) {
            "$key must be an integer"
        }
        require(number in range) { "$key is out of range" }
    }

    private const val MAX_DEPTH = 8
    private const val MAX_STRUCTURAL_TOKENS = 1024
    private const val MAX_JSON_STRING_CHARS = 2 * 1024 * 1024
    private const val MAX_NAME_CHARS = 64
    private const val MAX_AGE = 130
    private const val MAX_SHORT_CHARS = 32
    private const val MAX_EMOJI_CHARS = 16
    private const val MAX_BIO_CHARS = 2_000
    private const val MAX_INTERESTS_CHARS = 1_000
    private const val MAX_DETAIL_CHARS = 256
    private const val MAX_CHOICE_CHARS = 64
    private const val MAX_KEY_CHARS = 64
    private const val MAX_ID_CHARS = 128
    private const val MAX_MIME_CHARS = 128
    private const val MAX_SHA256_CHARS = 64
    private const val MAX_PROMPT_ANSWER_CHARS = 1_000
    private const val MAX_AVATAR_BASE64_CHARS = 2 * 1024 * 1024
    private const val MAX_PROMPT_AUDIO_BASE64_CHARS = 512 * 1024
    private const val MAX_THUMB_BASE64_CHARS = 256 * 1024
    private val SHA256 = Regex("[0-9a-fA-F]{64}")
}
