package com.example.healthcollector.fedops

import android.content.Context
import com.example.healthcollector.database.AppDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class EcgDatasetExporter(
    private val context: Context,
    private val db: AppDatabase
) {

    suspend fun export(
        maxSamples: Int
    ): File {

        val allRecords =
            db.ecgBeatDao()
                .getAll()

        val selected =
            allRecords.take(
                maxSamples.coerceAtLeast(1)
            )

        val samplesJson =
            JSONArray()

        selected.forEach { record ->

            val features =
                JSONArray(
                    record.signalJson
                )

            val sample =
                JSONObject()
                    .put(
                        "sampleId",
                        record.sampleId
                    )
                    .put(
                        "features",
                        features
                    )
                    .put(
                        "label",
                        record.label
                    )

            samplesJson.put(
                sample
            )
        }

        val root =
            JSONObject()
                .put(
                    "schemaVersion",
                    "1.0"
                )
                .put(
                    "dataType",
                    "ecg_beat"
                )
                .put(
                    "sampleCount",
                    selected.size
                )
                .put(
                    "featureType",
                    "float32"
                )
                .put(
                    "featureShape",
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
                    "samples",
                    samplesJson
                )

        val directory =
            File(
                context.cacheDir,
                "fedops_datasets"
            )

        if (!directory.exists()) {
            directory.mkdirs()
        }

        val file =
            File(
                directory,
                "ecg_dataset_${java.util.UUID.randomUUID()}.json"
            )

        file.writeText(
            root.toString()
        )

        return file
    }
}