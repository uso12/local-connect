package com.localconnect.speedtest.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UserProfilePreviewTest {
    @Test
    fun blePreviewKeepsPromptTextButOmitsPromptAudio() {
        val preview = UserProfile(
            name = "Ada",
            prompts = listOf(
                ProfilePrompt(
                    key = "voice_intro",
                    answer = "Hello",
                    audioB64 = "A".repeat(32 * 1024),
                ),
            ),
        ).toPreviewJson()

        val prompt = JSONObject(preview).getJSONArray("prompts").getJSONObject(0)
        assertEquals("Hello", prompt.getString("answer"))
        assertFalse(prompt.has("audio"))
    }
}
