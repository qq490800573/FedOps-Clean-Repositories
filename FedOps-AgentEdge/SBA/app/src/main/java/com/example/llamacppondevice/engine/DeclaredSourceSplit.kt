package com.example.llamacppondevice.engine

/** Explicit local diagnostic split. Does not attest source dataset ordering or epoch sampling. */
internal object DeclaredSourceSplit {
    fun create(count: Int, seed: Long, validationFraction: Double, testFraction: Double): SourceDiagnosticPartitions {
        require(count in 3..100000 && validationFraction.isFinite() && testFraction.isFinite() && validationFraction>0 && testFraction>0 && validationFraction+testFraction<1)
        val validation=maxOf(1,(count*validationFraction).toInt())
        val test=maxOf(1,(count*testFraction).toInt())
        val train=count-validation-test
        require(train>0)
        val order=TorchCpuSampler(seed).permutation(count)
        return SourceDiagnosticPartitions.checked(count,order.take(train),order.drop(train).take(validation),order.takeLast(test))
    }
}
