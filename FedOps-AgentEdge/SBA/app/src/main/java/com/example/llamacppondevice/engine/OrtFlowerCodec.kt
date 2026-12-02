package com.example.llamacppondevice.engine

import com.example.llamacppondevice.flwr.Parameters
import com.google.protobuf.ByteString

object OrtFlowerCodec {
    const val MODEL_TYPE = "ccl_onnx_model_v1"
    const val ARTIFACT_BUNDLE_TYPE = "ccl_ort_artifacts_zip_v1"

    fun model(modelBytes: ByteArray): Parameters = Parameters.newBuilder()
        .setTensorType(MODEL_TYPE)
        .addTensors(ByteString.copyFrom(modelBytes))
        .build()

    fun artifactBundle(parameters: Parameters): ByteArray {
        require(parameters.tensorType == ARTIFACT_BUNDLE_TYPE) {
            "Expected $ARTIFACT_BUNDLE_TYPE, got ${parameters.tensorType}"
        }
        require(parameters.tensorsCount == 1) {
            "Expected one ORT artifact bundle, got ${parameters.tensorsCount}"
        }
        return parameters.getTensors(0).toByteArray()
    }
}
