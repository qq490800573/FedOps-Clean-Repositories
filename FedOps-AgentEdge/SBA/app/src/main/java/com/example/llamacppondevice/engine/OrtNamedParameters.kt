package com.example.llamacppondevice.engine

import ai.onnxruntime.OrtTrainingSession

/** Named checkpoint access missing from the pinned Java API; owns no session or model. */
internal object OrtNamedParameters {
    init { System.loadLibrary("fedops_ort_parameters") }
    external fun read(session: OrtTrainingSession, name: String, shape: LongArray): FloatArray
    external fun write(session: OrtTrainingSession, name: String, shape: LongArray, values: FloatArray)
}
