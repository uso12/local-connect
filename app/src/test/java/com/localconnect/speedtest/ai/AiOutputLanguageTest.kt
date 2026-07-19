package com.localconnect.speedtest.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AiOutputLanguageTest {
    @Test
    fun mapsEffectiveAppLanguageToSupportedOutputLanguage() {
        assertEquals(AiOutputLanguage.ENGLISH, AiOutputLanguage.fromLanguageTag("en-US"))
        assertEquals(AiOutputLanguage.SIMPLIFIED_CHINESE, AiOutputLanguage.fromLanguageTag("zh-CN"))
        assertEquals(AiOutputLanguage.SIMPLIFIED_CHINESE, AiOutputLanguage.fromLanguageTag("zh-Hans"))
        assertEquals(AiOutputLanguage.ENGLISH, AiOutputLanguage.fromLanguageTag("fr-FR"))
    }

    @Test
    fun requestCarriesLanguageIndependentlyFromNotes() {
        val body = profileDraftRequestBody(
            AiTask.ProfileDraftTask(
                notes = "中文 notes can still request English",
                tone = ProfileTone.DIRECT,
                outputLanguage = AiOutputLanguage.ENGLISH,
            ),
        )
        val json = JSONObject(body.toString(Charsets.UTF_8))

        assertEquals(setOf("task", "notes", "tone", "output_language"), json.keys().asSequence().toSet())
        assertEquals("en", json.getString("output_language"))
        assertEquals("direct", json.getString("tone"))
    }
}
