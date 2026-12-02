package com.example.llamacppondevice.federated.web

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.llamacppondevice.ui.screens.federated.FedOpsLoginScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FedOpsLoginProfileTest {
    @get:Rule val compose = createComposeRule()
    @Test fun ordinaryLoginExposesServersAndNoTransportControls() {
        compose.setContent {
            FedOpsLoginScreen(false, null, { _, _ -> }, listOf(FedOpsServerProfile.MAIN, FedOpsServerProfile.LOCAL),
                FedOpsServerProfile.MAIN, {}, { _, _, _ -> })
        }
        listOf("USB", "Wi-Fi", "Connection method", "Requires ADB reverse").forEach { compose.onNodeWithText(it, substring = true).assertDoesNotExist() }
        compose.onNodeWithText("FedOps server").assertExists()
        compose.onNodeWithText("FedOps ID").assertExists()
        compose.onNodeWithText("Sign in with FedOps").assertExists()
        compose.onNodeWithText("Main FedOps").performClick()
        compose.onNodeWithText("local").assertExists()
    }
    @Test fun explicitlyConfiguredUsbCanReachAuthCheck() = kotlinx.coroutines.runBlocking {
        org.junit.Assume.assumeTrue(com.example.llamacppondevice.BuildConfig.FEDOPS_DEBUG_USB)
        val client = FedOpsWebApiClient(FedOpsServerProfile.debugUsb(true), true)
        assertEquals(401, client.get("/fedops/api/auth/check").code)
    }
    @Test fun localAndCustomEditsPersistWithoutSecrets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("fedops_server_profiles", 0)
        val original = prefs.all.toMap()
        // This test owns only its profile preferences and restores them afterward.
        try {
            val store = FedOpsServerProfileStore(context, true)
            val local = FedOpsServerProfile.LOCAL.copy(canonicalBaseUrl = "http://192.168.1.10:30081/fedops",
                transportSecurityPolicy = TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
            store.save(local)
            assertEquals(local, FedOpsServerProfileStore(context, true).selected())
            val custom = local.copy(serverId = "server-test", displayName = "Test", environment = ServerEnvironment.CUSTOM)
            store.save(custom)
            assertEquals(custom, FedOpsServerProfileStore(context, true).selected())
            store.select(FedOpsServerProfile.MAIN)
            assertEquals(FedOpsServerProfile.MAIN, store.selected())
            assertTrue(prefs.all.keys.none { it.contains("password", true) || it.contains("cookie", true) || it.contains("token", true) })
        } finally {
            val editor = prefs.edit().clear()
            original.forEach { (key, value) -> if (value is String) editor.putString(key, value) }
            editor.commit()
        }
    }
}
