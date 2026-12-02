package com.example.llamacppondevice.rag.util

import kotlin.math.sqrt

object VectorSimilarity {

    fun dotProduct(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        val dot = dotProduct(a, b)
        val na = norm(a)
        val nb = norm(b)
        return if (na == 0f || nb == 0f) 0f else dot / (na * nb)
    }

    fun norm(vec: FloatArray): Float {
        var sum = 0f
        for (v in vec) sum += v * v
        return sqrt(sum)
    }

    fun normalize(vec: FloatArray): FloatArray {
        val n = norm(vec)
        if (n == 0f) return vec
        val out = FloatArray(vec.size)
        for (i in vec.indices) out[i] = vec[i] / n
        return out
    }

    /**
     * Dot product between a float32 query vector and a float16-packed document vector.
     * Document blob must be `query.size * 2` bytes.
     */
    fun dotProductFloat16(
        query: FloatArray,
        docBlob: ByteArray,
        littleEndian: Boolean = true,
    ): Float {
        val dim = query.size
        if (docBlob.size < dim * 2) return 0f

        var sum = 0f
        var off = 0
        for (i in 0 until dim) {
            val b0 = docBlob[off].toInt() and 0xFF
            val b1 = docBlob[off + 1].toInt() and 0xFF
            val half = if (littleEndian) (b0 or (b1 shl 8)) else (b1 or (b0 shl 8))
            sum += query[i] * halfToFloat(half)
            off += 2
        }
        return sum
    }

    /**
     * L2 norm of float16-packed vector.
     */
    fun l2NormFloat16(
        docBlob: ByteArray,
        littleEndian: Boolean = true
    ): Float {
        var sum = 0f
        var off = 0
        while (off + 1 < docBlob.size) {
            val b0 = docBlob[off].toInt() and 0xFF
            val b1 = docBlob[off + 1].toInt() and 0xFF
            val half = if (littleEndian) (b0 or (b1 shl 8)) else (b1 or (b0 shl 8))
            val v = halfToFloat(half)
            sum += v * v
            off += 2
        }
        return sqrt(sum)
    }

    /**
     * Cosine similarity between float32 query and float16-packed doc.
     */
    fun cosineFloat16(
        query: FloatArray,
        docBlob: ByteArray,
        littleEndian: Boolean = true
    ): Float {
        val dot = dotProductFloat16(query, docBlob, littleEndian)
        val qn = norm(query)
        val dn = l2NormFloat16(docBlob, littleEndian)
        return if (qn == 0f || dn == 0f) 0f else dot / (qn * dn)
    }

    private fun halfToFloat(hbits: Int): Float {
        val s = (hbits ushr 15) and 0x1
        val e = (hbits ushr 10) and 0x1F
        val f = hbits and 0x3FF

        val outBits = when (e) {
            0 -> {
                if (f == 0) {
                    s shl 31
                } else {
                    var mant = f
                    var exp = -14
                    while ((mant and 0x400) == 0) {
                        mant = mant shl 1
                        exp -= 1
                    }
                    mant = mant and 0x3FF
                    val e32 = exp + 127
                    val f32 = mant shl 13
                    (s shl 31) or (e32 shl 23) or f32
                }
            }
            31 -> {
                (s shl 31) or 0x7F800000 or (f shl 13)
            }
            else -> {
                val e32 = (e - 15) + 127
                (s shl 31) or (e32 shl 23) or (f shl 13)
            }
        }

        return Float.fromBits(outBits)
    }
}
