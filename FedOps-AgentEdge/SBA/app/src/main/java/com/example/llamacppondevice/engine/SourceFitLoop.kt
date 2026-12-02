package com.example.llamacppondevice.engine

/** Diagnostic orchestration only. A content multiset is not a source partition identity. */
internal fun <T, K> checkedSourceEpoch(expected: List<T>, actual: List<T>, key: (T) -> K): List<T> {
    require(expected.isNotEmpty() && actual.size == expected.size) { "SOURCE_FIT_PARTITION_COVERAGE_MISMATCH" }
    val counts = expected.groupingBy(key).eachCount().toMutableMap()
    for (row in actual) {
        val k = key(row)
        val remaining = counts[k] ?: error("SOURCE_FIT_PARTITION_COVERAGE_MISMATCH")
        if (remaining == 1) counts.remove(k) else counts[k] = remaining - 1
    }
    check(counts.isEmpty()) { "SOURCE_FIT_PARTITION_COVERAGE_MISMATCH" }
    return actual
}
internal data class SourceFitEpochResult(val numExamples: Int, val batches: Int, val meanBatchLoss: Double)
internal suspend fun <T, K> runSourceFitEpochs(
    plan: SourceFitPlan,
    training: List<T>,
    nextEpoch: suspend () -> List<T>,
    key: (T) -> K,
    beforeBatch: suspend () -> Unit,
    trainBatch: (List<T>) -> Float
): SourceFitEpochResult {
    require(training.isNotEmpty()) { "SOURCE_FIT_TRAIN_PARTITION_REQUIRED" }
    val visited = mutableListOf<Int>()
    var batches = 0
    var loss = 0.0
    repeat(plan.epochs) {
        val rows = checkedSourceEpoch(training, nextEpoch(), key)
        var count = 0
        for (batch in rows.asSequence().chunked(plan.trainBatchSize)) {
            beforeBatch()
            val value = trainBatch(batch)
            require(value.isFinite() && value >= 0f) { "SOURCE_FIT_LOSS_INVALID" }
            loss += value.toDouble(); batches = Math.addExact(batches, 1)
            count = Math.addExact(count, batch.size)
        }
        visited.add(count)
    }
    beforeBatch()
    return SourceFitEpochResult(plan.sampleWeight(training.size, visited), batches, loss / batches)
}
