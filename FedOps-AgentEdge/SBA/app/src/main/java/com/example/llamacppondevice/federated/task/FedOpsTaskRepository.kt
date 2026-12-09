package com.example.llamacppondevice.federated.task

import com.example.llamacppondevice.federated.web.FedOpsApiException
import com.example.llamacppondevice.federated.web.FedOpsWebApiClient
import com.example.llamacppondevice.federated.web.FedOpsWebClientProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class FedOpsTaskRepository(
    private val apiClient:
    FedOpsWebApiClient =
        FedOpsWebClientProvider.apiClient
) {

    suspend fun getOwnedTasks():
            List<FedOpsTaskSummary> {

        val response =
            apiClient.get(
                "/fedops/api/tasks?scope=owned"
            )

        ensureSuccess(
            response,
            "Unable to load FedOps tasks."
        )

        return parseTasks(
            response.body
        )
    }

    suspend fun getAccessibleTasks(): List<FedOpsTaskSummary> {
        val marker = apiClient.sessionMarker()
        val tasks = linkedMapOf<String, FedOpsTaskSummary>()
        var page = 1
        do {
            val response = apiClient.getSession("/fedops/api/tasks?scope=all&page=$page", marker)
            ensureSuccess(response, "Unable to load FedOps tasks.")
            apiClient.requireSession(marker)
            for (task in parseTasks(response.body)) tasks[task.registryTaskId] = task
            val lastPage = response.headers.entries
                .firstOrNull { it.key.equals("Last-Page", ignoreCase = true) }
                ?.value?.firstOrNull()?.toIntOrNull() ?: page
            page++
        } while (page <= lastPage)
        return tasks.values.toList()
    }

    suspend fun getParticipationManifest(
        registryTaskId: String
    ): FedOpsParticipationManifest {

        require(
            registryTaskId.isNotBlank()
        ) {
            "Registry Task ID is required."
        }

        val encodedTaskId =
            URLEncoder.encode(
                registryTaskId,
                Charsets.UTF_8.name()
            )

        val response =
            apiClient.get(
                "/fedops/api/task-releases/tasks/" +
                        "$encodedTaskId/" +
                        "participation-manifest?observationOnly=true"
            )

        ensureSuccess(
            response,
            "Unable to load Participation Manifest."
        )

        return parseParticipationManifest(
            response.body
        )
    }

    private fun parseTasks(
        raw: String
    ): List<FedOpsTaskSummary> {

        val trimmed =
            raw.trim()

        if (trimmed.isBlank()) {
            return emptyList()
        }

        val array =
            if (
                trimmed.startsWith("[")
            ) {
                JSONArray(trimmed)
            } else {

                val root =
                    JSONObject(trimmed)

                root.optJSONArray("tasks")
                    ?: root.optJSONArray("items")
                    ?: root.optJSONArray("data")
                    ?: error("TASK_LIST_RESPONSE_SCHEMA_INVALID")
            }

        val result =
            ArrayList<FedOpsTaskSummary>()

        for (
            index in 0 until array.length()
        ) {

            val item =
                array.optJSONObject(index)
                    ?: continue

            val registryTaskId =
                firstNonBlank(
                    item.optString("taskId"),
                    item.optString("_id"),
                    item.optString("id")
                )
                    ?: continue

            val title =
                firstNonBlank(
                    item.optString("title"),
                    item.optString("displayName"),
                    item.optString("name"),
                    registryTaskId
                )
                    ?: registryTaskId

            result +=
                FedOpsTaskSummary(
                    membershipRole = item.optJSONObject("membership")?.optString("role")?.takeIf{it in setOf("owner","participant")},
                    membershipStatus = item.optJSONObject("membership")?.optString("status")?.takeIf{it in setOf("owner","approved")},
                    registryTaskId =
                        registryTaskId,

                    title =
                        title,

                    displayName =
                        firstNonBlank(
                            item.optString(
                                "displayName"
                            ),
                            item.optString("name")
                        ),

                    runtimeKey =
                        firstNonBlank(
                            item.optString(
                                "runtimeKey"
                            )
                        ),

                    registryStatus =
                        firstNonBlank(
                            item.optString(
                                "registryStatus"
                            ),
                            item.optString(
                                "status"
                            )
                        ),

                    currentPublishedReleaseId =
                        firstNonBlank(
                            item.optString(
                                "currentPublishedReleaseId"
                            ),
                            item.optString(
                                "releaseId"
                            )
                        )
                )
        }

        return result
    }

    private fun parseParticipationManifest(
        raw: String
    ): FedOpsParticipationManifest {

        val root =
            JSONObject(raw)

        val task =
            root.optJSONObject("task")
                ?: JSONObject()

        val participation =
            root.optJSONObject(
                "participation"
            )
                ?: JSONObject()

        val release =
            root.optJSONObject("release")
                ?: JSONObject()

        val globalModel =
            root.optJSONObject(
                "globalModel"
            )
                ?: JSONObject()

        val campaignRun =
            root.optJSONObject(
                "campaignRun"
            )

        val server =
            root.optJSONObject("server")

        val registryTaskId =
            firstNonBlank(
                task.optString("taskId")
            )
                ?: throw IllegalStateException(
                    "Participation Manifest has no task.taskId."
                )

        val runtimeKey =
            firstNonBlank(
                task.optString("runtimeKey")
            )
                ?: throw IllegalStateException(
                    "Participation Manifest has no task.runtimeKey."
                )

        val taskTitle =
            firstNonBlank(
                task.optString("title"),
                runtimeKey
            )
                ?: runtimeKey

        return FedOpsParticipationManifest(
            schemaVersion =
                root.optInt(
                    "schemaVersion",
                    -1
                ),

            issuedAt =
                firstNonBlank(
                    root.optString("issuedAt")
                ),

            expiresAt =
                firstNonBlank(
                    root.optString("expiresAt")
                ),

            registryTaskId =
                registryTaskId,

            runtimeKey =
                runtimeKey,

            taskTitle =
                taskTitle,

            participationRole =
                firstNonBlank(
                    participation.optString(
                        "role"
                    )
                ),

            participationStatus =
                firstNonBlank(
                    participation.optString(
                        "status"
                    )
                ),

            releaseId =
                firstNonBlank(
                    release.optString(
                        "releaseId"
                    )
                ),

            releaseRevision =
                release.optInt(
                    "revision",
                    -1
                ).takeIf {
                    it >= 0
                },

            globalModelVersionId =
                firstNonBlank(
                    globalModel.optString(
                        "modelVersionId"
                    )
                ),

            registryModelVersion =
                globalModel.optInt(
                    "version",
                    -1
                ).takeIf {
                    it >= 0
                },

            parameterSignatureFingerprint =
                firstNonBlank(
                    globalModel.optString(
                        "parameterSignatureFingerprint"
                    )
                ),

            campaignRunId =
                campaignRun?.let {
                    firstNonBlank(
                        it.optString("runId")
                    )
                },

            campaignRunStatus =
                campaignRun?.let {
                    firstNonBlank(
                        it.optString("status")
                    )
                },

            campaignRunEndedAt =
                campaignRun?.let {
                    firstNonBlank(
                        it.optString("endedAt")
                    )
                },

            baseGlobalModelVersion =
                campaignRun
                    ?.optInt(
                        "baseGlobalModelVersion",
                        -1
                    )
                    ?.takeIf {
                        it >= 0
                    },

            targetGlobalModelVersion =
                campaignRun
                    ?.optInt(
                        "targetGlobalModelVersion",
                        -1
                    )
                    ?.takeIf {
                        it >= 0
                    },

            latestReadyGlobalModelVersion = observedFlVersion(root.opt("latestReadyGlobalModelVersion")),
            actualOutputGlobalModelVersion = observedFlVersion(campaignRun?.opt("actualOutputGlobalModelVersion")),

            serverReady =
                parseServerReady(
                    server
                ),

            serverCampaignStatus =
                parseServerCampaignStatus(
                    server
                ),

            serverCampaignEndedAt =
                parseServerCampaignEndedAt(
                    server
                ),

            runtimeContractJson =
                task.optJSONObject(
                    "runtimeContract"
                )?.toString(),

            primaryModelJson =
                task.optJSONObject(
                    "primaryModel"
                )?.toString(),

            executionJson = root.optJSONObject("execution")?.toString(),
            participantSessionRequired = root.optBoolean("participantSessionRequired",false),
            campaignIdentityJson = campaignRun?.toString(),
            serverJson =
                server?.toString()
        )
    }

    private fun parseServerReady(
        server: JSONObject?
    ): Boolean? {

        if (server == null) {
            return null
        }

        val names =
            listOf(
                "ready",
                "FLSeReady",
                "flServerReady",
                "serverReady"
            )

        names.forEach { name ->
            if (server.has(name)) {
                return server.optBoolean(
                    name,
                    false
                )
            }
        }

        return null
    }

    private fun ensureSuccess(
        response:
        FedOpsWebApiClient.Response,

        defaultMessage: String
    ) {

        if (
            response.isSuccessful
        ) {
            return
        }

        val message =
            try {
                val json =
                    JSONObject(response.body)

                firstNonBlank(
                    json.optString(
                        "message"
                    ),
                    json.optString(
                        "error"
                    ),
                    json.optString(
                        "detail"
                    )
                )
            } catch (_: Throwable) {
                response.body
                    .takeIf {
                        it.isNotBlank()
                    }
                    ?.take(300)
            }

        throw FedOpsApiException(
            statusCode =
                response.code,

            message =
                message
                    ?: "$defaultMessage HTTP ${response.code}"
        )
    }

    /**
     * Read the server-side Campaign status without inferring it from the
     * Web Campaign object.
     *
     * Current FedOps local server exposes campaign_status at server root.
     * The nested fallbacks are accepted only as explicit status fields,
     * not as an inference from campaignRun.status.
     */
    private fun parseServerCampaignStatus(
        server: JSONObject?
    ): String? {

        if (
            server ==
            null
        ) {
            return null
        }

        val nestedCampaignRun =
            server.optJSONObject(
                "campaignRun"
            )

        return firstNonBlank(
            server.optString(
                "campaign_status"
            ),
            server.optString(
                "campaignStatus"
            ),
            nestedCampaignRun
                ?.optString(
                    "campaign_status"
                ),
            nestedCampaignRun
                ?.optString(
                    "campaignStatus"
                ),
            nestedCampaignRun
                ?.optString(
                    "status"
                )
        )
    }


    /**
     * Server completion timestamp is parsed separately from the Web
     * Campaign endedAt field.
     */
    private fun parseServerCampaignEndedAt(
        server: JSONObject?
    ): String? {

        if (
            server ==
            null
        ) {
            return null
        }

        val nestedCampaignRun =
            server.optJSONObject(
                "campaignRun"
            )

        return firstNonBlank(
            server.optString(
                "campaign_ended_at"
            ),
            server.optString(
                "campaignEndedAt"
            ),
            nestedCampaignRun
                ?.optString(
                    "campaign_ended_at"
                ),
            nestedCampaignRun
                ?.optString(
                    "campaignEndedAt"
                ),
            nestedCampaignRun
                ?.optString(
                    "endedAt"
                )
        )
    }


    private fun firstNonBlank(
        vararg values: String?
    ): String? {
        return values.firstOrNull {
            !it.isNullOrBlank() &&
                    it != "null"
        }
    }
}

internal fun observedFlVersion(value: Any?): Long? {
    val number = value as? Number ?: return null
    val d = number.toDouble()
    return if (d.isFinite() && d > 0 && d <= 9007199254740991.0 && d % 1.0 == 0.0) d.toLong() else null
}
