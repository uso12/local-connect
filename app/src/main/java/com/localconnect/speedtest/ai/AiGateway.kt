package com.localconnect.speedtest.ai

import java.util.Locale

enum class AiCapability {
    TEXT_GEN,
    TRANSCRIBE,
    MODERATE,
    TRANSLATE,
}

enum class ProcessingLocation {
    CLOUD,
    ON_DEVICE,
}

enum class ProfileTone(val wireValue: String) {
    WARM("warm"),
    WITTY("witty"),
    DIRECT("direct"),
}

enum class AiOutputLanguage(val wireValue: String) {
    ENGLISH("en"),
    SIMPLIFIED_CHINESE("zh-Hans");

    companion object {
        /** The app currently ships English and Simplified Chinese UI resources only. */
        fun fromLanguageTag(languageTag: String): AiOutputLanguage =
            if (Locale.forLanguageTag(languageTag).language.equals("zh", ignoreCase = true)) {
                SIMPLIFIED_CHINESE
            } else {
                ENGLISH
            }
    }
}

data class ProfilePromptDraft(
    val key: String,
    val answer: String,
)

data class ProfileDraft(
    val bio: String,
    val interests: String,
    val work: String,
    val school: String,
    val hometown: String,
    val prompts: List<ProfilePromptDraft>,
)

sealed interface AiTask {
    data class ProfileDraftTask(
        val notes: String,
        val tone: ProfileTone,
        val outputLanguage: AiOutputLanguage,
    ) : AiTask
}

sealed interface AiResult {
    data class ProfileDraftResult(
        val draft: ProfileDraft,
        val provider: String,
        val model: String,
    ) : AiResult
}

sealed interface AiAvailability {
    data class Ready(val location: ProcessingLocation) : AiAvailability
    data class Unavailable(val reason: AiFailure) : AiAvailability
}

enum class AiFailure {
    NOT_CONFIGURED,
    OFFLINE,
    INVALID_CONFIGURATION,
    QUOTA_EXHAUSTED,
    RATE_LIMITED,
    INVALID_RESPONSE,
    PROVIDER_UNAVAILABLE,
    NETWORK,
}

class AiGatewayException(
    val failure: AiFailure,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** All AI features depend on this seam; feature code never calls a provider directly. */
interface AiGateway {
    suspend fun complete(task: AiTask): AiResult
    fun capabilities(): Set<AiCapability>
    fun availability(): AiAvailability
    val processingLocation: ProcessingLocation
}
