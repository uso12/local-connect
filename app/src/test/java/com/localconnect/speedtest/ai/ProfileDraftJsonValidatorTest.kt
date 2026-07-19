package com.localconnect.speedtest.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProfileDraftJsonValidatorTest {
    @Test
    fun acceptsStrictBoundedDraft() {
        val result = ProfileDraftJsonValidator.parse(validPayload().toString().toByteArray())
        assertEquals("Coffee and climbing", result.draft.bio)
        assertEquals("simple_pleasures", result.draft.prompts.single().key)
        assertEquals("gpt-5.6-luna", result.model)
    }

    @Test
    fun rejectsUnknownRootField() {
        val payload = validPayload().put("rawPrompt", "should never arrive")
        assertThrows(AiGatewayException::class.java) {
            ProfileDraftJsonValidator.parse(payload.toString().toByteArray())
        }
    }

    @Test
    fun rejectsUnsupportedPromptKey() {
        val payload = validPayload().apply {
            getJSONObject("draft").getJSONArray("prompts").getJSONObject(0)
                .put("key", "provider_invented_key")
        }
        assertThrows(AiGatewayException::class.java) {
            ProfileDraftJsonValidator.parse(payload.toString().toByteArray())
        }
    }

    @Test
    fun rejectsOversizedField() {
        val payload = validPayload()
        payload.getJSONObject("draft").put("bio", "x".repeat(ProfileDraftJsonValidator.MAX_BIO_CHARS + 1))
        assertThrows(AiGatewayException::class.java) {
            ProfileDraftJsonValidator.parse(payload.toString().toByteArray())
        }
    }

    @Test
    fun rejectsDuplicatePromptKeys() {
        val payload = validPayload()
        payload.getJSONObject("draft").getJSONArray("prompts").put(
            JSONObject().put("key", "simple_pleasures").put("answer", "Another answer"),
        )
        assertThrows(AiGatewayException::class.java) {
            ProfileDraftJsonValidator.parse(payload.toString().toByteArray())
        }
    }

    @Test
    fun rejectsDraftWithNoSuggestions() {
        val payload = validPayload()
        payload.getJSONObject("draft").apply {
            put("bio", "")
            put("interests", "")
            put("work", "")
            put("school", "")
            put("hometown", "")
            put("prompts", JSONArray())
        }
        assertThrows(AiGatewayException::class.java) {
            ProfileDraftJsonValidator.parse(payload.toString().toByteArray())
        }
    }

    private fun validPayload(): JSONObject = JSONObject()
        .put("draft", JSONObject()
            .put("bio", "Coffee and climbing")
            .put("interests", "climbing, cooking")
            .put("work", "engineer")
            .put("school", "")
            .put("hometown", "")
            .put("prompts", JSONArray().put(JSONObject()
                .put("key", "simple_pleasures")
                .put("answer", "First coffee outside"))))
        .put("processing", JSONObject()
            .put("location", "cloud")
            .put("provider", "openai")
            .put("model", "gpt-5.6-luna"))
}
