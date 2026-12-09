package com.example.llamacppondevice.engine

/** Explicit indices in one local diagnostic tensor file, not a Python partition attestation. */
internal class SourceDiagnosticPartitions private constructor(
    val train: List<Int>, val validation: List<Int>, val test: List<Int>
) {
    companion object {
        fun checked(rowCount: Int, train: List<Int>, validation: List<Int>, test: List<Int>): SourceDiagnosticPartitions {
            require(rowCount in 3..100000) { "SOURCE_DIAGNOSTIC_ROW_COUNT_INVALID" }
            require(train.isNotEmpty() && validation.isNotEmpty() && test.isNotEmpty()) {
                "SOURCE_DIAGNOSTIC_PARTITIONS_EMPTY"
            }
            require(train.size.toLong() + validation.size + test.size == rowCount.toLong()) {
                "SOURCE_DIAGNOSTIC_PARTITION_COVERAGE_MISMATCH"
            }
            val seen = BooleanArray(rowCount)
            for (partition in listOf(train, validation, test)) for (index in partition) {
                require(index in seen.indices) { "SOURCE_DIAGNOSTIC_INDEX_OUT_OF_RANGE" }
                require(!seen[index]) { "SOURCE_DIAGNOSTIC_PARTITION_OVERLAP" }
                seen[index] = true
            }
            require(seen.all { it }) { "SOURCE_DIAGNOSTIC_PARTITION_COVERAGE_MISMATCH" }
            return SourceDiagnosticPartitions(train.toList(), validation.toList(), test.toList())
        }
    }
}
