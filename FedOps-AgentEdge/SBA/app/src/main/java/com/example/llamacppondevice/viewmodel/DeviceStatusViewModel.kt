package com.example.llamacppondevice.viewmodel

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.llamacppondevice.federated.account.FedOpsSessionState
import com.example.llamacppondevice.federated.device.status.DeviceInstallationIdentity
import com.example.llamacppondevice.federated.device.status.DeviceStatusCoordinator
import com.example.llamacppondevice.federated.web.FedOpsWebAuthClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Local observations only. Library availability is not a per-model execution certificate. */
data class DeviceLocalCapabilities(
    val installationIdentityReady: Boolean = false,
    val identityMessage: String = "Loading installation identity.",
    val androidApi: Int = Build.VERSION.SDK_INT,
    val abis: List<String> = Build.SUPPORTED_ABIS.toList(),
    val ortRuntime: String = "Not checked",
    val inference: String = "Explicit-parameter inference adapter included; model execution is not certified.",
    val training: String = "ORT Training library included; task training capability is not certified."
)

class DeviceStatusViewModel(application: Application) : AndroidViewModel(application) {
    private val auth = FedOpsWebAuthClient()
    private var onUnauthorized: () -> Unit = {}
    private val coordinator = DeviceStatusCoordinator(viewModelScope, { auth.checkSession().userId }, { onUnauthorized() })
    val status = coordinator.state
    private val local = MutableStateFlow(DeviceLocalCapabilities())
    val capabilities = local.asStateFlow()
    private var accountObserver: Job? = null
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    private fun hasNetwork(): Boolean = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { updateNetwork() }
        override fun onLost(network: Network) { updateNetwork() }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { updateNetwork() }
    }
    private fun updateNetwork() { viewModelScope.launch { coordinator.setNetworkAvailable(hasNetwork()) } }
    private var callbackRegistered = false
    init {
        callbackRegistered = runCatching { connectivity.registerDefaultNetworkCallback(networkCallback); true }.getOrDefault(false)
        updateNetwork()
        viewModelScope.launch {
            local.value = withContext(Dispatchers.IO) {
                val identity = runCatching { DeviceInstallationIdentity(File(application.noBackupFilesDir, "fedops-device")).getOrCreate() }
                val ort = runCatching {
                    val environment = ai.onnxruntime.OrtEnvironment.getEnvironment()
                    environment.version to environment.isTrainingEnabled()
                }
                DeviceLocalCapabilities(identity.isSuccess,
                    if (identity.isSuccess) "Installation ID stored locally; not a credential or server registration."
                    else "Installation identity storage is unavailable. Do not register until repaired.",
                    ortRuntime = ort.fold({ "ORT ${it.first} loaded; execution unverified" }, { "ORT native runtime unavailable on this device" }),
                    training = ort.fold({
                        if (it.second) "ORT Training API available; task training capability is not certified."
                        else "ORT Training API unavailable; no training certification."
                    }, { "ORT native runtime unavailable; training capability is not verified." }))
            }
        }
        // Foreground authentication observations only, not a Device Presence heartbeat or background service.
        viewModelScope.launch { while (true) { delay(60_000); coordinator.refresh() } }
    }
    fun observeAccount(account: FedOpsAccountViewModel) {
        if (accountObserver != null) return
        onUnauthorized = { account.checkSession() }
        accountObserver = viewModelScope.launch {
            combine(account.uiState.map { it.sessionState }.distinctUntilChanged(), account.selectedServer) { session, profile -> session to profile }
                .collect { (session, profile) ->
                    coordinator.updateSession(profile, (session as? FedOpsSessionState.LoggedIn)?.user?.userId,
                        checking = session == FedOpsSessionState.Checking)
                }
        }
    }
    fun setForeground(foreground: Boolean) { coordinator.setForeground(foreground) }
    fun refresh() { updateNetwork(); coordinator.refresh() }
    override fun onCleared() {
        coordinator.close()
        if (callbackRegistered) connectivity.unregisterNetworkCallback(networkCallback)
        super.onCleared()
    }
}
