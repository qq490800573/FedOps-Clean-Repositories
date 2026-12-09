package com.example.llamacppondevice.federated.device.status

import com.example.llamacppondevice.federated.web.FedOpsApiException
import com.example.llamacppondevice.federated.web.FedOpsServerProfile
import com.example.llamacppondevice.federated.web.fedOpsConnectionMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.MessageDigest

// Registered/Online/Offline are reserved for an approved server registration/presence contract.
enum class DeviceConnectionState { Disconnected, Connecting, Authenticated, Registered, Online, Offline, Error }

data class DeviceSessionScope(val server: FedOpsServerProfile, val accountUserId: String) {
    val storageKey: String get() = MessageDigest.getInstance("SHA-256")
        .digest("${server.serverId}\u0000${server.canonicalBaseUrl}\u0000$accountUserId".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

data class DeviceStatusState(
    val scope: DeviceSessionScope? = null,
    val connection: DeviceConnectionState = DeviceConnectionState.Disconnected,
    val authenticated: Boolean = false,
    val lastCommunicationAt: Long? = null,
    val message: String = "Sign in to check device status."
) {
    val registration: String get() = "Unavailable: no approved account-bound Device Registration API."
    val lastSeen: String get() = "Unavailable: no server Device Presence contract."
}

/** Compatibility observer for the audited backend. Only auth/check is called, never guessed /devices routes
 * or legacy FL registration. No local event can assert Registered, Online or Certified.
 * This class is confined to its owning (Android main) scope.
 */
class DeviceStatusCoordinator(
    private val coroutineScope: CoroutineScope,
    private val checkSession: suspend () -> String,
    private val onUnauthorized: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val mutable = MutableStateFlow(DeviceStatusState())
    val state = mutable.asStateFlow()
    private var epoch = 0L
    private var pending: Job? = null
    private var networkAvailable = false
    private var foreground = false

    fun updateSession(server: FedOpsServerProfile, accountUserId: String?, checking: Boolean = false) {
        val next = accountUserId?.let { DeviceSessionScope(server, it) }
        if (next != null && next == mutable.value.scope) return // Task changes and repeat emissions do not register/check again.
        invalidate()
        mutable.value = DeviceStatusState(scope = next,
            connection = if (checking) DeviceConnectionState.Connecting else DeviceConnectionState.Disconnected,
            authenticated = next != null,
            message = if (next == null) "Sign in to check device status." else "Device registration is not supported by the audited API contract.")
        if (next != null) refresh()
    }

    fun setNetworkAvailable(available: Boolean) {
        if (networkAvailable == available) return
        networkAvailable = available
        availabilityChanged()
    }
    fun setForeground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        availabilityChanged()
    }
    private fun availabilityChanged() {
        invalidate()
        if (mutable.value.scope == null) return
        if (networkAvailable && foreground) refresh() else disconnected()
    }
    private fun disconnected() {
        mutable.value = mutable.value.copy(connection = DeviceConnectionState.Disconnected,
            message = if (!foreground) "App is in background. Continuous connectivity is not tracked."
                else "No active network. Server device presence is unknown.")
    }
    fun refresh() {
        val session = mutable.value.scope ?: return
        if (!networkAvailable || !foreground) { disconnected(); return }
        if (pending?.isActive == true) return
        val requestEpoch = epoch
        mutable.value = mutable.value.copy(connection = DeviceConnectionState.Connecting, message = "Checking authenticated connection.")
        pending = coroutineScope.launch {
            try {
                val account = checkSession()
                if (!isCurrent(requestEpoch, session)) return@launch
                if (account != session.accountUserId) {
                    authenticationLost("Account session changed. Sign in again.")
                    return@launch
                }
                mutable.value = mutable.value.copy(connection = DeviceConnectionState.Authenticated,
                    authenticated = true, lastCommunicationAt = clock(),
                    message = "Authenticated connection verified. Device registration and server presence are unavailable; this is not device certification.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isCurrent(requestEpoch, session)) return@launch
                if (error is FedOpsApiException && error.statusCode == 401) {
                    authenticationLost("Session expired. Sign in again.")
                } else {
                    mutable.value = mutable.value.copy(connection = DeviceConnectionState.Error,
                        message = "${fedOpsConnectionMessage(error)}. Device registration/presence was not established.")
                }
            }
        }
    }
    private fun authenticationLost(reason: String) {
        mutable.value = DeviceStatusState(connection = DeviceConnectionState.Disconnected, message = reason)
        onUnauthorized() // Existing account Auth Gate remains authoritative.
    }
    private fun isCurrent(requestEpoch: Long, session: DeviceSessionScope) = requestEpoch == epoch && mutable.value.scope == session
    private fun invalidate() { epoch++; pending?.cancel(); pending = null }
    fun close() { invalidate(); mutable.value = DeviceStatusState() }
}
