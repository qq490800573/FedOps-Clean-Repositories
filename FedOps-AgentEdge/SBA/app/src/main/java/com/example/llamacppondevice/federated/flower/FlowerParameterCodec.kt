package com.example.llamacppondevice.federated.flower

import com.example.llamacppondevice.flwr.Parameters
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

object FlowerParameterCodec {

    private const val TENSOR_TYPE =
        "numpy.ndarray"

    private val MAGIC =
        byteArrayOf(
            0x93.toByte(),
            'N'.code.toByte(),
            'U'.code.toByte(),
            'M'.code.toByte(),
            'P'.code.toByte(),
            'Y'.code.toByte()
        )

    private const val VERSION_MAJOR:
            Byte = 1

    private const val VERSION_MINOR:
            Byte = 0

    /**
     * Generic Android parameters -> Flower Parameters.
     */
    fun toProto(
        parameters: FlowerParameters
    ): Parameters {

        val builder =
            Parameters
                .newBuilder()
                .setTensorType(
                    TENSOR_TYPE
                )

        parameters
            .tensors
            .forEach { tensor ->

                builder.addTensors(
                    ByteString.copyFrom(
                        encodeNpyFloat32(
                            shape =
                                tensor.shape,

                            values =
                                tensor.values
                        )
                    )
                )
            }

        return builder.build()
    }

    /**
     * Flower Parameters -> Generic Android parameters.
     *
     * Flower itself does not carry tensor names,
     * therefore the Task/Model manifest provides layout.
     */
    fun fromProto(
        parameters: Parameters,
        layout: List<FlowerTensorLayout>
    ): FlowerParameters {

        require(parameters.tensorType == TENSOR_TYPE) { "Unsupported Flower tensor type" }
        require(layout.map { it.name }.let { it.all(String::isNotBlank) && it.distinct().size==it.size }) { "Invalid ordered tensor names" }
        require(
            parameters.tensorsCount ==
                    layout.size
        ) {
            "Expected ${layout.size} tensors, " +
                    "got ${parameters.tensorsCount}"
        }

        val tensors =
            layout.mapIndexed {
                    index,
                    spec ->

                val decoded =
                    decodeNpyFloat32(
                        parameters
                            .getTensors(index)
                            .toByteArray()
                    )

                require(
                    decoded.shape
                        .contentEquals(
                            spec.shape
                        )
                ) {

                    "Tensor[$index:${spec.name}] " +
                            "shape mismatch: " +
                            "expected=" +
                            spec.shape.contentToString() +
                            ", actual=" +
                            decoded.shape.contentToString()
                }

                FlowerTensor(
                    name =
                        spec.name,

                    shape =
                        spec.shape.copyOf(),

                    values =
                        decoded.values
                )
            }

        return FlowerParameters(
            tensors = tensors
        )
    }

    /**
     * Raw Flower tensor inspection result.
     *
     * Flower Parameters do not carry tensor names, so this inspector exposes
     * only transport-level information that can be recovered directly from
     * each NPY payload.
     */
    data class InspectedTensor(
        val index: Int,
        val shape: IntArray,
        val valueCount: Int,
        val byteCount: Int
    )

    /**
     * Inspect Flower Parameters without requiring a Task-specific layout.
     *
     * This is useful while bringing an existing FedOps runtime to Android:
     * it lets Logcat show the exact tensor count/order/shapes sent by Server
     * before Android has a matching local contract.
     */
    fun inspectProto(
        parameters: Parameters
    ): List<InspectedTensor> {

        return (0 until parameters.tensorsCount).map { index ->

            val rawBytes =
                parameters
                    .getTensors(index)
                    .toByteArray()

            val decoded =
                decodeNpyFloat32(
                    rawBytes
                )

            InspectedTensor(
                index = index,
                shape = decoded.shape.copyOf(),
                valueCount = decoded.values.size,
                byteCount = rawBytes.size
            )
        }
    }

    private data class DecodedNpyFloat32(
        val shape: IntArray,
        val values: FloatArray
    )

    private fun encodeNpyFloat32(
        shape: IntArray,
        values: FloatArray
    ): ByteArray {

        val expected =
            com.example.llamacppondevice.engine.checkedElementCount(shape)

        require(
            values.size ==
                    expected
        ) {

            "shape/value mismatch: " +
                    "shape=${shape.contentToString()}, " +
                    "values=${values.size}, " +
                    "expected=$expected"
        }

        require(values.all(Float::isFinite)) { "Nonfinite Flower parameter" }
        val shapeString =
            buildShapeString(
                shape
            )

        val headerDict =
            "{'descr': '<f4', " +
                    "'fortran_order': False, " +
                    "'shape': $shapeString, }"

        val preambleSize =
            10

        val rawHeader =
            headerDict.toByteArray(
                StandardCharsets.US_ASCII
            )

        var padding =
            16 -
                    (
                            (
                                    preambleSize +
                                            rawHeader.size +
                                            1
                                    ) %
                                    16
                            )

        if (
            padding == 16
        ) {
            padding = 0
        }

        val finalHeader =
            (
                    headerDict +
                            " ".repeat(
                                padding
                            ) +
                            "\n"
                    )
                .toByteArray(
                    StandardCharsets.US_ASCII
                )

        require(
            finalHeader.size <=
                    65535
        ) {
            "NPY header too large"
        }

        val out =
            ByteArrayOutputStream()

        out.write(
            MAGIC
        )

        out.write(
            byteArrayOf(
                VERSION_MAJOR,
                VERSION_MINOR
            )
        )

        val headerLength =
            finalHeader.size

        out.write(
            byteArrayOf(
                (
                        headerLength and
                                0xFF
                        ).toByte(),

                (
                        (
                                headerLength ushr
                                        8
                                ) and
                                0xFF
                        ).toByte()
            )
        )

        out.write(
            finalHeader
        )

        val buffer =
            ByteBuffer
                .allocate(
                    values.size *
                            4
                )
                .order(
                    ByteOrder.LITTLE_ENDIAN
                )

        values.forEach {
            buffer.putFloat(it)
        }

        out.write(
            buffer.array()
        )

        return out.toByteArray()
    }

    private fun decodeNpyFloat32(
        bytes: ByteArray
    ): DecodedNpyFloat32 {

        require(
            bytes.size >= 10
        ) {
            "Invalid NPY payload"
        }

        for (
        index in
        MAGIC.indices
        ) {

            require(
                bytes[index] ==
                        MAGIC[index]
            ) {
                "Invalid NPY magic"
            }
        }

        val major =
            bytes[6]
                .toInt() and
                    0xFF

        val minor =
            bytes[7]
                .toInt() and
                    0xFF

        require(
            major == 1 &&
                    minor == 0
        ) {
            "Unsupported NPY version: " +
                    "$major.$minor"
        }

        val headerLength =
            (
                    bytes[8]
                        .toInt() and
                            0xFF
                    ) or
                    (
                            (
                                    bytes[9]
                                        .toInt() and
                                            0xFF
                                    ) shl
                                    8
                            )

        val headerStart =
            10

        val headerEnd =
            headerStart +
                    headerLength

        require(
            bytes.size >=
                    headerEnd
        )

        val header =
            bytes
                .copyOfRange(
                    headerStart,
                    headerEnd
                )
                .toString(
                    StandardCharsets.US_ASCII
                )
                .trim()

        require(
            header.contains(
                "'descr': '<f4'"
            ) ||
                    header.contains(
                        "\"descr\": \"<f4\""
                    )
        ) {
            "Only float32 little-endian NPY is supported"
        }

        require(Regex("""['"]fortran_order['"]\s*:\s*False(?=\s*[,}])""").findAll(header).count()==1) {
            "Fortran-order arrays are not supported"
        }

        val shape =
            parseShapeFromHeader(
                header
            )

        val count =
            com.example.llamacppondevice.engine.checkedElementCount(shape)

        val dataStart =
            headerEnd

        val dataBytes =
            bytes.size -
                    dataStart

        require(
            dataBytes ==
                    count * 4
        ) {
            "NPY data size mismatch"
        }

        val buffer =
            ByteBuffer
                .wrap(
                    bytes,
                    dataStart,
                    dataBytes
                )
                .order(
                    ByteOrder.LITTLE_ENDIAN
                )

        val values =
            FloatArray(
                count
            )

        for (
        index in
        0 until count
        ) {

            values[index] =
                buffer.getFloat().also { require(it.isFinite()) { "Nonfinite Flower parameter" } }
        }

        return DecodedNpyFloat32(
            shape = shape,
            values = values
        )
    }

    private fun buildShapeString(
        shape: IntArray
    ): String {

        return when (
            shape.size
        ) {

            1 ->
                "(${shape[0]},)"

            else ->
                "(" +
                        shape.joinToString(
                            ", "
                        ) +
                        ")"
        }
    }

    private fun parseShapeFromHeader(
        header: String
    ): IntArray {

        val shapeKeyIndex =
            header
                .indexOf(
                    "'shape':"
                )
                .takeIf {
                    it >= 0
                }
                ?: header
                    .indexOf(
                        "\"shape\":"
                    )
                    .takeIf {
                        it >= 0
                    }
                ?: error(
                    "NPY header missing shape"
                )

        val open =
            header.indexOf(
                '(',
                shapeKeyIndex
            )

        val close =
            header.indexOf(
                ')',
                open
            )

        require(
            open >= 0 &&
                    close > open
        )

        return header
            .substring(
                open + 1,
                close
            )
            .split(",")
            .map {
                it.trim()
            }
            .filter {
                it.isNotEmpty()
            }
            .map {
                    token ->

                token.toIntOrNull()
                    ?: error(
                        "Invalid shape token: $token"
                    )
            }
            .toIntArray()
    }
}