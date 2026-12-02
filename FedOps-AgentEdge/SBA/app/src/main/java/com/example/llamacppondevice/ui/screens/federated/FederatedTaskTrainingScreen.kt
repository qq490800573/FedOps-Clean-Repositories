package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.runtime.FederatedRuntimePhase
import com.example.llamacppondevice.ui.components.FedOpsButton
import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton
import com.example.llamacppondevice.ui.components.FedOpsPage
import com.example.llamacppondevice.viewmodel.FedOpsCampaignSyncState
import com.example.llamacppondevice.viewmodel.FederatedLearningUiState
import java.util.Locale

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun FederatedTaskTrainingScreen(
    state: FederatedLearningUiState,
    onCheckServer: () -> Unit,
    onStartTraining: () -> Unit,
    onStopTraining: () -> Unit,
    onRefreshCampaign: () -> Unit,
    modifier: Modifier = Modifier
) {

    FedOpsPage(
        modifier = modifier,
        scrollable = true
    ) {

        Text(
            "FL Task / Training",
            style = MaterialTheme.typography.headlineSmall
        )

        Text(
            "Installed Source contracts define local training. Joining requires current execution authorization and an active Main Campaign.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )


        // =====================================================
        // Task Binding
        // =====================================================

        FedOpsCard(
            Modifier.fillMaxWidth()
        ) {

            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {

                Text(
                    "Task",
                    style = MaterialTheme.typography.titleMedium
                )

                StatusRow(
                    "Name",
                    state.taskName
                )

                StatusRow("Release",state.publishedRevision ?: "Not Available")
                StatusRow("Model",state.modelDescriptor ?: "Not Available — installed contract not loaded")
                var details by remember(state.registryTaskId,state.releaseId) { mutableStateOf(false) }
                TextButton(onClick={details=!details}) { Text("Technical Details") }
                if(details) {
                    Text("Runtime Key: ${state.taskId}\nTask: ${state.registryTaskId}\nRelease: ${state.releaseId}\nArtifactSet: ${state.installedArtifact}\nCampaign Run: ${state.campaignRunId}\nParameters:\n${state.contractDetails ?: "Not Available"}",style=MaterialTheme.typography.bodySmall)
                }
                StatusRow(
                    "Runtime",
                    state.runtimeName
                )

                StatusRow(
                    "Parameter Contract",
                    state.parameterContract
                )
            }
        }


        // =====================================================
        // Device / Flower Runtime
        // =====================================================

        FedOpsCard(
            Modifier.fillMaxWidth()
        ) {

            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {

                Text(
                    "Campaign & Training",
                    style = MaterialTheme.typography.titleMedium
                )

                StatusRow(
                    "Server",
                    if (
                        state.serverReady
                    ) {
                        "Ready"
                    } else {
                        if(state.campaignRunStatus !in setOf("running","starting")) "No Active Campaign — waiting for Owner" else "Server Starting"
                    }
                )

                StatusRow(
                    "Flower",
                    state.flowerAddress
                        ?: if(state.campaignRunStatus !in setOf("running","starting")) "Not Available — No Active Campaign" else "Endpoint Unresolved — Check FL Server"
                )

                StatusRow(
                    "Server Global Model",
                    observedVersionLabel(state.latestReadyGlobalModelVersion)
                )

                StatusRow("Local Dataset",state.dataSources.firstOrNull{it.id==state.selectedDatasetId}?.label ?: if(state.datasetUri.isNullOrBlank()) "Not Available — select compatible data in Local Data" else "Selected contract dataset")
                StatusRow("Data Contract",state.localDataState.name)
                StatusRow("Training Samples",state.localSampleCount?.toString() ?: "Not Available")
                StatusRow("Execution Readiness",state.executionReadiness)
                StatusRow(
                    "Manager",
                    if (
                        state.managerRunning
                    ) {
                        "Running"
                    } else {
                        "Idle"
                    }
                )

                HorizontalDivider(
                    color =
                        MaterialTheme.colorScheme.outlineVariant
                )

                StatusRow(
                    "Device Training",
                    phaseLabel(
                        state.runtimePhase
                    )
                )

                StatusRow(
                    "Round",
                    roundLabel(
                        state.currentRound,
                        state.totalRounds
                    )
                )

                StatusRow(
                    "Samples",
                    (
                        state.trainingSamples
                            ?: state.localSampleCount
                    )
                        ?.toString()
                        ?: "Not Available"
                )

                StatusRow(
                    "Latest Loss",
                    lossLabel(
                        state.trainingLoss
                    )
                )

                StatusRow(
                    "Latest Accuracy",
                    accuracyLabel(
                        state.trainingAccuracy
                    )
                )

                HorizontalDivider(
                    color =
                        MaterialTheme.colorScheme.outlineVariant
                )

                Text(
                    state.runtimeMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (
                    state.localProgressMessage
                        .isNotBlank()
                ) {

                    Text(
                        "Local Detail: ${state.localProgressMessage}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                state.errorMessage
                    ?.let {

                        Text(
                            it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                FlowRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),

                    verticalArrangement =
                        Arrangement.spacedBy(8.dp)
                ) {

                    FedOpsOutlinedButton(
                        onClick =
                            onCheckServer
                    ) {
                        Text(
                            "Check FL Server"
                        )
                    }

                    FedOpsButton(
                        onClick =
                            onStartTraining,

                        enabled =
                            state.canStartFl
                    ) {
                        Text(
                            "Start FL"
                        )
                    }

                    FedOpsOutlinedButton(
                        onClick =
                            onStopTraining,

                        enabled =
                            state.managerRunning
                    ) {
                        Text(
                            "Stop"
                        )
                    }
                }
            }
        }


        // =====================================================
        // FedOps Campaign Lifecycle
        // =====================================================

        if (
            state.taskBoundFromAccount
        ) {

            FedOpsCard(
                Modifier.fillMaxWidth()
            ) {

                Column(
                    Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {

                    Text(
                        "FedOps Campaign Lifecycle",
                        style = MaterialTheme.typography.titleMedium
                    )

                    StatusRow(
                        "Device Training",
                        when (
                            state.runtimePhase
                        ) {
                            FederatedRuntimePhase.COMPLETED ->
                                "Completed"

                            else ->
                                phaseLabel(
                                    state.runtimePhase
                                )
                        }
                    )

                    StatusRow(
                        "Lifecycle Confirmation",
                        campaignStateLabel(
                            state.campaignSyncState
                        )
                    )

                    StatusRow(
                        "Campaign Run",
                        state.campaignRunId?.let { "…" + it.takeLast(8) }
                            ?: "Not Available"
                    )

                    StatusRow(
                        "Web Campaign Status",
                        state.campaignRunStatus
                            ?: "Not synchronized"
                    )

                    StatusRow(
                        "Aggregation Server Status",
                        state.serverCampaignStatus
                            ?: "Not obtained"
                    )

                    if (
                        !state.campaignRunEndedAt
                            .isNullOrBlank()
                    ) {

                        StatusRow(
                            "Campaign Ended",
                            state.campaignRunEndedAt
                        )
                    }

                    if (
                        !state.serverCampaignEndedAt
                            .isNullOrBlank()
                    ) {

                        StatusRow(
                            "Server Ended",
                            state.serverCampaignEndedAt
                        )
                    }

                    HorizontalDivider(
                        color =
                            MaterialTheme.colorScheme.outlineVariant
                    )

                    Text(
                        state.campaignSyncMessage,
                        style =
                            MaterialTheme.typography.bodyMedium,
                        color =
                            when (
                                state.campaignSyncState
                            ) {
                                FedOpsCampaignSyncState.ERROR,
                                FedOpsCampaignSyncState.TIMED_OUT ->
                                    MaterialTheme.colorScheme.error

                                else ->
                                    MaterialTheme.colorScheme.onSurfaceVariant
                            }
                    )

                    FedOpsOutlinedButton(
                        onClick =
                            onRefreshCampaign
                    ) {

                        Text(
                            "Refresh Campaign Status"
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun StatusRow(
    label: String,
    value: String
) {

    Column(
        verticalArrangement =
            Arrangement.spacedBy(2.dp)
    ) {

        Text(
            label,
            style =
                MaterialTheme.typography.labelMedium,
            color =
                MaterialTheme.colorScheme.onSurfaceVariant
        )

        Text(
            value,
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontWeight =
                        FontWeight.Medium
                )
        )
    }
}


private fun phaseLabel(
    phase: FederatedRuntimePhase
): String {

    return when (
        phase
    ) {

        FederatedRuntimePhase.IDLE ->
            "Idle"

        FederatedRuntimePhase.WAITING_FOR_SERVER ->
            "Waiting for Server"

        FederatedRuntimePhase.CONNECTING ->
            "Connecting"

        FederatedRuntimePhase.CONNECTED ->
            "Connected"

        FederatedRuntimePhase.WAITING_FOR_FIT ->
            "Waiting for FIT_INS"

        FederatedRuntimePhase.TRAINING ->
            "Local Training"

        FederatedRuntimePhase.UPLOADING ->
            "Uploading FIT_RES"

        FederatedRuntimePhase.EVALUATING ->
            "Evaluating"

        FederatedRuntimePhase.COMPLETED ->
            "Local Completed"

        FederatedRuntimePhase.ERROR ->
            "Error"
    }
}


private fun campaignStateLabel(
    state: FedOpsCampaignSyncState
): String {

    return when (
        state
    ) {

        FedOpsCampaignSyncState.RUNNING -> "Campaign running"
        FedOpsCampaignSyncState.STOPPED -> "Campaign stopped / failed"

        FedOpsCampaignSyncState.IDLE ->
            "Waiting for local completion"

        FedOpsCampaignSyncState.SERVER_FINALIZING ->
            "Server Finalizing..."

        FedOpsCampaignSyncState.WEB_CAMPAIGN_COMPLETED_WAITING_SERVER ->
            "Web Completed · Waiting for Server"

        FedOpsCampaignSyncState.CAMPAIGN_COMPLETED ->
            "Completed"

        FedOpsCampaignSyncState.TIMED_OUT ->
            "Finalization check timed out"

        FedOpsCampaignSyncState.ERROR ->
            "Lifecycle sync error"
    }
}


private fun observedVersionLabel(value: Long?): String = value?.let { "v$it" } ?: "Unknown"


private fun lineageLabel(
    base: Int?,
    target: Int?
): String {

    return when {

        base != null &&
                target != null ->
            "v$base → v$target"

        base != null ->
            "base v$base"

        target != null ->
            "target v$target"

        else ->
            "Unknown"
    }
}


private fun roundLabel(
    currentRound: Int?,
    totalRounds: Int?
): String {

    return when {

        currentRound != null &&
                totalRounds != null ->
            "$currentRound / $totalRounds"

        currentRound != null ->
            currentRound.toString()

        totalRounds != null ->
            "- / $totalRounds"

        else ->
            "Unknown"
    }
}


private fun lossLabel(
    loss: Float?
): String {

    return loss
        ?.let {
            String.format(
                Locale.US,
                "%.6f",
                it
            )
        }
        ?: "Not Available"
}


private fun accuracyLabel(
    accuracy: Float?
): String {

    return accuracy
        ?.let {
            String.format(
                Locale.US,
                "%.2f%%",
                it * 100.0f
            )
        }
        ?: "Not Available"
}
