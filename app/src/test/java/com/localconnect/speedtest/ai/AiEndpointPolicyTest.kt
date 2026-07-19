package com.localconnect.speedtest.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiEndpointPolicyTest {
    @Test
    fun allowsHttpsGateway() {
        assertTrue(AiEndpointPolicy.isAllowed("https://ai.example.com", debugBuild = false))
    }

    @Test
    fun allowsCleartextLoopbackOnlyInDebug() {
        assertTrue(AiEndpointPolicy.isAllowed("http://127.0.0.1:8787", debugBuild = true))
        assertFalse(AiEndpointPolicy.isAllowed("http://127.0.0.1:8787", debugBuild = false))
        assertFalse(AiEndpointPolicy.isAllowed("http://192.168.1.5:8787", debugBuild = true))
    }

    @Test
    fun rejectsCredentialsEmbeddedInUrl() {
        assertFalse(AiEndpointPolicy.isAllowed("https://secret@example.com", debugBuild = false))
    }
}
