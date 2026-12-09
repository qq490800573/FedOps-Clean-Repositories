package com.example.llamacppondevice.memory.util

import java.nio.ByteBuffer
import java.nio.ByteOrder

object EmbeddingBytes {
    fun floatArrayToLeBytes(vec: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (f in vec) bb.putFloat(f)
        return bb.array()
    }
}