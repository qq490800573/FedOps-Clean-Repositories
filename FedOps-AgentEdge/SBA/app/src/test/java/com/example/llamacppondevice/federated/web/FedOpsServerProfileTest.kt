package com.example.llamacppondevice.federated.web

import org.junit.Assert.*
import org.junit.Test

class FedOpsServerProfileTest {
    @Test fun normalizesRootAndDefaultPorts() {
        listOf("ccl.gachon.ac.kr", " https://CCL.GACHON.AC.KR:443/ ", "https://ccl.gachon.ac.kr/fedops/").forEach {
            assertEquals(FedOpsServerProfile.MAIN.canonicalBaseUrl, normalizeServerUrl(it, false))
        }
        assertEquals("http://192.168.1.5:30081/fedops", normalizeServerUrl("http://192.168.1.5:30081", true))
    }
    @Test fun rejectsUnsafeUrls() {
        listOf("", "ftp://example.com", "javascript:alert(1)", "https://user:pass@example.com", "https://example.com/#x",
            "https://example.com/?redirect=https://evil.com", "https://example.com/api", "https://example.com/fedops/api",
            "https://example.com/fedops/../api", "https://example.com/%66edops", "https://example.com\\@evil.com",
            "https://example.com:99999", "https://example.com:", "http://public.example", "http://8.8.8.8",
            "http://127.evil.example:30181", "https://exam ple.com").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { normalizeServerUrl(it, true) }
        }
        assertThrows(IllegalArgumentException::class.java) { normalizeServerUrl("http://192.168.1.5:30081", false) }
    }
    @Test fun usbRequiresDeveloperProfileAndDebugBuild() {
        assertThrows(IllegalArgumentException::class.java) { FedOpsServerProfile.debugUsb(false) }
        val usb = FedOpsServerProfile.debugUsb(true).validated(true)
        assertEquals("http://127.0.0.1:30080/fedops", usb.canonicalBaseUrl)
        assertThrows(IllegalArgumentException::class.java) { usb.validated(false) }
        assertEquals("http://127.0.0.1:30080/fedops",
            usb.copy(serverId = "local", environment = ServerEnvironment.LOCAL,
                transportSecurityPolicy = TransportSecurityPolicy.TRUSTED_DEBUG_HTTP).validated(true).canonicalBaseUrl)
    }
    @Test fun explicitTrustedLocalAndCustomProfilesAcceptLoopbackWithoutChangingIdentity() {
        for (url in listOf("http://127.0.0.1:30183/fedops", "http://localhost:30183/fedops", "http://192.168.31.176:30182/fedops")) {
            for (environment in listOf(ServerEnvironment.LOCAL, ServerEnvironment.CUSTOM)) {
                val profile = FedOpsServerProfile("original-id", "local", url, environment, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
                assertEquals("original-id", profile.validated(true).serverId)
                assertEquals(url, profile.validated(true).canonicalBaseUrl)
                assertThrows(IllegalArgumentException::class.java) { profile.validated(false) }
                assertThrows(IllegalArgumentException::class.java) { profile.copy(transportSecurityPolicy = TransportSecurityPolicy.HTTPS_ONLY).validated(true) }
            }
        }
        assertEquals(FedOpsServerProfile.MAIN, FedOpsServerProfile.MAIN.validated(false))
    }
    @Test fun authenticationErrorsNeverAssumeMainOrExposeResponse() {
        for (stage in listOf("LOGIN", "SESSION_CHECK")) {
            val message = fedOpsConnectionMessage(FedOpsApiException(401, "sensitive-response", stage), true)
            assertFalse(message.contains("Main"))
            assertFalse(message.contains("sensitive-response"))
            assertTrue(message.contains(if (stage == "LOGIN") "selected server" else "Session verification"))
        }
    }
    @Test fun mapsFailuresWithoutLeakingResponseContent() {
        assertEquals("TLS certificate error", fedOpsConnectionMessage(javax.net.ssl.SSLHandshakeException("secret")))
        assertEquals("Connection timeout", fedOpsConnectionMessage(java.net.SocketTimeoutException()))
        assertTrue(fedOpsConnectionMessage(FedOpsApiException(401, "secret", "LOGIN"), true).contains("Credentials rejected by the selected server (HTTP 401)"))
        assertTrue(fedOpsConnectionMessage(FedOpsApiException(401, "secret", "SESSION_CHECK"), true).contains("Session verification failed"))
        for(code in listOf(400,422))assertTrue(fedOpsConnectionMessage(FedOpsApiException(code,"secret","LOGIN"),true).contains("format rejected"))
        assertEquals("Access denied (HTTP 403)", fedOpsConnectionMessage(FedOpsApiException(403, "secret")))
        assertEquals("Connection refused", fedOpsConnectionMessage(java.net.ConnectException("secret")))
        assertEquals("Server hostname could not be resolved", fedOpsConnectionMessage(java.net.UnknownHostException("secret")))
        listOf(404, 500).forEach { assertTrue(fedOpsConnectionMessage(FedOpsApiException(it, "secret")).startsWith("Server unavailable")) }
    }
}
