package com.fedops.data

import org.json.JSONObject

/** Explicitly selected imported CSV, not live sensor data or formal Source parity. */
object HealthRawCsvContract {
    const val protocol="fedops.raw-source-csv.v1"
    fun matches(contract:JSONObject,descriptor:JSONObject):Boolean = runCatching {
        require(contract.getString("schemaVersion")=="1.2.0" && contract.getString("scope")=="pre-fl-compatibility" && contract.getJSONObject("model").getString("format")=="fedops.main-python-derived:v1")
        require(descriptor.optString("status")=="IMPORTED_READY" && descriptor.optString("rawCsvContract")==protocol)
        val data=contract.getJSONObject("data");val evidence=data.getJSONObject("rawSourceDeclaration")
        require(evidence.getString("status")=="PARITY_UNVERIFIED" && evidence.getString("sourceDataContractSha256")==data.getString("sourceDataContractSha256"))
        val d=evidence.getJSONObject("declaration");require(d.getString("protocol")=="fedops.raw-source-declaration.v1" && d.getString("decoder")=="csv")
        val mapping=d.getJSONObject("mapping");require(mapping.getString("profile") in setOf("fedops.raw-local-diagnostic.v1","fedops.raw-local-diagnostic.v2"))
        val columns=descriptor.getJSONObject("schema").getJSONArray("columns");val names=List(columns.length()){columns.getString(it)};require(names.isNotEmpty() && names.distinct().size==names.size)
        val features=mapping.getJSONArray("features");val required=List(features.length()){features.getJSONObject(it)}+mapping.getJSONObject("targetColumn")
        require(required.isNotEmpty() && required.all { c -> val aliases=c.optJSONArray("aliases");if(aliases==null)c.getString("column") in names else (0 until aliases.length()).any{aliases.getString(it) in names} })
        true
    }.getOrDefault(false)
}
