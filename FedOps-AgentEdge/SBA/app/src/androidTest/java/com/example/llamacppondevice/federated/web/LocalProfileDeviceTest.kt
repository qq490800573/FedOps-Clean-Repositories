package com.example.llamacppondevice.federated.web

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LocalProfileDeviceTest {
    @Test fun profileEditingAdditionAndRestartPersistenceUseIsolatedPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = "fedops-profile-test-${UUID.randomUUID()}"
        fun store() = FedOpsServerProfileStore(context, true, preferences)
        val lan = FedOpsServerProfile("local", "local", "http://192.168.31.176:30182/fedops",
            ServerEnvironment.LOCAL, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
        store().save(lan)
        assertEquals(lan, store().selected())
        val usb = lan.copy(canonicalBaseUrl = "http://127.0.0.1:30181/fedops")
        store().save(usb)
        assertEquals(usb, store().selected())
        assertEquals(1, store().profiles().count { it.serverId == "local" })
        val added = usb.copy(serverId = "server-${UUID.randomUUID()}", displayName = "test custom", environment = ServerEnvironment.CUSTOM)
        store().save(added)
        assertEquals(added, store().selected())
        store().save(added.copy(serverId = "server-${UUID.randomUUID()}"))
        // Original behavior: duplicate URLs may have distinct, isolated profile identities.
        assertEquals(2, store().profiles().count { it.environment == ServerEnvironment.CUSTOM })
        store().select(usb)
        store().save(lan)
        assertEquals(lan, store().selected())
        assertEquals(2, store().profiles().count { it.environment == ServerEnvironment.CUSTOM })
    }

    @Test fun actualReverseAndLanPathsReachAuthEndpointWithoutCredentials(): Unit = runBlocking {
        for (url in listOf("http://127.0.0.1:30181/fedops", "http://localhost:30181/fedops", "http://192.168.31.176:30182/fedops")) {
            val profile = FedOpsServerProfile("isolated-connectivity-test", "connectivity test", url,
                ServerEnvironment.LOCAL, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
            val client = FedOpsWebApiClient(profile, true)
            val response = client.get("/fedops/api/auth/check")
            assertEquals("$url must reach Backend and remain unauthenticated", 401, response.code)
            assertFalse(client.hasSessionCookies())
            android.util.Log.i("LocalProfileDeviceTest", "$url auth/check HTTP ${response.code}")
        }
    }
}
