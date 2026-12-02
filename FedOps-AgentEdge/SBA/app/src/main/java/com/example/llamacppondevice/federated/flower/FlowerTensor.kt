package com.example.llamacppondevice.federated.flower

data class FlowerTensor(
    val name: String,
    val shape: IntArray,
    val values: FloatArray
)

data class FlowerTensorLayout(
    val name: String,
    val shape: IntArray
)

data class FlowerParameters(
    val tensors: List<FlowerTensor>
)