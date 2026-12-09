package com.example.llamacppondevice.engine

/** Candidate for the captured Main PyTorch client callback semantics. This
 * resolves configuration only; it grants no execution or data-provider access. */
internal data class SourceFitPlan(
    val epochs: Int,
    val trainBatchSize: Int,
    val evaluationBatchSize: Int,
    val learningRate: Float,
    val numRounds: Int?,
    val rebuildTrainingLoader: Boolean
) {
    /** Main weights a FitRes by dataset cardinality, not epoch visits. */
    fun sampleWeight(datasetSize: Int, completedEpochSizes: List<Int>): Int {
        require(datasetSize > 0 && completedEpochSizes.size == epochs &&
            completedEpochSizes.all { it == datasetSize }) { "SOURCE_FIT_PARTITION_COVERAGE_MISMATCH" }
        return datasetSize
    }
}

internal object SourceFitPolicy {
    fun resolve(defaultEpochs: Int, defaultBatch: Int, defaultLr: Float,
                defaultRounds: Int?, config: Map<String, Any>): SourceFitPlan {
        require(defaultEpochs in 1..100 && defaultBatch in 1..1024 &&
            defaultLr.isFinite() && defaultLr > 0f && (defaultRounds == null || defaultRounds > 0))
        // A strategy with cluster-specific registration has additional side effects.
        require(!config.containsKey("cluster_id")) { "SOURCE_FIT_STRATEGY_UNSUPPORTED" }
        fun number(key: String): Double? {
            val raw = config[key] ?: return null
            val v = when (raw) {
                is Number -> raw.toDouble()
                is String -> raw.toDoubleOrNull()
                else -> null
            }
            require(v != null && v.isFinite() && v > 0.0) { "SOURCE_FIT_CONFIG_INVALID: $key" }
            return v
        }
        fun integer(key: String, max: Int): Int? {
            val v = number(key) ?: return null
            require(v <= max && v == v.toInt().toDouble()) { "SOURCE_FIT_CONFIG_INVALID: $key" }
            return v.toInt()
        }
        // Plain batch_size is metadata in Main's PyTorch path; only hp_batch_size
        // reconstructs its training loader. Evaluation loaders retain source batch.
        val hpBatch = integer("hp_batch_size", 1024)
        val hpEpoch = integer("hp_local_epochs", 100)
        val epochs = hpEpoch ?: integer("local_epochs", 100) ?: defaultEpochs
        val lr = (number("hp_learning_rate") ?: defaultLr.toDouble()).toFloat()
        require(lr.isFinite() && lr > 0f) { "SOURCE_FIT_CONFIG_INVALID: hp_learning_rate" }
        return SourceFitPlan(epochs, hpBatch ?: defaultBatch, defaultBatch, lr,
            integer("num_rounds", Int.MAX_VALUE) ?: defaultRounds, hpBatch != null)
    }
}
