package com.example.llamacppondevice.engine

/** Reconstruct the shared generator by replaying the declared split exactly once.
 * Reject substituted/reordered partitions; retain generator state across complete epochs.
 * This is local diagnostic sampling, not formal Source parity or authorization.
 */
internal object DeclaredEpochSampler {
    fun resume(count: Int, seed: Long, validationFraction: Double, testFraction: Double,
               train: List<Int>, validation: List<Int>, test: List<Int>): TorchCpuSampler {
        require(count in 3..100000 && validationFraction.isFinite() && testFraction.isFinite() &&
            validationFraction > 0 && testFraction > 0 && validationFraction + testFraction < 1)
        val nv = maxOf(1, (count * validationFraction).toInt())
        val nt = maxOf(1, (count * testFraction).toInt())
        val nr = count - nv - nt
        require(nr > 0 && train.size == nr && validation.size == nv && test.size == nt)
        val generator = TorchCpuSampler(seed)
        val order = generator.permutation(count)
        require(train == order.take(nr) && validation == order.drop(nr).take(nv) && test == order.takeLast(nt)) {
            "SOURCE_EPOCH_PARTITIONS_MISMATCH"
        }
        return generator
    }
}
