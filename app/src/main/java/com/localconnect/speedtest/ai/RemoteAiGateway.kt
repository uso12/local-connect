package com.localconnect.speedtest.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.localconnect.speedtest.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.time.LocalDate
import java.util.UUID

/**
 * Calls only the Local Connect gateway. It never accepts or stores an OpenAI API key.
 * Provider credentials and provider-specific response handling stay behind that gateway.
 */
class RemoteAiGateway internal constructor(
    context: Context,
    private val baseUrl: String,
) : AiGateway {
    private val appContext = context.applicationContext
    private val isLoopback = URI(baseUrl).host.lowercase() in setOf("127.0.0.1", "localhost", "::1")

    override val processingLocation: ProcessingLocation = ProcessingLocation.CLOUD

    override fun capabilities(): Set<AiCapability> = setOf(AiCapability.TEXT_GEN)

    override fun availability(): AiAvailability = if (isLoopback && BuildConfig.DEBUG) {
        AiAvailability.Ready(ProcessingLocation.CLOUD)
    } else if (hasInternetCapability()) {
        AiAvailability.Ready(ProcessingLocation.CLOUD)
    } else {
        AiAvailability.Unavailable(AiFailure.OFFLINE)
    }

    override suspend fun complete(task: AiTask): AiResult = withContext(Dispatchers.IO) {
        if (availability() !is AiAvailability.Ready) {
            throw AiGatewayException(AiFailure.OFFLINE, "network unavailable")
        }
        when (task) {
            is AiTask.ProfileDraftTask -> requestProfileDraft(task)
        }
    }

    private fun requestProfileDraft(task: AiTask.ProfileDraftTask): AiResult.ProfileDraftResult {
        val body = profileDraftRequestBody(task)

        val connection = (URL("${baseUrl.trimEnd('/')}/v1/profile-draft").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            connection.setRequestProperty("X-Local-Connect-Client-Day", dailyClientId())
            connection.outputStream.use { it.write(body) }

            return when (connection.responseCode) {
                in 200..299 -> ProfileDraftJsonValidator.parse(
                    readBounded(connection.inputStream, ProfileDraftJsonValidator.MAX_RESPONSE_BYTES),
                )
                429 -> throw AiGatewayException(AiFailure.RATE_LIMITED, "gateway rate limit reached")
                in 500..599 -> throw AiGatewayException(AiFailure.PROVIDER_UNAVAILABLE, "gateway unavailable")
                else -> throw AiGatewayException(AiFailure.INVALID_RESPONSE, "gateway rejected request")
            }
        } catch (e: AiGatewayException) {
            throw e
        } catch (e: Exception) {
            throw AiGatewayException(AiFailure.NETWORK, "AI gateway request failed", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun hasInternetCapability(): Boolean {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Daily pseudonymous id for gateway rate limiting; rotates to avoid a durable cloud identifier. */
    private fun dailyClientId(): String {
        val prefs = appContext.getSharedPreferences("ai_gateway", Context.MODE_PRIVATE)
        val day = LocalDate.now().toString()
        if (prefs.getString("client_day", null) == day) {
            prefs.getString("client_day_id", null)?.let { return it }
        }
        return UUID.randomUUID().toString().also {
            prefs.edit()
                .remove("install_id")
                .putString("client_day", day)
                .putString("client_day_id", it)
                .apply()
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray = input.use { stream ->
        val output = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        val buffer = ByteArray(4 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw AiGatewayException(AiFailure.INVALID_RESPONSE, "response too large")
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
    }
}

internal fun profileDraftRequestBody(task: AiTask.ProfileDraftTask): ByteArray {
    val notes = task.notes.trim()
    if (notes.isBlank() || notes.length > ProfileDraftJsonValidator.MAX_NOTES_CHARS) {
        throw AiGatewayException(AiFailure.INVALID_RESPONSE, "invalid profile notes")
    }
    return JSONObject()
        .put("task", "profile_draft")
        .put("notes", notes)
        .put("tone", task.tone.wireValue)
        .put("output_language", task.outputLanguage.wireValue)
        .toString()
        .toByteArray(Charsets.UTF_8)
}
