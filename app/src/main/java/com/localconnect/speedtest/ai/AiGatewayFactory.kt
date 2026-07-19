package com.localconnect.speedtest.ai

import android.content.Context
import com.localconnect.speedtest.BuildConfig

object AiGatewayFactory {
    fun create(context: Context): AiGateway {
        val baseUrl = BuildConfig.AI_GATEWAY_BASE_URL.trim()
        if (baseUrl.isBlank()) return UnavailableAiGateway(AiFailure.NOT_CONFIGURED)
        if (!AiEndpointPolicy.isAllowed(baseUrl, BuildConfig.DEBUG)) {
            return UnavailableAiGateway(AiFailure.INVALID_CONFIGURATION)
        }
        return RemoteAiGateway(context, baseUrl)
    }
}

private class UnavailableAiGateway(private val reason: AiFailure) : AiGateway {
    override val processingLocation: ProcessingLocation = ProcessingLocation.CLOUD

    override suspend fun complete(task: AiTask): AiResult =
        throw AiGatewayException(reason, "AI gateway unavailable")

    override fun capabilities(): Set<AiCapability> = emptySet()

    override fun availability(): AiAvailability = AiAvailability.Unavailable(reason)
}
