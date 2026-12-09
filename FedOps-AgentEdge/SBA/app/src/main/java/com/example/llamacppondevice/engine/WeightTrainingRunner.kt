package com.example.llamacppondevice.engine

import org.json.JSONObject

data class WeightTrainingRowData(
    val date: String,
    val dateNumeric: Float,
    val weightKg: Float,
    val bmi: Float
)

data class WeightTrainingSequence(
    val dates: FloatArray,
    val weights: FloatArray,
    val bmis: FloatArray,
    val targetWeight: Float
)

data class WeightTrainingRunResult(
    val success: Boolean,
    val message: String,
    val sampleCount: Int,
    val sequenceCount: Int,
    val sequenceLength: Int
)

class WeightTrainingRunner(
    private val sequenceLength: Int = 5
) {

    fun run(payloadJson: String): WeightTrainingRunResult {
        val rows = parseRows(payloadJson)
        if (rows.isEmpty()) {
            return WeightTrainingRunResult(
                success = false,
                message = "No rows found in payload",
                sampleCount = 0,
                sequenceCount = 0,
                sequenceLength = sequenceLength
            )
        }

        val sequences = buildSequences(rows, sequenceLength)
        if (sequences.isEmpty()) {
            return WeightTrainingRunResult(
                success = false,
                message = "Not enough samples for sequence_length=$sequenceLength",
                sampleCount = rows.size,
                sequenceCount = 0,
                sequenceLength = sequenceLength
            )
        }

        return WeightTrainingRunResult(
            success = true,
            message = "Weight training pipeline ready",
            sampleCount = rows.size,
            sequenceCount = sequences.size,
            sequenceLength = sequenceLength
        )
    }

    fun parseRows(payloadJson: String): List<WeightTrainingRowData> {
        val root = JSONObject(payloadJson)
        val rowsJson = root.getJSONArray("rows")
        val rows = mutableListOf<WeightTrainingRowData>()

        for (i in 0 until rowsJson.length()) {
            val row = rowsJson.getJSONObject(i)
            rows.add(
                WeightTrainingRowData(
                    date = row.getString("date"),
                    dateNumeric = row.getDouble("dateNumeric").toFloat(),
                    weightKg = row.getDouble("weightKg").toFloat(),
                    bmi = row.getDouble("bmi").toFloat()
                )
            )
        }

        return rows.sortedBy { it.date }
    }

    fun buildSequences(
        rows: List<WeightTrainingRowData>,
        sequenceLength: Int = this.sequenceLength
    ): List<WeightTrainingSequence> {
        val result = mutableListOf<WeightTrainingSequence>()
        if (rows.size <= sequenceLength) return result

        for (i in 0 until rows.size - sequenceLength) {
            val window = rows.subList(i, i + sequenceLength)
            val target = rows[i + sequenceLength]

            result.add(
                WeightTrainingSequence(
                    dates = window.map { it.dateNumeric }.toFloatArray(),
                    weights = window.map { it.weightKg }.toFloatArray(),
                    bmis = window.map { it.bmi }.toFloatArray(),
                    targetWeight = target.weightKg
                )
            )
        }

        return result
    }
}