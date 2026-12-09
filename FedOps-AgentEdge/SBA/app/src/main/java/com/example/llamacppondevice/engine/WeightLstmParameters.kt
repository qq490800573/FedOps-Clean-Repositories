package com.example.llamacppondevice.engine

data class TensorSpec(
    val name: String,
    val shape: IntArray,
    val values: FloatArray
) {
    fun elementCount(): Int = shape.fold(1) { acc, v -> acc * v }

    init {
        require(values.size == elementCount()) {
            "TensorSpec[$name] values.size=${values.size} does not match shape=${shape.contentToString()} elementCount=${elementCount()}"
        }
    }
}

data class WeightLstmParameters(
    val tensors: List<TensorSpec>
) {
    init {
        require(tensors.size == WeightLstmParameterLayout.specs.size) {
            "Expected ${WeightLstmParameterLayout.specs.size} tensors, got ${tensors.size}"
        }

        WeightLstmParameterLayout.specs.forEachIndexed { index, expected ->
            val actual = tensors[index]
            require(actual.name == expected.name) {
                "Tensor[$index] name mismatch: expected=${expected.name}, actual=${actual.name}"
            }
            require(actual.shape.contentEquals(expected.shape)) {
                "Tensor[$index] shape mismatch: expected=${expected.shape.contentToString()}, actual=${actual.shape.contentToString()}"
            }
        }
    }
}

data class StepsLinearParameters(
    val tensors: List<TensorSpec>
) {
    init {
        require(tensors.size == StepsLinearParameterLayout.specs.size) {
            "Expected ${StepsLinearParameterLayout.specs.size} tensors, got ${tensors.size}"
        }

        StepsLinearParameterLayout.specs.forEachIndexed { index, expected ->
            val actual = tensors[index]
            require(actual.name == expected.name) {
                "Tensor[$index] name mismatch: expected=${expected.name}, actual=${actual.name}"
            }
            require(actual.shape.contentEquals(expected.shape)) {
                "Tensor[$index] shape mismatch: expected=${expected.shape.contentToString()}, actual=${actual.shape.contentToString()}"
            }
        }
    }
}

data class TensorLayoutSpec(
    val name: String,
    val shape: IntArray
) {
    fun elementCount(): Int = shape.fold(1) { acc, v -> acc * v }
}

object WeightLstmParameterLayout {
    val specs: List<TensorLayoutSpec> = listOf(
        TensorLayoutSpec("lstm.weight_ih_l0", intArrayOf(128, 3)),
        TensorLayoutSpec("lstm.weight_hh_l0", intArrayOf(128, 32)),
        TensorLayoutSpec("lstm.bias_ih_l0", intArrayOf(128)),
        TensorLayoutSpec("lstm.bias_hh_l0", intArrayOf(128)),
        TensorLayoutSpec("fc1.weight", intArrayOf(32, 32)),
        TensorLayoutSpec("fc1.bias", intArrayOf(32)),
        TensorLayoutSpec("fc2.weight", intArrayOf(16, 32)),
        TensorLayoutSpec("fc2.bias", intArrayOf(16)),
        TensorLayoutSpec("fc3.weight", intArrayOf(1, 16)),
        TensorLayoutSpec("fc3.bias", intArrayOf(1)),
    )

    fun zeroParameters(): WeightLstmParameters {
        val tensors = specs.map { spec ->
            TensorSpec(
                name = spec.name,
                shape = spec.shape.copyOf(),
                values = FloatArray(spec.elementCount())
            )
        }
        return WeightLstmParameters(tensors)
    }

    fun fromTensorList(tensors: List<TensorSpec>): WeightLstmParameters {
        return WeightLstmParameters(
            tensors = specs.mapIndexed { index, spec ->
                val src = tensors[index]
                TensorSpec(
                    name = spec.name,
                    shape = spec.shape.copyOf(),
                    values = src.values.copyOf()
                )
            }
        )
    }
}

object StepsLinearParameterLayout {
    val specs: List<TensorLayoutSpec> = listOf(
        TensorLayoutSpec("linear.weight", intArrayOf(1, 7)),
        TensorLayoutSpec("linear.bias", intArrayOf(1)),
    )

    fun zeroParameters(): StepsLinearParameters {
        val tensors = specs.map { spec ->
            TensorSpec(
                name = spec.name,
                shape = spec.shape.copyOf(),
                values = FloatArray(spec.elementCount())
            )
        }
        return StepsLinearParameters(tensors)
    }

    fun fromTensorList(tensors: List<TensorSpec>): StepsLinearParameters {
        return StepsLinearParameters(
            tensors = specs.mapIndexed { index, spec ->
                val src = tensors[index]
                TensorSpec(
                    name = spec.name,
                    shape = spec.shape.copyOf(),
                    values = src.values.copyOf()
                )
            }
        )
    }
}
