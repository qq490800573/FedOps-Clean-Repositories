package com.example.llamacppondevice.ui.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.account.FedOpsSessionState
import com.example.llamacppondevice.ui.screens.federated.FedOpsLoginScreen
import com.example.llamacppondevice.viewmodel.FedOpsAccountViewModel

/**
 * Root authentication gate for the SBA application.
 *
 * Logged-out users can only see the FedOps Login screen.
 * The existing SBA navigation tree is composed only after authentication.
 */
@Composable
fun FedOpsAuthGate(
    accountViewModel: FedOpsAccountViewModel,
    authenticatedContent: @Composable () -> Unit
) {

    val state by
        accountViewModel
            .uiState
            .collectAsState()

    val servers by accountViewModel.serverProfiles.collectAsState()
    val selected by accountViewModel.selectedServer.collectAsState()

    /*
     * Validate the current FedOps Web session when the app starts.
     *
     * 200 -> LoggedIn -> render the existing SBA
     * 401 -> LoggedOut -> render Login only
     */
    LaunchedEffect(Unit) {

        accountViewModel
            .checkSession()
    }

    when (
        val session =
            state.sessionState
    ) {

        FedOpsSessionState.Checking -> {

            FedOpsSessionCheckingScreen()
        }

        FedOpsSessionState.LoggedOut -> {

            FedOpsLoginScreen(
                servers = servers,
                selected = selected,
                onSelectServer = accountViewModel::selectServer,
                onSaveServer = accountViewModel::saveServer,
                loading =
                    state.loginLoading,

                errorMessage =
                    state.errorMessage,

                onLogin = {
                        username,
                        password ->

                    accountViewModel
                        .login(
                            username =
                                username,

                            password =
                                password
                        )
                }
            )
        }

        is FedOpsSessionState.Expired -> {

            FedOpsLoginScreen(
                servers = servers,
                selected = selected,
                onSelectServer = accountViewModel::selectServer,
                onSaveServer = accountViewModel::saveServer,
                loading =
                    state.loginLoading,

                errorMessage =
                    state.errorMessage
                        ?: session.message,

                onLogin = {
                        username,
                        password ->

                    accountViewModel
                        .login(
                            username =
                                username,

                            password =
                                password
                        )
                }
            )
        }

        is FedOpsSessionState.LoggedIn -> {

            authenticatedContent()
        }
    }
}


@Composable
private fun FedOpsSessionCheckingScreen() {

    Box(
        modifier =
            Modifier.fillMaxSize(),

        contentAlignment =
            Alignment.Center
    ) {

        Column(
            horizontalAlignment =
                Alignment.CenterHorizontally,

            verticalArrangement =
                Arrangement.spacedBy(
                    12.dp
                )
        ) {

            CircularProgressIndicator()

            Text(
                text =
                    "Connecting",

                style =
                    MaterialTheme.typography
                        .bodyMedium
            )
        }
    }
}
