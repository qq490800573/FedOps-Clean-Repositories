package com.example.llamacppondevice.federated.device

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout
import com.google.gson.JsonObject
import org.json.JSONObject

/**
 * Parameter Contract loaded from:
 *
 * contracts/parameter_contract.json
 *
 * This becomes the authoritative Android wire-layout source for FIT_INS /
 * FIT_RES decoding.
 *
 * The existing EcgParameterContract can remain in the project as a temporary
 * compatibility oracle while the ECG-specific trainer is retained.
 */
data class DeviceTensorSpec(
    val name: String,
    val shape: IntArray,
    val dtype: String,
    val elements: Int
)


class DeviceParameterContract private constructor(

    val schemaVersion: Int,

    val taskRuntimeKey: String,

    val fingerprint: String,

    val tensorCount: Int,

    val elementCount: Int,

    val tensors: List<DeviceTensorSpec>

) {

    val layout:
            List<FlowerTensorLayout> =
        tensors.map {
                spec ->

            FlowerTensorLayout(
                name =
                    spec.name,

                shape =
                    spec.shape.copyOf()
            )
        }


    fun validate(
        parameters: FlowerParameters
    ) {

        require(
            parameters.tensors.size ==
                tensors.size
        ) {
            "Device parameter count mismatch: " +
                "expected=${tensors.size}, " +
                "actual=${parameters.tensors.size}"
        }


        parameters.tensors
            .forEachIndexed {
                    index,
                    tensor ->

                val spec =
                    tensors[index]


                require(
                    tensor.name ==
                        spec.name
                ) {
                    "Device parameter[$index] name mismatch: " +
                        "expected=${spec.name}, " +
                        "actual=${tensor.name}"
                }


                require(
                    tensor.shape.contentEquals(
                        spec.shape
                    )
                ) {
                    "Device parameter[$index:${spec.name}] shape mismatch: " +
                        "expected=${spec.shape.contentToString()}, " +
                        "actual=${tensor.shape.contentToString()}"
                }


                require(
                    tensor.values.size ==
                        spec.elements
                ) {
                    "Device parameter[$index:${spec.name}] value count mismatch: " +
                        "expected=${spec.elements}, " +
                        "actual=${tensor.values.size}"
                }


                tensor.values
                    .forEachIndexed {
                            valueIndex,
                            value ->

                        require(
                            value.isFinite()
                        ) {
                            "Device parameter[$index:${spec.name}] " +
                                "contains NaN/Inf at flat index $valueIndex"
                        }
                    }
            }
    }


    /**
     * Transitional safety check.
     *
     * While EcgFullModelLocalTrainer remains ECG-specific, ensure the converted
     * Release describes exactly the same wire contract that the proven trainer
     * expects.
     *
     * When GenericTaskRuntime replaces the ECG-specific trainer, this check can
     * be removed.
     */
    fun requireCompatibleWithLegacyLayout(
        legacy:
            List<FlowerTensorLayout>
    ) {

        require(
            legacy.size ==
                layout.size
        ) {
            "Converted Device Release tensor count is not compatible with " +
                "the current ECG trainer: " +
                "release=${layout.size}, legacy=${legacy.size}"
        }


        layout.forEachIndexed {
                index,
                converted ->

            val old =
                legacy[index]


            require(
                converted.name ==
                    old.name
            ) {
                "Converted Release tensor[$index] name mismatch with " +
                    "current ECG trainer: " +
                    "release=${converted.name}, legacy=${old.name}"
            }


            require(
                converted.shape.contentEquals(
                    old.shape
                )
            ) {
                "Converted Release tensor[$index:${converted.name}] " +
                    "shape mismatch with current ECG trainer"
            }
        }
    }


    companion object {

        /** Generic model contract entry point; registry Task IDs are not runtime keys. */
        fun fromModelContract(root: JsonObject): DeviceParameterContract {
            val fingerprint = root.get("parameterSignatureFingerprint").asString
            require(fingerprint.matches(Regex("[a-f0-9]{64}"))) { "Invalid parameter signature fingerprint" }
            val rows = root.getAsJsonArray("parameters")
            require(rows.size() > 0) { "Empty model parameter contract" }
            val specs = rows.map { value ->
                val row = value.asJsonObject
                require(row.get("name").isJsonPrimitive && row.get("name").asJsonPrimitive.isString)
                val name = row.get("name").asString
                require(name.isNotBlank() && row.get("dtype").asString == "float32") { "Unsupported parameter name/dtype" }
                val shape = row.getAsJsonArray("shape").map { dimension ->
                    require(dimension.isJsonPrimitive && dimension.asJsonPrimitive.isNumber)
                    val dim = try { dimension.asBigDecimal.intValueExact() }
                              catch (error: ArithmeticException) { throw IllegalArgumentException("Invalid parameter dimension", error) }
                    require(dim > 0) { "Parameter dimensions must be positive" }; dim
                }.toIntArray()
                val elements = try { shape.fold(1) { n, dim -> Math.multiplyExact(n, dim) } }
                               catch (error: ArithmeticException) { throw IllegalArgumentException("Parameter element count overflow", error) }
                DeviceTensorSpec(name, shape, "float32", elements)
            }
            require(specs.map { it.name }.toSet().size == specs.size) { "Duplicate parameter name" }
            val elements = try { specs.fold(0) { n, spec -> Math.addExact(n, spec.elements) } }
                           catch (error: ArithmeticException) { throw IllegalArgumentException("Model element count overflow", error) }
            return DeviceParameterContract(1, "", fingerprint, specs.size, elements, specs)
        }


        fun parse(
            rawJson: String
        ): DeviceParameterContract {

            val root =
                JSONObject(
                    rawJson
                )


            val tensorsJson =
                root.getJSONArray(
                    "tensors"
                )


            val tensors =
                buildList {

                    for (
                        index in
                        0 until
                        tensorsJson.length()
                    ) {

                        val item =
                            tensorsJson
                                .getJSONObject(
                                    index
                                )


                        val shapeJson =
                            item.getJSONArray(
                                "shape"
                            )


                        val shape =
                            IntArray(
                                shapeJson.length()
                            ) {
                                    shapeIndex ->

                                shapeJson.getInt(
                                    shapeIndex
                                )
                            }


                        val calculatedElements =
                            shape.fold(
                                1
                            ) {
                                    acc,
                                    dim ->

                                acc * dim
                            }


                        val declaredElements =
                            item.optInt(
                                "elements",
                                calculatedElements
                            )


                        require(
                            declaredElements ==
                                calculatedElements
                        ) {
                            "Invalid converted parameter contract for " +
                                "${item.getString("name")}: " +
                                "declared elements=$declaredElements, " +
                                "calculated=$calculatedElements"
                        }


                        val dtype =
                            item.optString(
                                "dtype",
                                "float32"
                            )


                        require(
                            dtype.equals(
                                "float32",
                                ignoreCase = true
                            )
                        ) {
                            "Current Android Flower bridge supports float32 " +
                                "parameters only. " +
                                "Tensor=${item.getString("name")}, dtype=$dtype"
                        }


                        add(
                            DeviceTensorSpec(
                                name =
                                    item.getString(
                                        "name"
                                    ),

                                shape =
                                    shape,

                                dtype =
                                    dtype,

                                elements =
                                    declaredElements
                            )
                        )
                    }
                }


            val declaredCount =
                root.getInt(
                    "tensorCount"
                )


            require(
                declaredCount ==
                    tensors.size
            ) {
                "Converted parameter contract tensorCount mismatch: " +
                    "declared=$declaredCount, actual=${tensors.size}"
            }


            val calculatedElementCount =
                tensors.sumOf {
                    it.elements
                }


            val declaredElementCount =
                root.optInt(
                    "elementCount",
                    calculatedElementCount
                )


            require(
                declaredElementCount ==
                    calculatedElementCount
            ) {
                "Converted parameter contract elementCount mismatch: " +
                    "declared=$declaredElementCount, " +
                    "actual=$calculatedElementCount"
            }


            return DeviceParameterContract(
                schemaVersion =
                    root.getInt(
                        "schemaVersion"
                    ),

                taskRuntimeKey =
                    root.getString(
                        "taskRuntimeKey"
                    ),

                fingerprint =
                    root.getString(
                        "fingerprint"
                    ),

                tensorCount =
                    declaredCount,

                elementCount =
                    declaredElementCount,

                tensors =
                    tensors
            )
        }
    }
}
