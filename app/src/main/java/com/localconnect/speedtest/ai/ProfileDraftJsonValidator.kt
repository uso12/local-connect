package com.localconnect.speedtest.ai

import org.json.JSONObject

/** Strict, bounded validation of the app-owned gateway response before it can touch profile state. */
object ProfileDraftJsonValidator {
    const val MAX_RESPONSE_BYTES = 64 * 1024
    const val MAX_NOTES_CHARS = 1_000
    const val MAX_BIO_CHARS = 80
    const val MAX_INTERESTS_CHARS = 60
    const val MAX_WORK_CHARS = 48
    const val MAX_SCHOOL_CHARS = 48
    const val MAX_HOMETOWN_CHARS = 32
    const val MAX_PROMPT_ANSWER_CHARS = 160
    const val MAX_PROMPTS = 3

    val allowedPromptKeys = setOf(
        "together_we_could",
        "simple_pleasures",
        "green_flags",
        "two_truths",
        "best_trip",
        "teach_me",
        "dating_goal",
        "unusual_skill",
        "perfect_sunday",
    )

    fun parse(payload: ByteArray): AiResult.ProfileDraftResult {
        if (payload.size > MAX_RESPONSE_BYTES) invalid("response too large")
        val root = runCatching { JSONObject(payload.toString(Charsets.UTF_8)) }
            .getOrElse { invalid("invalid JSON") }
        requireExactKeys(root, setOf("draft", "processing"), "root")

        val draftJson = root.optJSONObject("draft") ?: invalid("draft must be an object")
        requireExactKeys(
            draftJson,
            setOf("bio", "interests", "work", "school", "hometown", "prompts"),
            "draft",
        )
        val promptsJson = draftJson.optJSONArray("prompts") ?: invalid("prompts must be an array")
        if (promptsJson.length() > MAX_PROMPTS) invalid("too many prompts")
        val prompts = buildList {
            repeat(promptsJson.length()) { index ->
                val item = promptsJson.optJSONObject(index) ?: invalid("prompt must be an object")
                requireExactKeys(item, setOf("key", "answer"), "prompt")
                val key = boundedString(item, "key", 32)
                if (key !in allowedPromptKeys) invalid("unsupported prompt key")
                val answer = boundedString(item, "answer", MAX_PROMPT_ANSWER_CHARS)
                if (answer.isBlank()) invalid("prompt answer must not be blank")
                add(ProfilePromptDraft(key, answer))
            }
        }
        if (prompts.map { it.key }.distinct().size != prompts.size) invalid("duplicate prompt key")

        val processing = root.optJSONObject("processing") ?: invalid("processing must be an object")
        requireExactKeys(processing, setOf("location", "provider", "model"), "processing")
        if (boundedString(processing, "location", 16) != "cloud") invalid("unexpected processing location")
        val bio = boundedString(draftJson, "bio", MAX_BIO_CHARS)
        val interests = boundedString(draftJson, "interests", MAX_INTERESTS_CHARS)
        val work = boundedString(draftJson, "work", MAX_WORK_CHARS)
        val school = boundedString(draftJson, "school", MAX_SCHOOL_CHARS)
        val hometown = boundedString(draftJson, "hometown", MAX_HOMETOWN_CHARS)
        if (listOf(bio, interests, work, school, hometown).all { it.isBlank() } && prompts.isEmpty()) {
            invalid("draft has no suggestions")
        }
        val provider = boundedString(processing, "provider", 32)
        val model = boundedString(processing, "model", 64)
        if (provider.isBlank() || model.isBlank()) invalid("processing metadata must not be blank")
        return AiResult.ProfileDraftResult(
            draft = ProfileDraft(
                bio = bio,
                interests = interests,
                work = work,
                school = school,
                hometown = hometown,
                prompts = prompts,
            ),
            provider = provider,
            model = model,
        )
    }

    private fun boundedString(json: JSONObject, key: String, maxChars: Int): String {
        if (!json.has(key) || json.isNull(key) || json.opt(key) !is String) invalid("$key must be a string")
        val value = json.getString(key).trim()
        if (value.length > maxChars) invalid("$key exceeds $maxChars characters")
        return value
    }

    private fun requireExactKeys(json: JSONObject, expected: Set<String>, label: String) {
        val actual = buildSet {
            val keys = json.keys()
            while (keys.hasNext()) add(keys.next())
        }
        if (actual != expected) invalid("unexpected $label fields")
    }

    private fun invalid(message: String): Nothing =
        throw AiGatewayException(AiFailure.INVALID_RESPONSE, message)
}
