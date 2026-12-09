package com.example.llamacppondevice.engine

/** Versioned CPU MT19937/randperm semantics, validated against Torch 2.8.
 * This is a sampling backend, independent of Task, dataset and model shape.
 */
class TorchCpuSampler(seed: Long) {
    private val state=IntArray(624)
    private var index=624
    init {
        state[0]=seed.toInt()
        for(i in 1..623) state[i]=(1812433253L * ((state[i-1] xor (state[i-1] ushr 30)).toLong() and 0xffffffffL)+i).toInt()
    }
    private fun next(): Long {
        if(index==624) {
            for(i in 0..623) {
                val mixed=(state[i] and Int.MIN_VALUE) or (state[(i+1)%624] and Int.MAX_VALUE)
                state[i]=state[(i+397)%624] xor (mixed ushr 1) xor (if(mixed and 1 !=0) 0x9908b0df.toInt() else 0)
            }
            index=0
        }
        var y=state[index++]
        y=y xor (y ushr 11);y=y xor ((y shl 7) and 0x9d2c5680.toInt());y=y xor ((y shl 15) and 0xefc60000.toInt());y=y xor (y ushr 18)
        return y.toLong() and 0xffffffffL
    }
    fun permutation(count: Int): List<Int> {
        require(count in 1..100000)
        val values=IntArray(count){it}
        for(i in 0 until count-1){val j=i+(next()%(count-i)).toInt();val old=values[i];values[i]=values[j];values[j]=old}
        return values.toList()
    }
    /** Each DataLoader iterator consumes a 64-bit base seed, even num_workers=0. */
    fun iteratorSeed(){next();next()}
    fun shuffledEpoch(count: Int): List<Int> {
        iteratorSeed();val order=permutation(count)
        permutation(count) // RandomSampler's remainder randperm is consumed even for [:0].
        return order
    }
}
