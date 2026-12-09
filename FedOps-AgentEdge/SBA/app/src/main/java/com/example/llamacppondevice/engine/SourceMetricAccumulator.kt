package com.example.llamacppondevice.engine

/** Pure, task-independent reducers for explicitly recognized Source evaluation policies.
 * No manifest, authorization, network or model execution side effects. */
internal data class SourceMetricResult(val loss: Double, val accuracy: Double, val additional: Map<String, Double>)
internal class SourceClassificationMetrics(private val classes: Int) {
    init { require(classes in 2..65536) }
    private val support = LongArray(classes)
    private val predicted = LongArray(classes)
    private val truePositive = LongArray(classes)
    private var count = 0L
    private var batches = 0L
    private var lossSum = 0.0
    fun addBatch(logits: FloatArray, labels: LongArray, meanLoss: Float) {
        require(labels.isNotEmpty() && logits.size.toLong() == labels.size.toLong()*classes && logits.all(Float::isFinite))
        require(labels.all { it in 0 until classes.toLong() } && meanLoss.isFinite() && meanLoss >= 0f)
        labels.forEachIndexed { row, label ->
            var best=0
            for (k in 1 until classes) if (logits[row*classes+k]>logits[row*classes+best]) best=k
            val expected=label.toInt();support[expected]++;predicted[best]++
            if (best==expected) truePositive[best]++
        }
        count+=labels.size;batches++;lossSum+=meanLoss.toDouble()
    }
    fun result(): SourceMetricResult {
        require(count>0 && batches>0)
        var weighted=0.0
        for (k in 0 until classes) if (support[k]>0) weighted+=2.0*truePositive[k]/(support[k]+predicted[k])*support[k]
        return SourceMetricResult(lossSum/batches,truePositive.sum().toDouble()/count,mapOf("f1_score" to weighted/count))
    }
}
internal class SourceScalarRegressionMetrics(absoluteTolerance: Double, relativeTolerance: Double) {
    private val absTol=absoluteTolerance.toFloat();private val relTol=relativeTolerance.toFloat()
    init { require(absoluteTolerance in 0.0..1e12 && relativeTolerance in 0.0..1e12 && absTol.isFinite() && relTol.isFinite()) }
    private var count=0L;private var hits=0L;private var squareSum=0.0;private var absSum=0.0
    fun addBatch(predictions: FloatArray, labels: FloatArray) {
        require(labels.isNotEmpty() && predictions.size==labels.size && predictions.all(Float::isFinite) && labels.all(Float::isFinite))
        // Source computes per-batch float32 reductions, then accumulates Python doubles.
        var squareBatch=0f;var absBatch=0f;var batchHits=0L
        for (i in labels.indices) {
            val error=predictions[i]-labels[i];val square=error*error;val absolute=kotlin.math.abs(error)
            val tolerance=maxOf(absTol,kotlin.math.abs(labels[i])*relTol)
            require(square.isFinite() && tolerance.isFinite())
            squareBatch+=square;absBatch+=absolute;if(absolute<=tolerance)batchHits++
        }
        require(squareBatch.isFinite() && absBatch.isFinite())
        squareSum+=squareBatch.toDouble();absSum+=absBatch.toDouble();hits+=batchHits;count+=labels.size
    }
    fun result(): SourceMetricResult {
        require(count>0)
        val mse=squareSum/count
        return SourceMetricResult(mse,hits.toDouble()/count,mapOf("mae" to absSum/count,"rmse" to kotlin.math.sqrt(mse)))
    }
}
