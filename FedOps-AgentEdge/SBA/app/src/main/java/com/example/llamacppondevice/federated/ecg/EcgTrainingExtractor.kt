package com.example.llamacppondevice.federated.ecg

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

class EcgTrainingExtractor(
    context: Context
) {

    companion object {
        private const val TAG = "EcgTrainingExtractor"

        private const val EXPECTED_DATA_TYPE = "ecg_beat"
        private const val EXPECTED_SCHEMA_VERSION = "1.0"
        private const val EXPECTED_FEATURE_TYPE = "float32"
        private const val EXPECTED_LABEL_TYPE = "int64"
        private const val EXPECTED_FEATURE_LENGTH = 256
    }

    private val appContext =
        context.applicationContext

    suspend fun extract(
        datasetUri: Uri
    ): EcgTrainingPayload =
        withContext(Dispatchers.IO) {

            Log.i(
                TAG,
                "Start extracting ECG training payload: uri=$datasetUri"
            )

            val jsonText =
                readDatasetText(datasetUri)

            require(jsonText.isNotBlank()) {
                "ECG dataset is empty"
            }

            val root =
                JSONObject(jsonText)

            val dataType =
                root.optString(
                    "dataType"
                )

            val schemaVersion =
                root.optString(
                    "schemaVersion"
                )

            val featureType =
                root.optString(
                    "featureType",
                    root.optString(
                        "dtype"
                    )
                )

            val labelType =
                root.optString(
                    "labelType"
                )

            require(
                dataType == EXPECTED_DATA_TYPE
            ) {
                "Unsupported ECG dataType: $dataType"
            }

            require(
                schemaVersion ==
                        EXPECTED_SCHEMA_VERSION
            ) {
                "Unsupported ECG schemaVersion: $schemaVersion"
            }

            require(
                featureType ==
                        EXPECTED_FEATURE_TYPE
            ) {
                "Unsupported ECG featureType: $featureType"
            }

            require(
                labelType ==
                        EXPECTED_LABEL_TYPE
            ) {
                "Unsupported ECG labelType: $labelType"
            }

            val featureShape =
                parseFeatureShape(root)

            require(
                featureShape ==
                        listOf(
                            1,
                            EXPECTED_FEATURE_LENGTH
                        )
            ) {
                "Unsupported ECG featureShape: $featureShape"
            }

            val classes =
                parseClasses(root)

            require(
                classes.isNotEmpty()
            ) {
                "ECG classes is empty"
            }

            val rows =
                parseRows(root)

            require(
                rows.isNotEmpty()
            ) {
                "ECG dataset has no valid rows"
            }

            val declaredSampleCount =
                root.optInt(
                    "sampleCount",
                    rows.size
                )

            require(
                declaredSampleCount ==
                        rows.size
            ) {
                "ECG sampleCount mismatch: declared=$declaredSampleCount, actual=${rows.size}"
            }

            val payload =
                EcgTrainingPayload(
                    modelType = "ecg",
                    generatedAt =
                        Instant.now()
                            .toString(),
                    dataType = dataType,
                    schemaVersion =
                        schemaVersion,
                    featureType =
                        featureType,
                    featureShape =
                        featureShape,
                    labelType =
                        labelType,
                    classes =
                        classes,
                    sampleCount =
                        rows.size,
                    rows =
                        rows
                )

            Log.i(
                TAG,
                "ECG training payload extracted: " +
                        "samples=${payload.sampleCount}, " +
                        "shape=${payload.featureShape}, " +
                        "classes=${payload.classes.size}, " +
                        "firstLabel=${payload.rows.firstOrNull()?.label}"
            )

            payload
        }

    private fun readDatasetText(
        datasetUri: Uri
    ): String {

        return appContext
            .contentResolver
            .openInputStream(
                datasetUri
            )
            ?.bufferedReader()
            ?.use {
                it.readText()
            }
            ?: throw IllegalStateException(
                "Unable to open ECG dataset URI: $datasetUri"
            )
    }

    private fun parseFeatureShape(
        root: JSONObject
    ): List<Int> {

        val shapeArray =
            when {
                root.has(
                    "featureShape"
                ) ->
                    root.optJSONArray(
                        "featureShape"
                    )

                root.has(
                    "shape"
                ) ->
                    root.optJSONArray(
                        "shape"
                    )

                else ->
                    null
            }
                ?: throw IllegalStateException(
                    "ECG featureShape is missing"
                )

        return jsonIntArrayToList(
            shapeArray
        )
    }

    private fun parseClasses(
        root: JSONObject
    ): List<String> {

        val classesArray =
            root.optJSONArray(
                "classes"
            )
                ?: throw IllegalStateException(
                    "ECG classes is missing"
                )

        val result =
            mutableListOf<String>()

        for (
        i in 0 until
                classesArray.length()
        ) {
            val value =
                classesArray
                    .optString(i)
                    .trim()

            if (
                value.isNotEmpty()
            ) {
                result += value
            }
        }

        return result
    }

    private fun parseRows(
        root: JSONObject
    ): List<EcgTrainingRow> {

        val rowsArray =
            when {
                root.has(
                    "rows"
                ) ->
                    root.optJSONArray(
                        "rows"
                    )

                root.has(
                    "samples"
                ) ->
                    root.optJSONArray(
                        "samples"
                    )

                else ->
                    null
            }
                ?: throw IllegalStateException(
                    "ECG rows/samples is missing"
                )

        val rows =
            ArrayList<EcgTrainingRow>(
                rowsArray.length()
            )

        for (
        i in 0 until
                rowsArray.length()
        ) {

            val rowJson =
                rowsArray
                    .optJSONObject(i)
                    ?: throw IllegalStateException(
                        "ECG row[$i] is not an object"
                    )

            val featuresJson =
                when {
                    rowJson.has(
                        "features"
                    ) ->
                        rowJson.optJSONArray(
                            "features"
                        )

                    rowJson.has(
                        "signal"
                    ) ->
                        rowJson.optJSONArray(
                            "signal"
                        )

                    else ->
                        null
                }
                    ?: throw IllegalStateException(
                        "ECG row[$i] features/signal is missing"
                    )

            require(
                featuresJson.length() ==
                        EXPECTED_FEATURE_LENGTH
            ) {
                "ECG row[$i] feature length must be $EXPECTED_FEATURE_LENGTH, actual=${featuresJson.length()}"
            }

            val features =
                ArrayList<Float>(
                    EXPECTED_FEATURE_LENGTH
                )

            for (
            j in 0 until
                    featuresJson.length()
            ) {

                val value =
                    featuresJson
                        .optDouble(
                            j,
                            Double.NaN
                        )

                require(
                    value.isFinite()
                ) {
                    "ECG row[$i] feature[$j] is invalid"
                }

                features +=
                    value.toFloat()
            }

            val label =
                parseLabel(
                    rowJson,
                    i
                )

            rows +=
                EcgTrainingRow(
                    features =
                        features,
                    label =
                        label
                )
        }

        return rows
    }

    private fun parseLabel(
        rowJson: JSONObject,
        rowIndex: Int
    ): Long {

        if (
            rowJson.has(
                "label"
            )
        ) {
            return rowJson
                .getLong(
                    "label"
                )
        }

        if (
            rowJson.has(
                "labelIndex"
            )
        ) {
            return rowJson
                .getLong(
                    "labelIndex"
                )
        }

        throw IllegalStateException(
            "ECG row[$rowIndex] label is missing"
        )
    }

    private fun jsonIntArrayToList(
        array: JSONArray
    ): List<Int> {

        val result =
            ArrayList<Int>(
                array.length()
            )

        for (
        i in 0 until
                array.length()
        ) {
            result +=
                array.getInt(i)
        }

        return result
    }
}