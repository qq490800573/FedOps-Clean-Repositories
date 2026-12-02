package com.example.healthcollector.wearable

import android.content.Context
import com.example.healthcollector.database.AppDatabase
import com.example.healthcollector.database.EcgBeatEntity
import org.json.JSONArray

class MitBihReplayDataSource(
    private val context: Context,
    private val db: AppDatabase
) : WearableDataSource {

    override val sourceId: String = "MITBIH_REPLAY"

    override suspend fun connect(): Boolean {
        return true
    }

    override suspend fun syncToLocalDatabase(): Int {

        val jsonText = context.assets
            .open("mitbih_demo.json")
            .bufferedReader()
            .use { it.readText() }

        val jsonArray = JSONArray(jsonText)

        val records = mutableListOf<EcgBeatEntity>()

        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.getJSONObject(i)
            val signalArray = item.getJSONArray("signal")

            records.add(
                EcgBeatEntity(
                    sampleId = item.getString("sampleId"),
                    deviceId = item.getString("deviceId"),
                    recordId = item.getString("recordId"),
                    beatIndex = item.getInt("beatIndex"),
                    recordedAt = item.getString("recordedAt"),
                    signalJson = signalArray.toString(),
                    label = item.getInt("label"),
                    labelName = item.getString("labelName"),
                    sourceType = item.getString("sourceType")
                )
            )
        }

        db.ecgBeatDao().insertAll(records)

        return records.size
    }
}