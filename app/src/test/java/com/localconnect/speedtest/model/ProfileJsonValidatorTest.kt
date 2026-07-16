package com.localconnect.speedtest.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test

class ProfileJsonValidatorTest {
    @Test
    fun acceptsMinimalProfile() {
        ProfileJsonValidator.requireValid(
            """{"name":"Ada","age":30,"prompts":[],"media":[],"blocks":[]}""",
        )
    }

    @Test
    fun acceptsCurrentProfileShellShape() {
        val prompt = JSONObject().put("key", "green_flags").put("answer", "Kindness")
        val media = JSONObject()
            .put("kind", "photo")
            .put("thumb", "YWJj")
            .put("mediaId", "abc123")
            .put("mime", "image/jpeg")
            .put("size", 3)
            .put("sha256", "")
            .put("label", "cover")
        val profile = JSONObject()
            .put("name", "Ada")
            .put("age", 30)
            .put("prompts", JSONArray().put(prompt))
            .put("media", JSONArray().put(media))
            .put(
                "blocks",
                JSONArray()
                    .put(JSONObject().put("kind", "prompt").put("prompt", prompt))
                    .put(JSONObject().put("kind", "media").put("media", media)),
            )
            .put("avatar", "YWJj")
        ProfileJsonValidator.requireValid(profile.toString())
    }

    @Test
    fun rejectsUnknownAndOversizeFields() {
        assertThrows(IllegalArgumentException::class.java) {
            ProfileJsonValidator.requireValid("""{"name":"Ada","trackingId":"x"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProfileJsonValidator.requireValid(JSONObject().put("name", "x".repeat(65)).toString())
        }
    }

    @Test
    fun rejectsTooManyPrompts() {
        val prompts = JSONArray()
        repeat(UserProfile.MAX_PROMPTS + 1) {
            prompts.put(JSONObject().put("key", "green_flags").put("answer", "ok"))
        }
        val profile = JSONObject().put("name", "Ada").put("prompts", prompts)
        assertThrows(IllegalArgumentException::class.java) {
            ProfileJsonValidator.requireValid(profile.toString())
        }
    }

    @Test
    fun rejectsInvalidMediaDescriptor() {
        val media = JSONArray().put(
            JSONObject()
                .put("kind", "zip")
                .put("mediaId", "id")
                .put("size", 10),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ProfileJsonValidator.requireValid(JSONObject().put("name", "Ada").put("media", media).toString())
        }
    }
}
