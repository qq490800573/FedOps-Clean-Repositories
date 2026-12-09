package com.example.llamacppondevice.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.llamacppondevice.federated.account.FedOpsSessionState
import com.example.llamacppondevice.federated.account.FedOpsSessionStore
import com.example.llamacppondevice.federated.task.EcgRuntimeCompatibilityValidator
import com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
import com.example.llamacppondevice.federated.task.FedOpsTaskBinding
import com.example.llamacppondevice.federated.task.FedOpsTaskRepository
import com.example.llamacppondevice.federated.task.FedOpsTaskSummary
import com.example.llamacppondevice.federated.web.FedOpsApiException
import com.example.llamacppondevice.federated.web.FedOpsWebAuthClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import com.example.llamacppondevice.BuildConfig
import com.example.llamacppondevice.federated.web.*

data class FedOpsAccountUiState(
    val sessionState: FedOpsSessionState =
        FedOpsSessionState.Checking,

    val loginLoading: Boolean =
        false,

    val tasksLoading: Boolean =
        false,

    val manifestLoading: Boolean =
        false,

    val tasks: List<FedOpsTaskSummary> =
        emptyList(),

    val selectedTask:
    FedOpsTaskSummary? =
        null,

    val selectedManifest:
    FedOpsParticipationManifest? =
        null,

    val taskBinding:
    FedOpsTaskBinding? =
        null,

    val errorMessage: String? =
        null
)

class FedOpsAccountViewModel(
    application: Application
) : AndroidViewModel(application) {

    private val profileStore = FedOpsServerProfileStore(application, BuildConfig.DEBUG)
    val serverProfiles = MutableStateFlow(profileStore.profiles())
    val selectedServer = MutableStateFlow(profileStore.selected())
    private var requestJob = SupervisorJob(viewModelScope.coroutineContext[kotlinx.coroutines.Job])
    private var requestScope = CoroutineScope(viewModelScope.coroutineContext + requestJob)
    init {
        val initial = if (BuildConfig.DEBUG && BuildConfig.FEDOPS_DEBUG_USB)
            FedOpsServerProfile.debugUsb(true) else selectedServer.value
        selectedServer.value = initial
        if (initial.canonicalBaseUrl.isNotBlank()) FedOpsWebClientProvider.apiClient.selectProfile(initial)
    }

    fun selectServer(serverId: String) {
        val profile = serverProfiles.value.firstOrNull { it.serverId == serverId } ?: return
        changeServer(profile)
    }

    fun saveServer(name: String, url: String, custom: Boolean = false) {
        try {
            val normalized = normalizeServerUrl(url, BuildConfig.DEBUG)
            val current = selectedServer.value
            val profile = FedOpsServerProfile(
                if (custom) "server-${java.util.UUID.randomUUID()}" else current.serverId,
                if (custom) name.trim() else current.displayName, normalized,
                if (custom) ServerEnvironment.CUSTOM else current.environment,
                if (normalized.startsWith("http:")) TransportSecurityPolicy.TRUSTED_DEBUG_HTTP else TransportSecurityPolicy.HTTPS_ONLY
            )
            profileStore.save(profile)
            serverProfiles.value = profileStore.profiles()
            changeServer(profile)
        } catch (error: Exception) {
            _uiState.update { it.copy(errorMessage = "Invalid server URL") }
        }
    }

    private fun changeServer(profile: FedOpsServerProfile) {
        requestJob.cancel()
        requestJob = SupervisorJob(viewModelScope.coroutineContext[kotlinx.coroutines.Job])
        requestScope = CoroutineScope(viewModelScope.coroutineContext + requestJob)
        // Blank local profiles cannot issue requests. Main here only invalidates the old transport.
        FedOpsWebClientProvider.apiClient.selectProfile(profile.takeIf { it.canonicalBaseUrl.isNotBlank() } ?: FedOpsServerProfile.MAIN)
        sessionStore.clear()
        selectedServer.value = profile
        if (profile.environment != ServerEnvironment.DEBUG_USB) profileStore.select(profile)
        _uiState.value = FedOpsAccountUiState(sessionState = FedOpsSessionState.LoggedOut)
        checkSession()
    }

    private val authClient =
        FedOpsWebAuthClient()

    private val taskRepository =
        FedOpsTaskRepository()

    private val sessionStore =
        FedOpsSessionStore(
            application.applicationContext
        )

    private val compatibilityValidator =
        EcgRuntimeCompatibilityValidator(application.applicationContext)

    private val _uiState =
        MutableStateFlow(
            FedOpsAccountUiState()
        )

    val uiState:
            StateFlow<FedOpsAccountUiState> =
        _uiState.asStateFlow()

    /**
     * Call once when the authenticated FedOps flow is opened.
     *
     * /api/auth/check remains the source of truth.
     * A cached user is NOT treated as an authenticated session.
     */
    fun checkSession() {
        if (selectedServer.value.canonicalBaseUrl.isBlank()) {
            _uiState.value = FedOpsAccountUiState(sessionState = FedOpsSessionState.LoggedOut,
                errorMessage = "Enter and save your local server URL.")
            return
        }

        requestScope.launch {

            _uiState.update {
                it.copy(
                    sessionState =
                        FedOpsSessionState.Checking,

                    errorMessage =
                        null
                )
            }

            try {

                val user =
                    authClient.checkSession()

                sessionStore.saveUser(
                    user
                )

                _uiState.update {
                    it.copy(
                        sessionState =
                            FedOpsSessionState.LoggedIn(
                                user
                            ),

                        errorMessage =
                            null
                    )
                }

                loadTasks(registerDevice = true)

            } catch (
                e:
                FedOpsApiException
            ) {

                if (
                    e.statusCode ==
                    401
                ) {

                    sessionStore.clear()

                    _uiState.update {
                        it.copy(
                            sessionState =
                                FedOpsSessionState.LoggedOut,

                            tasks =
                                emptyList(),

                            selectedTask =
                                null,

                            selectedManifest =
                                null,

                            taskBinding =
                                null,

                            errorMessage =
                                "Connected. Sign in with FedOps."
                        )
                    }

                } else {

                    _uiState.update {
                        it.copy(
                            sessionState =
                                FedOpsSessionState.LoggedOut,

                            errorMessage =
                                fedOpsConnectionMessage(e)
                    )
                    }
                }

            } catch (
                t:
                Throwable
            ) {
                if (t is CancellationException) throw t

                _uiState.update {
                    it.copy(
                        sessionState =
                            FedOpsSessionState.LoggedOut,

                        errorMessage =
                            fedOpsConnectionMessage(t)
                    )
                }
            }
        }
    }

    fun login(
        username: String,
        password: String
    ) {
        if (selectedServer.value.canonicalBaseUrl.isBlank()) return

        if (
            _uiState.value.loginLoading
        ) {
            return
        }

        requestJob.cancel()
        requestJob = SupervisorJob(viewModelScope.coroutineContext[kotlinx.coroutines.Job])
        requestScope = CoroutineScope(viewModelScope.coroutineContext + requestJob)
        sessionStore.clear()
        _uiState.value = FedOpsAccountUiState(sessionState = FedOpsSessionState.LoggedOut, loginLoading = true)
        requestScope.launch {

            _uiState.update {
                it.copy(
                    loginLoading =
                        true,

                    errorMessage =
                        null
                )
            }

            try {

                val user =
                    authClient.login(
                        username =
                            username,

                        password =
                            password
                    )

                sessionStore.saveUser(
                    user
                )

                _uiState.update {
                    it.copy(
                        loginLoading =
                            false,

                        sessionState =
                            FedOpsSessionState.LoggedIn(
                                user
                            ),

                        errorMessage =
                            null
                    )
                }

                loadTasks(registerDevice = true)

            } catch (
                t:
                Throwable
            ) {
                if (t is CancellationException) throw t

                _uiState.update {
                    it.copy(
                        loginLoading =
                            false,

                        sessionState =
                            FedOpsSessionState.LoggedOut,

                        errorMessage =
                            fedOpsConnectionMessage(t, login = true)
                    )
                }
            }
        }
    }

    fun loadOwnedTasks() = loadTasks(registerDevice = false)

    private fun loadTasks(registerDevice: Boolean) {

        if (
            _uiState.value.tasksLoading
        ) {
            return
        }

        requestScope.launch {

            _uiState.update {
                it.copy(
                    tasksLoading =
                        true,

                    errorMessage =
                        null
                )
            }

            val marker = FedOpsWebClientProvider.apiClient.sessionMarker()
            val account = (uiState.value.sessionState as? FedOpsSessionState.LoggedIn)?.user?.userId
                ?: run {_uiState.update{it.copy(tasksLoading=false,errorMessage="Sign in required")};return@launch}
            try {

                val tasks =
                    taskRepository
                        .getAccessibleTasks()

                FedOpsWebClientProvider.apiClient.requireSession(marker)
                _uiState.update {
                    it.copy(
                        tasksLoading =
                            false,

                        tasks =
                            tasks,

                        errorMessage =
                            null
                    )
                }

                // One global account/server registration on login/restore. Manual Refresh Tasks is read-only.
                if (registerDevice) {
                // One authenticated account/server installation; task permission remains server-authoritative.
                val capabilities = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val observation = runCatching {
                        "ORT ${ai.onnxruntime.OrtEnvironment.getEnvironment().version} loaded; execution unverified"
                    }.getOrDefault("ORT native runtime unavailable on this device")
                    DeviceLocalCapabilities(ortRuntime = observation)
                }
                val presence = com.example.llamacppondevice.federated.device.status.DevicePresenceClient(
                    getApplication(), FedOpsWebClientProvider.apiClient)
                val failures = mutableListOf<String>()
                for (task in tasks.distinctBy { it.registryTaskId }.take(1)) {
                    FedOpsWebClientProvider.apiClient.requireSession(marker)
                    try {
                        presence.report(task.registryTaskId, account, capabilities, null, null)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        FedOpsWebClientProvider.apiClient.requireSession(marker)
                        if (error is FedOpsApiException && error.statusCode == 401) throw error
                        failures.add("${task.label}: ${fedOpsConnectionMessage(error)}")
                    }
                }
                FedOpsWebClientProvider.apiClient.requireSession(marker)
                if (failures.isNotEmpty()) _uiState.update {
                    it.copy(errorMessage = "Device registration failed: ${failures.joinToString("; ")}")
                }

                }

            } catch (
                e:
                FedOpsApiException
            ) {
                FedOpsWebClientProvider.apiClient.requireSession(marker)
                if (
                    e.statusCode ==
                    401
                ) {

                    onSessionExpired(
                        "FedOps session expired."
                    )

                } else {

                    _uiState.update {
                        it.copy(
                            tasksLoading =
                                false,

                            errorMessage =
                                fedOpsConnectionMessage(e)
                    )
                    }
                }

            } catch (
                t:
                Throwable
            ) {
                if (t is CancellationException) throw t

                _uiState.update {
                    it.copy(
                        tasksLoading =
                            false,

                        errorMessage =
                            fedOpsConnectionMessage(t)
                    )
                }
            }
        }
    }

    /**
     * Fetches Participation Manifest and creates the P1.5 ECG Task Binding.
     *
     * It does NOT start Flower / local training.
     */
    fun selectTask(
        task: FedOpsTaskSummary,
        onResolved: ((FedOpsTaskBinding) -> Unit)? = null
    ) {

        if (
            _uiState.value.manifestLoading
        ) {
            return
        }

        val session =
            _uiState.value
                .sessionState

        val user =
            (
                session
                    as?
                    FedOpsSessionState.LoggedIn
            )?.user
                ?: return

        requestScope.launch {

            _uiState.update {
                it.copy(
                    manifestLoading =
                        true,

                    selectedTask =
                        task,

                    selectedManifest =
                        null,

                    // Keep a same-scope binding until the authoritative refresh
                    // completes. The training screen blocks Start FL meanwhile.
                    taskBinding = it.taskBinding?.takeIf { binding ->
                        binding.participationApproved &&
                            binding.accountUserId == user.userId &&
                            binding.registryTaskId == task.registryTaskId &&
                            binding.runtimeKey == task.runtimeKey &&
                            binding.releaseId == task.currentPublishedReleaseId
                    },

                    errorMessage =
                        null
                )
            }

            try {

                val manifest =
                    taskRepository
                        .getParticipationManifest(
                            task.registryTaskId
                        )

                val compatibility =
                    compatibilityValidator
                        .validate(
                            manifest
                        )

                val approved =
                    manifest
                        .participationStatus
                        ?.equals(
                            "approved",
                            ignoreCase =
                                true
                        ) ==
                    true

                val binding =
                    FedOpsTaskBinding(
                        registryTaskId =
                            manifest.registryTaskId,

                        runtimeKey =
                            manifest.runtimeKey,

                        taskName =
                            manifest.taskTitle,

                        releaseId =
                            manifest.releaseId,

                        releaseVersion =
                            manifest.releaseRevision
                                ?.let {
                                    "r$it"
                                },

                        campaignRunId =
                            manifest.campaignRunId,

                        globalModelVersion =
                            manifest
                                .targetGlobalModelVersion
                                ?: manifest
                                    .registryModelVersion,

                        accountUserId =
                            user.userId,

                        participationApproved =
                            approved,

                        runtimeCompatible =
                            compatibility.compatible,

                        compatibilityReason =
                            compatibility.reason,

                        installationVerified = compatibility.installationVerified,
                        downloadStatus = compatibility.downloadStatus
                    )

                val active = _uiState.value
                if ((active.sessionState as? FedOpsSessionState.LoggedIn)?.user?.userId != user.userId ||
                    active.selectedTask?.registryTaskId != task.registryTaskId) return@launch

                sessionStore
                    .saveSelectedRegistryTaskId(
                        manifest.registryTaskId
                    )

                _uiState.update {
                    it.copy(
                        manifestLoading =
                            false,

                        selectedManifest =
                            manifest,

                        taskBinding =
                            binding,

                        errorMessage =
                            if (
                                compatibility.compatible
                            ) {
                                null
                            } else {
                                compatibility.reason
                            }
                    )
                }
                onResolved?.invoke(binding)

            } catch (
                e:
                FedOpsApiException
            ) {

                if (
                    e.statusCode ==
                    401
                ) {

                    onSessionExpired(
                        "FedOps session expired."
                    )

                } else {

                    _uiState.update {
                        it.copy(
                            manifestLoading =
                                false,

                            selectedManifest =
                                null,

                            taskBinding =
                                null,

                            errorMessage =
                                when (
                                    e.statusCode
                                ) {
                                    403 ->
                                        "This account is not approved to participate in the selected task."

                                    409 ->
                                        fedOpsConnectionMessage(e)
                                            ?: "The selected task has no Published Release ready for participation."

                                    else ->
                                        fedOpsConnectionMessage(e)
                                }
                        )
                    }
                }

            } catch (
                t:
                Throwable
            ) {
                if (t is CancellationException) throw t

                _uiState.update {
                    it.copy(
                        manifestLoading =
                            false,

                        selectedManifest =
                            null,

                        taskBinding =
                            null,

                        errorMessage =
                            fedOpsConnectionMessage(t)
                    )
                }
            }
        }
    }

    /**
     * The caller should stop the current FL session BEFORE calling logout:
     *
     * federatedLearningViewModel.stopFederatedTraining()
     * federatedLearningViewModel.clearTaskBinding()
     * fedOpsAccountViewModel.logout()
     */
    fun logout() {
        FedOpsWebClientProvider.apiClient.cancelRequests()
        requestJob.cancel()
        requestJob = SupervisorJob(viewModelScope.coroutineContext[kotlinx.coroutines.Job])
        requestScope = CoroutineScope(viewModelScope.coroutineContext + requestJob)

        sessionStore.clear()
        _uiState.value = FedOpsAccountUiState(
            sessionState = FedOpsSessionState.LoggedOut,
            loginLoading = true
        )
        requestScope.launch {

            try {
                authClient.logout()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                authClient.clearLocalCookies()
            }

            sessionStore.clear()

            _uiState.value =
                FedOpsAccountUiState(
                    sessionState =
                        FedOpsSessionState.LoggedOut
                )
        }
    }

    fun clearError() {
        _uiState.update {
            it.copy(
                errorMessage =
                    null
            )
        }
    }

    private fun onSessionExpired(
        message: String
    ) {

        authClient.clearLocalCookies()
        sessionStore.clear()

        _uiState.value =
            FedOpsAccountUiState(
                sessionState =
                    FedOpsSessionState.Expired(
                        message
                    ),

                errorMessage =
                    message
            )
    }
}
