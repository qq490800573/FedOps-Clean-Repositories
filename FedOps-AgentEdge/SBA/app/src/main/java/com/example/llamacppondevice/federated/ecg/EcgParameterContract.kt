package com.example.llamacppondevice.federated.ecg

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout

/**
 * ECG1DCNN parameter contract used by the existing FedOps PyTorch runtime.
 *
 * IMPORTANT:
 * Flower Parameters does not carry tensor names. The order below therefore
 * mirrors the exact order emitted by FedOps parameter_contract.py:
 *
 *   model.state_dict().items()
 *      -> exclude names containing "bn"
 *
 * ECG1DCNN uses GroupNorm rather than BatchNorm, so all 14 trainable/state
 * tensors below are transported by the current FedOps runtime.
 */
object EcgParameterContract {

    const val TENSOR_COUNT = 14
    const val INPUT_LENGTH = 256
    const val NUM_CLASSES = 5
    const val EMBEDDING_SIZE = 128

    const val CONV1_WEIGHT = "features.0.weight"
    const val GN1_WEIGHT = "features.1.weight"
    const val GN1_BIAS = "features.1.bias"

    const val CONV2_WEIGHT = "features.4.weight"
    const val GN2_WEIGHT = "features.5.weight"
    const val GN2_BIAS = "features.5.bias"

    const val CONV3_WEIGHT = "features.8.weight"
    const val GN3_WEIGHT = "features.9.weight"
    const val GN3_BIAS = "features.9.bias"

    const val CONV4_WEIGHT = "features.12.weight"
    const val GN4_WEIGHT = "features.13.weight"
    const val GN4_BIAS = "features.13.bias"

    const val WEIGHT_PARAMETER_NAME = "classifier.1.weight"
    const val BIAS_PARAMETER_NAME = "classifier.1.bias"

    val layout: List<FlowerTensorLayout> = listOf(
        FlowerTensorLayout(
            name = CONV1_WEIGHT,
            shape = intArrayOf(32, 1, 7)
        ),
        FlowerTensorLayout(
            name = GN1_WEIGHT,
            shape = intArrayOf(32)
        ),
        FlowerTensorLayout(
            name = GN1_BIAS,
            shape = intArrayOf(32)
        ),

        FlowerTensorLayout(
            name = CONV2_WEIGHT,
            shape = intArrayOf(64, 32, 5)
        ),
        FlowerTensorLayout(
            name = GN2_WEIGHT,
            shape = intArrayOf(64)
        ),
        FlowerTensorLayout(
            name = GN2_BIAS,
            shape = intArrayOf(64)
        ),

        FlowerTensorLayout(
            name = CONV3_WEIGHT,
            shape = intArrayOf(128, 64, 3)
        ),
        FlowerTensorLayout(
            name = GN3_WEIGHT,
            shape = intArrayOf(128)
        ),
        FlowerTensorLayout(
            name = GN3_BIAS,
            shape = intArrayOf(128)
        ),

        FlowerTensorLayout(
            name = CONV4_WEIGHT,
            shape = intArrayOf(128, 128, 3)
        ),
        FlowerTensorLayout(
            name = GN4_WEIGHT,
            shape = intArrayOf(128)
        ),
        FlowerTensorLayout(
            name = GN4_BIAS,
            shape = intArrayOf(128)
        ),

        FlowerTensorLayout(
            name = WEIGHT_PARAMETER_NAME,
            shape = intArrayOf(NUM_CLASSES, EMBEDDING_SIZE)
        ),
        FlowerTensorLayout(
            name = BIAS_PARAMETER_NAME,
            shape = intArrayOf(NUM_CLASSES)
        )
    )

    val parameterNames: List<String> =
        layout.map { it.name }

    /**
     * Validate the decoded Android representation against the current
     * FedOps ECG wire contract.
     */
    fun validate(parameters: FlowerParameters) {
        require(parameters.tensors.size == layout.size) {
            "ECG parameter count mismatch: " +
                    "expected=${layout.size}, actual=${parameters.tensors.size}"
        }

        parameters.tensors.forEachIndexed { index, tensor ->
            val spec = layout[index]

            require(tensor.name == spec.name) {
                "ECG parameter[$index] name mismatch: " +
                        "expected=${spec.name}, actual=${tensor.name}"
            }

            require(tensor.shape.contentEquals(spec.shape)) {
                "ECG parameter[$index:${spec.name}] shape mismatch: " +
                        "expected=${spec.shape.contentToString()}, " +
                        "actual=${tensor.shape.contentToString()}"
            }

            val expectedValues =
                spec.shape.fold(1) { acc, dim -> acc * dim }

            require(tensor.values.size == expectedValues) {
                "ECG parameter[$index:${spec.name}] value count mismatch: " +
                        "expected=$expectedValues, actual=${tensor.values.size}"
            }

            tensor.values.forEachIndexed { valueIndex, value ->
                require(value.isFinite()) {
                    "ECG parameter[$index:${spec.name}] contains non-finite " +
                            "value at flat index $valueIndex"
                }
            }
        }
    }
}
