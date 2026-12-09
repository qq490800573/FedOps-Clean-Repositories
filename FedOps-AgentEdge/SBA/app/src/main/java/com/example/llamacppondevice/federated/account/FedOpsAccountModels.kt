package com.example.llamacppondevice.federated.account

data class FedOpsUser(
    val userId: String,
    val username: String,
    val displayName: String? = null,
    val email: String? = null
)

sealed interface FedOpsSessionState {

    data object Checking :
        FedOpsSessionState

    data object LoggedOut :
        FedOpsSessionState

    data class LoggedIn(
        val user: FedOpsUser
    ) : FedOpsSessionState

    data class Expired(
        val message: String? = null
    ) : FedOpsSessionState
}
