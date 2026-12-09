package com.example.llamacppondevice.memory.vss

object VecIndex {
    init {
        System.loadLibrary("ai-chat") // 같은 .so에 심거나, 별도 so면 이름 변경
    }

    external fun nativeInit(dbPath: String, dim: Int): Boolean
    external fun nativeUpsert(id: Long, vec: FloatArray): Boolean
    external fun nativeSearch(qVec: FloatArray, topK: Int): LongArray
}
