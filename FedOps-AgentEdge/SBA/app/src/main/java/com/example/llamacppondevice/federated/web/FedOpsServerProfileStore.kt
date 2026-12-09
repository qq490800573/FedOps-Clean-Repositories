package com.example.llamacppondevice.federated.web

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Profile preferences contain no account passwords, cookies or tokens. */
class FedOpsServerProfileStore(context: Context, private val debug: Boolean,
    preferencesName: String = "fedops_server_profiles") {
    private val prefs = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    fun profiles(): List<FedOpsServerProfile> {
        val saved = runCatching { JSONArray(prefs.getString("profiles", "[]")) }.getOrDefault(JSONArray())
        val profiles = (0 until saved.length()).mapNotNull { index -> runCatching {
            val item = saved.getJSONObject(index)
            FedOpsServerProfile(item.getString("id"), item.getString("name"), item.getString("url"),
                ServerEnvironment.valueOf(item.getString("environment")),
                TransportSecurityPolicy.valueOf(item.getString("policy"))).validated(debug)
        }.getOrNull() }.filter { it.environment in setOf(ServerEnvironment.LOCAL, ServerEnvironment.CUSTOM) }
        return listOf(FedOpsServerProfile.MAIN, profiles.firstOrNull { it.serverId == "local" } ?: FedOpsServerProfile.LOCAL) +
            profiles.filter { it.environment == ServerEnvironment.CUSTOM && it.serverId !in setOf("main", "local") }
    }
    fun selected() = profiles().firstOrNull { it.serverId == prefs.getString("selected", "main") } ?: FedOpsServerProfile.MAIN
    fun select(profile: FedOpsServerProfile) { prefs.edit().putString("selected", profile.serverId).apply() }
    fun save(profile: FedOpsServerProfile) {
        val valid = profile.validated(debug)
        require(valid.environment in setOf(ServerEnvironment.LOCAL, ServerEnvironment.CUSTOM))
        val all = profiles().filter { it.serverId != valid.serverId && it.serverId != "main" && it.canonicalBaseUrl.isNotBlank() } + valid
        val data = JSONArray()
        all.forEach { data.put(JSONObject().put("id", it.serverId).put("name", it.displayName)
            .put("url", it.canonicalBaseUrl).put("environment", it.environment.name).put("policy", it.transportSecurityPolicy.name)) }
        prefs.edit().putString("profiles", data.toString()).putString("selected", valid.serverId).apply()
    }
}
