package com.example.llamacppondevice.federated.device.status

import com.example.llamacppondevice.federated.web.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DeviceStatusCoordinatorTest {
    private val local = FedOpsServerProfile("local", "local", "http://192.168.1.2:30081/fedops",
        ServerEnvironment.LOCAL, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
    private class Fixture(check: suspend () -> String = { "account-a" }) {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var unauthorized = 0
        var calls = 0
        var now = 100L
        val coordinator = DeviceStatusCoordinator(owner, { calls++; check() }, { unauthorized++ }, { now })
        init { coordinator.setNetworkAvailable(true); coordinator.setForeground(true) }
        fun close() { coordinator.close(); owner.cancel() }
    }
    @Test fun allTransportsUseSameAuthenticatedCompatibilityProtocol() {
        listOf(local, FedOpsServerProfile.MAIN, FedOpsServerProfile.debugUsb(true)).forEach { server ->
            val f = Fixture()
            try {
                f.coordinator.updateSession(server, "account-a")
                val status = f.coordinator.state.value
                assertEquals(DeviceConnectionState.Authenticated, status.connection)
                assertEquals(server, status.scope!!.server)
                assertEquals(100L, status.lastCommunicationAt)
                assertTrue(status.registration.contains("Unavailable"))
                assertTrue(status.lastSeen.contains("Unavailable"))
                assertEquals(1, f.calls)
                assertFalse(status.connection in setOf(DeviceConnectionState.Registered, DeviceConnectionState.Online, DeviceConnectionState.Offline))
            } finally { f.close() }
        }
    }
    @Test fun repeatedSessionAndTaskEmissionsNeverRepeatRegistration() {
        val f = Fixture()
        try {
            repeat(10) { f.coordinator.updateSession(local, "account-a") }
            assertEquals(1, f.calls)
            // No Task ID or registration write API exists in this observer.
            f.coordinator.refresh()
            assertEquals(2, f.calls)
            assertEquals(DeviceConnectionState.Authenticated, f.coordinator.state.value.connection)
        } finally { f.close() }
    }
    @Test fun serverAccountAndUrlHaveSeparateScopes() {
        val scopes = listOf(DeviceSessionScope(local, "a"), DeviceSessionScope(local, "b"),
            DeviceSessionScope(FedOpsServerProfile.MAIN, "a"), DeviceSessionScope(local.copy(canonicalBaseUrl = "http://192.168.1.3:30081/fedops"), "a"))
        assertEquals(4, scopes.map { it.storageKey }.toSet().size)
        assertTrue(scopes.all { it.storageKey.matches(Regex("[a-f0-9]{64}")) })
    }
    @Test fun disconnectRecoveryAndBackgroundNeverClaimServerOnlineOrOffline() {
        val f = Fixture()
        try {
            f.coordinator.updateSession(local, "account-a")
            f.coordinator.setNetworkAvailable(false)
            assertEquals(DeviceConnectionState.Disconnected, f.coordinator.state.value.connection)
            assertEquals(100L, f.coordinator.state.value.lastCommunicationAt)
            repeat(3) { f.coordinator.refresh() }
            assertEquals(1, f.calls)
            f.now = 200
            f.coordinator.setNetworkAvailable(true)
            assertEquals(DeviceConnectionState.Authenticated, f.coordinator.state.value.connection)
            assertEquals(200L, f.coordinator.state.value.lastCommunicationAt)
            f.coordinator.setForeground(false)
            f.coordinator.refresh()
            assertEquals(2, f.calls)
            assertEquals(DeviceConnectionState.Disconnected, f.coordinator.state.value.connection)
            f.coordinator.setForeground(true)
            assertEquals(3, f.calls)
        } finally { f.close() }
    }
    @Test fun expiredCookieClearsActiveScopeAndNotifiesAuthGate() {
        val f = Fixture { throw FedOpsApiException(401, "expired") }
        try {
            f.coordinator.updateSession(local, "account-a")
            assertNull(f.coordinator.state.value.scope)
            assertFalse(f.coordinator.state.value.authenticated)
            assertEquals(1, f.unauthorized)
        } finally { f.close() }
    }
    @Test fun forbiddenUnsupportedAndUnavailableAreNotRegistrationSuccess() {
        listOf(403, 404, 500).forEach { code ->
            val f = Fixture { throw FedOpsApiException(code, "private response") }
            try {
                f.coordinator.updateSession(local, "account-a")
                assertEquals(DeviceConnectionState.Error, f.coordinator.state.value.connection)
                assertTrue(f.coordinator.state.value.registration.contains("Unavailable"))
                assertNull(f.coordinator.state.value.lastCommunicationAt)
                assertFalse(f.coordinator.state.value.message.contains("private response"))
                assertEquals(0, f.unauthorized)
            } finally { f.close() }
        }
    }
    @Test fun timeoutAndTlsFailuresNeverEstablishDevicePresence() {
        listOf(java.net.SocketTimeoutException(), javax.net.ssl.SSLHandshakeException("private")).forEach { error ->
            val f = Fixture { throw error }
            try {
                f.coordinator.updateSession(local, "account-a")
                assertEquals(DeviceConnectionState.Error, f.coordinator.state.value.connection)
                assertNull(f.coordinator.state.value.lastCommunicationAt)
            } finally { f.close() }
        }
    }
    @Test fun logoutCancelsPendingCheckAndClearsCommunication() = runBlocking {
        val blocked = CompletableDeferred<String>()
        val f = Fixture { blocked.await() }
        try {
            f.coordinator.updateSession(local, "account-a")
            f.coordinator.updateSession(local, null)
            blocked.complete("account-a")
            assertNull(f.coordinator.state.value.scope)
            assertNull(f.coordinator.state.value.lastCommunicationAt)
            assertEquals(DeviceConnectionState.Disconnected, f.coordinator.state.value.connection)
        } finally { f.close() }
    }
    @Test fun staleServerResponsesCannotOverwriteNewSession() = runBlocking {
        val old = CompletableDeferred<String>()
        var attempts = 0
        val f = Fixture {
            attempts++
            if (attempts == 1) withContext(NonCancellable) { old.await() } else "account-a"
        }
        try {
            f.coordinator.updateSession(local, "account-a")
            f.coordinator.updateSession(FedOpsServerProfile.MAIN, "account-a")
            old.complete("account-a")
            yield()
            assertEquals(FedOpsServerProfile.MAIN, f.coordinator.state.value.scope!!.server)
            assertEquals(DeviceConnectionState.Authenticated, f.coordinator.state.value.connection)
        } finally { f.close() }
    }
    @Test fun staleUnauthorizedCannotLogOutTheNewAccount() = runBlocking {
        val old = CompletableDeferred<Unit>()
        var attempts = 0
        val f = Fixture {
            attempts++
            if (attempts == 1) {
                withContext(NonCancellable) { old.await() }
                throw FedOpsApiException(401, "old account expired")
            }
            "account-b"
        }
        try {
            f.coordinator.updateSession(local, "account-a")
            f.coordinator.updateSession(local, "account-b")
            old.complete(Unit)
            yield()
            assertEquals("account-b", f.coordinator.state.value.scope!!.accountUserId)
            assertEquals(0, f.unauthorized)
        } finally { f.close() }
    }
    @Test fun twoDevicesObserveTheirOwnSessions() {
        val first = Fixture()
        val second = Fixture()
        try {
            first.coordinator.updateSession(local, "account-a")
            second.coordinator.updateSession(local, "account-a")
            first.coordinator.setNetworkAvailable(false)
            assertEquals(DeviceConnectionState.Disconnected, first.coordinator.state.value.connection)
            assertEquals(DeviceConnectionState.Authenticated, second.coordinator.state.value.connection)
        } finally { first.close(); second.close() }
    }
    @Test fun mismatchedAccountNeverReusesActiveState() {
        val f = Fixture { "other-account" }
        try {
            f.coordinator.updateSession(local, "account-a")
            assertNull(f.coordinator.state.value.scope)
            assertEquals(1, f.unauthorized)
        } finally { f.close() }
    }
}
