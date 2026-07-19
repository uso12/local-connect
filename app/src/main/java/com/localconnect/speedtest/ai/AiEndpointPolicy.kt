package com.localconnect.speedtest.ai

import java.net.URI

/** Rejects secrets-in-URL, malformed endpoints, and cleartext traffic outside debug loopback. */
object AiEndpointPolicy {
    fun isAllowed(baseUrl: String, debugBuild: Boolean): Boolean {
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return false
        if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.query != null || uri.fragment != null) return false
        return when (uri.scheme?.lowercase()) {
            "https" -> true
            "http" -> debugBuild && uri.host.lowercase() in LOOPBACK_HOSTS
            else -> false
        }
    }

    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1")
}
