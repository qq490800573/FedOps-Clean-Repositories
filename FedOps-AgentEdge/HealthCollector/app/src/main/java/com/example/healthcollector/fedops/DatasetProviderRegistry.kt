package com.example.healthcollector.fedops

import android.content.Context
import com.example.healthcollector.database.AppDatabase
import com.fedops.data.HealthRawCsvContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Only registered providers can export a dataset. Unknown or ambiguous IDs fail closed. */
internal interface DatasetProvider {
    fun owns(datasetId: String): Boolean
    fun descriptors(): JSONArray
    fun export(protocol: String, request: JSONObject): File
    fun legacyCapabilities(): JSONArray = JSONArray()
    fun supportsLegacy(protocol: String): Boolean = false
}

internal class DatasetProviderRegistry(private val providers: List<DatasetProvider>) {
    fun descriptors(): JSONArray {
        val result = JSONArray()
        val seen = mutableSetOf<String>()
        for (provider in providers) {
            val rows = provider.descriptors()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.getString("datasetId")
                require(id.isNotBlank() && seen.add(id)) { "DATA_PROVIDER_ID_COLLISION" }
                result.put(row)
            }
        }
        return result
    }
    fun legacyCapabilities(): JSONArray = JSONArray().apply {
        for (provider in providers) {
            val rows = provider.legacyCapabilities()
            for (i in 0 until rows.length()) put(rows.getJSONObject(i))
        }
    }
    fun export(protocol: String, request: JSONObject): File {
        val matches = if (protocol == HealthRawCsvContract.protocol || protocol == "tensor-contract-v1") {
            val id = request.getString("datasetId")
            providers.filter { it.owns(id) }
        } else providers.filter { it.supportsLegacy(protocol) }
        require(matches.size == 1) { "DATA_PROVIDER_NOT_FOUND_OR_AMBIGUOUS" }
        return matches.single().export(protocol, request)
    }
}

internal class ImportedCsvProvider(private val store: ImportedDatasetStore): DatasetProvider {
    override fun owns(datasetId: String): Boolean =
        ImportedDatasetStore.isValidImportedDatasetId(datasetId) &&
            store.describe(datasetId).optString("status") != "NOT_IMPORTED"
    override fun descriptors(): JSONArray = store.list()
    override fun export(protocol: String, request: JSONObject): File = when (protocol) {
        HealthRawCsvContract.protocol -> store.exportRawCsv(request)
        "tensor-contract-v1" -> store.export(request)
        else -> throw IllegalArgumentException("UNSUPPORTED_DATA_PROTOCOL")
    }
}

/** This adapter describes ECG data, not an FL Task or Registry model. */
internal class EcgRoomProvider(private val context: Context, private val db: AppDatabase): DatasetProvider {
    override fun owns(datasetId: String): Boolean = datasetId == "ecg"
    override fun supportsLegacy(protocol: String): Boolean = protocol == "ecg_beat"
    override fun descriptors(): JSONArray = JSONArray().put(capability().apply {
        put("datasetId", "ecg")
        put("sourceId", "healthcollector.ecg")
        put("sourceType", "ROOM_DATASET")
        put("status", if (getInt("sampleCount") > 1) "AVAILABLE" else "NOT_IMPORTED")
    })
    override fun legacyCapabilities(): JSONArray = JSONArray().put(capability())
    override fun export(protocol: String, request: JSONObject): File = when (protocol) {
        "tensor-contract-v1" -> exportTensors(request)
        "ecg_beat" -> {
            require(request.optString("schemaVersion") == "1.0") { "Unsupported schemaVersion" }
            runBlocking(Dispatchers.IO) { EcgDatasetExporter(context, db).export(request.optInt("maxSamples", 100)) }
        }
        else -> throw IllegalArgumentException("UNSUPPORTED_DATA_PROTOCOL")
    }
    private fun capability(): JSONObject {
        val ecgCount =
            runBlocking(
                Dispatchers.IO
            ) {
                db.ecgBeatDao()
                    .getCount()
            }

        return JSONObject()
                .put(
                    "dataType",
                    "ecg_beat"
                )
                .put(
                    "schemaVersion",
                    "1.0"
                )
                .put(
                    "dtype",
                    "float32"
                )
                .put(
                    "shape",
                    JSONArray()
                        .put(1)
                        .put(256)
                )
                .put(
                    "labelType",
                    "int64"
                )
                .put(
                    "classes",
                    JSONArray()
                        .put("N")
                        .put("S")
                        .put("V")
                        .put("F")
                        .put("Q")
                )
                .put(
                    "sampleCount",
                    ecgCount
                )

    }
    private fun exportTensors(request:JSONObject):java.io.File {
        val declaration=request.getJSONObject("contract");val data=declaration.getJSONObject("data")
        require(declaration.getString("schemaVersion")=="1.1.0" && data.getJSONObject("sourceMapping").getString("datasetId")=="ecg") { "DATA_CONTRACT_MISMATCH: explicit ECG binding/split" }
        val exported=runBlocking(Dispatchers.IO){EcgDatasetExporter(context,db).export(512)}
        val source=JSONObject(exported.readText())
        require(source.getString("featureType")==data.getJSONObject("input").getString("dtype") && source.getJSONArray("featureShape").toString()==data.getJSONObject("input").getJSONArray("shape").toString()) { "DATA_CONTRACT_MISMATCH: ECG shape/dtype" }
        val classes=data.getJSONObject("target").getJSONArray("classes");require(classes.toString()==source.getJSONArray("classes").toString()) { "DATA_CONTRACT_MISMATCH: explicit ECG classes" }
        val rows=JSONArray();val samples=source.getJSONArray("samples")
        for(i in 0 until samples.length()) {val item=samples.getJSONObject(i);val label=item.get("label");val index=(0 until classes.length()).indexOfFirst {classes.get(it).toString()==label.toString()};require(index>=0){"DATA_CONTRACT_MISMATCH: ECG label"};rows.put(JSONObject().put("values",item.getJSONArray("features")).put("target",index))}
        require(rows.length()>1){"MISSING_LOCAL_SAMPLES"}
        val output=java.io.File(context.cacheDir,"fedops_datasets/ecg-tensors-${java.util.UUID.randomUUID()}.json").also { it.parentFile!!.mkdirs() }
        output.writeText(JSONObject().put("schemaVersion","1.0.0").put("dtype",source.getString("featureType")).put("shape",source.getJSONArray("featureShape")).put("samples",rows).put("provenance",JSONObject().put("sourceId","healthcollector.ecg").put("origin","existing-HealthCollector-ECG-database-not-asserted-live-capture")).toString());return output
    }

}
