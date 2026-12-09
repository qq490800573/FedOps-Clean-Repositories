package com.example.llamacppondevice.federated.task

data class FedOpsTaskSummary(
    val registryTaskId: String,
    val title: String,
    val displayName: String? = null,
    val runtimeKey: String? = null,
    val registryStatus: String? = null,
    val currentPublishedReleaseId: String? = null,
    val membershipRole:String?=null,
    val membershipStatus:String?=null
) {
    val label: String
        get() = displayName
            ?.takeIf { it.isNotBlank() }
            ?: title
}

data class FedOpsParticipationManifest(
    val schemaVersion: Int,
    val issuedAt: String?,
    val expiresAt: String?,

    val registryTaskId: String,
    val runtimeKey: String,
    val taskTitle: String,

    val participationRole: String?,
    val participationStatus: String?,

    val releaseId: String?,
    val releaseRevision: Int?,

    val globalModelVersionId: String?,
    val registryModelVersion: Int?,
    val parameterSignatureFingerprint: String?,

    val campaignRunId: String?,
    val campaignRunStatus: String?,
    val campaignRunEndedAt: String?,
    val baseGlobalModelVersion: Int?,
    val targetGlobalModelVersion: Int?,

    val serverReady: Boolean?,
    val serverCampaignStatus: String?,
    val serverCampaignEndedAt: String?,

    /**
     * Raw JSON fragments are retained for diagnostics and future
     * Generic Runtime migration without changing this P1.5 model.
     */
    val runtimeContractJson: String?,
    val primaryModelJson: String?,
    val serverJson: String?,
    val executionJson: String? = null,
    val participantSessionRequired: Boolean = false,
    val campaignIdentityJson: String? = null,
    val latestReadyGlobalModelVersion: Long? = null,
    val actualOutputGlobalModelVersion: Long? = null
)

data class RuntimeCompatibilityResult(
    val compatible: Boolean,
    val reason: String,
    val installationVerified: Boolean = false,
    val downloadStatus: String? = null
)

data class FedOpsTaskBinding(
    val registryTaskId: String,
    val runtimeKey: String,
    val taskName: String,

    val releaseId: String?,
    val releaseVersion: String?,

    val campaignRunId: String?,

    val globalModelVersion: Int?,

    val accountUserId: String,

    val participationApproved: Boolean,
    val runtimeCompatible: Boolean,

    val compatibilityReason: String,
    val installationVerified: Boolean = false,
    val downloadStatus: String? = null
)
