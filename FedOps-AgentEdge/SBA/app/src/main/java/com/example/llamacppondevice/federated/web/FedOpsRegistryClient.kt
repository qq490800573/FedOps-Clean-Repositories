package com.example.llamacppondevice.federated.web

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URLEncoder

internal class FedOpsRegistryClient(private val api: FedOpsWebApiClient = FedOpsWebClientProvider.apiClient) {
    private val session = api.sessionMarker()
    private val root = "/fedops/api/tasks"

    data class Page(val tasks: List<JsonObject>, val lastPage: Int)

    suspend fun list(query: String, page: Int): Page {
        require(page >= 1)
        val response = api.getSession("$root/public?page=$page&q=${encode(query)}", session)
        checkStatus(response)
        val rows = JsonParser.parseString(response.body).asJsonArray.map { it.asJsonObject }
        val last = response.headers.entries.firstOrNull { it.key.equals("Last-Page", true) }
            ?.value?.firstOrNull()?.toIntOrNull() ?: page
        return Page(rows, last)
    }

    suspend fun detail(task: JsonObject): JsonObject {
        val id = task.registryText("taskId")
        val owner = task.getAsJsonObject("owner").registryText("handle")
        val slug = task.registryText("slug")
        require(id.matches(Regex("[a-fA-F0-9]{24}")) && owner.isNotEmpty() && slug.isNotEmpty())
        val response = api.getSession("$root/public/${encode(owner)}/${encode(slug)}", session)
        checkStatus(response)
        return JsonParser.parseString(response.body).asJsonObject.also {
            check(it.registryText("taskId") == id) { "Registry task identity changed." }
        }
    }

    suspend fun requestParticipation(task: JsonObject): JsonObject {
        val current = detail(task)
        check(current.canRequestRegistryParticipation()) { "Participation request is unavailable." }
        val id = current.registryText("taskId")
        val response = api.postSessionJson("$root/id/$id/participants", "{}", session)
        checkStatus(response)
        return detail(current)
    }

    private fun checkStatus(response: FedOpsWebApiClient.Response) {
        api.requireSession(session)
        check(response.isSuccessful) {
            when (response.code) {
                401 -> "Session expired. Sign in again."
                403, 404 -> "This task is unavailable to the current account."
                else -> "Registry request failed (HTTP ${response.code}). Refresh and retry."
            }
        }
    }

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}

internal fun JsonObject.registryText(key: String): String =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

internal fun JsonObject.canRequestRegistryParticipation(): Boolean {
    val permissions = getAsJsonObject("permissions") ?: return false
    val state = permissions.registryText("participationStatus")
    return permissions.get("canRequestParticipation")?.asBoolean == true &&
        permissions.get("isOwner")?.asBoolean != true && state !in setOf("approved", "requested")
}
