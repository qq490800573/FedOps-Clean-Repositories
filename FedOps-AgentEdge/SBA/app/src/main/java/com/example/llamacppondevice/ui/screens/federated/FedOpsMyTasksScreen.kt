package com.example.llamacppondevice.ui.screens.federated

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.federated.account.FedOpsUser
import com.example.llamacppondevice.federated.task.FedOpsParticipationManifest
import com.example.llamacppondevice.federated.task.FedOpsTaskBinding
import com.example.llamacppondevice.federated.task.FedOpsTaskSummary
import com.example.llamacppondevice.ui.components.FedOpsButton
import com.example.llamacppondevice.ui.components.FedOpsCard
import com.example.llamacppondevice.ui.components.FedOpsOutlinedButton
import com.example.llamacppondevice.ui.components.FedOpsPage

/**
 * Account-scoped Federated Task selector for P1.5.
 *
 * Web / Registry identity:
 *     registryTaskId
 *
 * Existing FL runtime routing identity:
 *     runtimeKey
 *
 * Selecting a Task only fetches and validates the Participation Manifest.
 * It does not start Flower or local training.
 */
@Composable
fun FedOpsMyTasksScreen(
    user: FedOpsUser,
    tasks: List<FedOpsTaskSummary>,
    tasksLoading: Boolean,
    manifestLoading: Boolean,
    selectedTask: FedOpsTaskSummary?,
    selectedManifest: FedOpsParticipationManifest?,
    taskBinding: FedOpsTaskBinding?,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onSelectTask: (FedOpsTaskSummary) -> Unit,
    onEnterTask: (FedOpsTaskBinding) -> Unit,
    onLogout: () -> Unit,
    onOpenLocalUtility: (FedOpsTaskBinding) -> Unit,
    onOpenArtifacts: (FedOpsTaskBinding) -> Unit,
    modifier: Modifier = Modifier
) {

    FedOpsPage(
        modifier = modifier,
        scrollable = true
    ) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {

                Text(
                    text = "My FedOps Tasks",
                    style = MaterialTheme.typography.headlineSmall
                )

                Text(
                    text = user.displayName
                        ?.takeIf { it.isNotBlank() }
                        ?: user.username,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Select an authorized Task. Artifacts, Local Train and Agent Test do not require FL.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FedOpsOutlinedButton(
                onClick = onLogout
            ) {
                Text("Logout")
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            FedOpsOutlinedButton(
                onClick = onRefresh,
                enabled = !tasksLoading && !manifestLoading
            ) {
                Text("Refresh Tasks")
            }

            if (tasksLoading) {
                CircularProgressIndicator()
            }
        }

        errorMessage
            ?.takeIf { it.isNotBlank() }
            ?.let { message ->

                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

        if (
            !tasksLoading &&
            tasks.isEmpty() && errorMessage.isNullOrBlank()
        ) {

            FedOpsCard(
                Modifier.fillMaxWidth()
            ) {

                Column(
                    modifier = Modifier.padding(20.dp)
                ) {

                    Text(
                        text = "No Owned or Approved Tasks were returned.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

        } else {

            tasks.forEach { task ->

                val isSelected =
                    selectedTask
                        ?.registryTaskId ==
                            task.registryTaskId

                val manifestForTask =
                    selectedManifest
                        ?.takeIf {
                            isSelected &&
                                it.registryTaskId ==
                                    task.registryTaskId
                        }

                val bindingForTask =
                    taskBinding
                        ?.takeIf {
                            isSelected &&
                                it.registryTaskId ==
                                    task.registryTaskId
                        }

                FedOpsCard(
                    Modifier.fillMaxWidth()
                ) {

                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {

                        Text(
                            text = task.label,
                            style = MaterialTheme.typography.titleMedium
                        )

                        Text("Role: ${task.membershipRole ?: "Unreported"} · ${task.membershipStatus ?: "Verify Participation"}")
                        Text(
                            text = "Registry Task ID: ${task.registryTaskId}",
                            style = MaterialTheme.typography.bodySmall
                        )

                        Text(
                            text =
                                "Runtime Key: " +
                                    (
                                        task.runtimeKey
                                            ?: "Resolve from Participation Manifest"
                                    ),
                            style = MaterialTheme.typography.bodySmall
                        )

                        Text(
                            text =
                                "Registry: " +
                                    (
                                        task.registryStatus
                                            ?: "Unknown"
                                    ),
                            style = MaterialTheme.typography.bodySmall
                        )

                        Text(
                            text =
                                "Published Release: " +
                                    (
                                        task.currentPublishedReleaseId
                                            ?: "Unknown"
                                    ),
                            style = MaterialTheme.typography.bodySmall
                        )

                        FedOpsOutlinedButton(
                            onClick = {
                                onSelectTask(task)
                            },
                            enabled = !manifestLoading
                        ) {

                            Text(
                                text =
                                    if (
                                        isSelected &&
                                        manifestLoading
                                    ) {
                                        "Checking Participation..."
                                    } else {
                                        "Check Participation"
                                    }
                            )
                        }

                        if (
                            isSelected &&
                            manifestLoading
                        ) {

                            CircularProgressIndicator()
                        }

                        if (
                            isSelected &&
                            manifestForTask != null &&
                            bindingForTask != null
                        ) {

                            HorizontalDivider()

                            Text(
                                text = "Participation Manifest",
                                style = MaterialTheme.typography.titleSmall
                            )

                            DetailLine(
                                label = "Participation",
                                value =
                                    if(bindingForTask.participationApproved) "Participation Approved" else "${manifestForTask.participationStatus ?: "Unknown"}" +
                                        (
                                            manifestForTask.participationRole
                                                ?.let { " · $it" }
                                                ?: ""
                                        )
                            )

                            DetailLine(
                                label = "Runtime Key",
                                value = manifestForTask.runtimeKey
                            )

                            DetailLine(
                                label = "Release",
                                value =
                                    buildString {
                                        append(
                                            manifestForTask.releaseId
                                                ?: "Unknown"
                                        )

                                        manifestForTask.releaseRevision
                                            ?.let {
                                                append(" · revision ")
                                                append(it)
                                            }
                                    }
                            )

                            /*
                             * Registry model version and FL lineage are intentionally
                             * shown separately. They are different version domains.
                             */
                            DetailLine(
                                label = "Server Global Model",
                                value = manifestForTask.latestReadyGlobalModelVersion?.let { "v$it" } ?: "Unknown"
                            )

                            DetailLine(
                                label = "Campaign Run",
                                value =
                                    buildString {
                                        append(
                                            manifestForTask.campaignRunId
                                                ?: "None"
                                        )

                                        manifestForTask.campaignRunStatus
                                            ?.let {
                                                append(" · ")
                                                append(it)
                                            }
                                    }
                            )

                            DetailLine(
                                label = "Aggregation Server",
                                value =
                                    when (
                                        manifestForTask.serverReady
                                    ) {
                                        true -> "Ready"
                                        false -> "Not ready"
                                        null -> "Unknown"
                                    }
                            )

                            DetailLine(
                                label = "Model Installation",
                                value = if(bindingForTask.installationVerified) "Model Installed & Verified" else "Not verified"
                            )
                            DetailLine(
                                label = "Execution Readiness",
                                value = if(bindingForTask.runtimeCompatible && bindingForTask.participationApproved && bindingForTask.installationVerified) "Ready for Training" else "BLOCKED"
                            )
                            var technicalDetails by remember(task.registryTaskId, manifestForTask.releaseId) { mutableStateOf(false) }
                            TextButton(onClick={technicalDetails=!technicalDetails}) { Text("Technical Details") }
                            if(technicalDetails) {
                                Text("Download Grant: ${bindingForTask.downloadStatus ?: "Not queried"}. A valid grant is required for any new download; expiration does not remove a verified installation.",style=MaterialTheme.typography.bodySmall)
                            }

                            Text(
                                text =
                                    bindingForTask
                                        .compatibilityReason,
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                    if (
                                        bindingForTask.runtimeCompatible
                                    ) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    }
                            )

                            manifestForTask.expiresAt
                                ?.takeIf { it.isNotBlank() }
                                ?.let { expiresAt ->

                                    Text(
                                        text =
                                            "Manifest expires: $expiresAt",
                                        style =
                                            MaterialTheme.typography.labelSmall,
                                        color =
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                            FedOpsButton(onClick={onOpenArtifacts(bindingForTask)},enabled=bindingForTask.participationApproved){Text("모델 준비 / Artifacts")}
                            FedOpsButton(onClick={onOpenLocalUtility(bindingForTask)},enabled=bindingForTask.participationApproved){Text("로컬 훈련 / Agent Build & Test")}
                            FedOpsButton(
                                onClick = {
                                    onEnterTask(
                                        bindingForTask
                                    )
                                },
                                enabled =
                                    bindingForTask.participationApproved
                            ) {

                                Text(
                                    text = "Enter FL Task"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun DetailLine(
    label: String,
    value: String
) {

    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {

        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall
        )
    }
}


private fun formatFlLineage(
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
