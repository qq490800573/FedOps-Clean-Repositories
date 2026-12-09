package com.example.llamacppondevice.engine

import com.example.llamacppondevice.flwr.Parameters
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

object FlowerParameterCodec {

    private const val TENSOR_TYPE = "numpy.ndarray"
    private val MAGIC = byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte())
    private const val VERSION_MAJOR: Byte = 1
    private const val VERSION_MINOR: Byte = 0

    fun toProto(parameters: WeightLstmParameters): Parameters {
        return toProto(parameters.tensors)
    }

    fun toProto(parameters: StepsLinearParameters): Parameters {
        return toProto(parameters.tensors)
    }

    private fun toProto(tensors: List<TensorSpec>): Parameters {
        val builder = Parameters.newBuilder()
            .setTensorType(TENSOR_TYPE)

        tensors.forEach { tensor ->
            builder.addTensors(ByteString.copyFrom(encodeNpyFloat32(tensor.shape, tensor.values)))
        }

        return builder.build()
    }

    fun fromProto(parameters: Parameters): WeightLstmParameters {
        val expectedCount = WeightLstmParameterLayout.specs.size
        require(parameters.tensorsCount == expectedCount) {
            "Expected $expectedCount tensors, got ${parameters.tensorsCount}"
        }

        val tensors = WeightLstmParameterLayout.specs.mapIndexed { index, spec ->
            val decoded = decodeNpyFloat32(parameters.getTensors(index).toByteArray())

            require(decoded.shape.contentEquals(spec.shape)) {
                "Tensor[$index:${spec.name}] shape mismatch: expected=${spec.shape.contentToString()}, actual=${decoded.shape.contentToString()}"
            }

            TensorSpec(
                name = spec.name,
                shape = spec.shape.copyOf(),
                values = decoded.values
            )
        }

        return WeightLstmParameters(tensors)
    }

    fun fromProtoSteps(parameters: Parameters): StepsLinearParameters {
        val tensors = decodeByLayout(parameters, StepsLinearParameterLayout.specs)
        return StepsLinearParameters(tensors)
    }

    private fun decodeByLayout(
        parameters: Parameters,
        layout: List<TensorLayoutSpec>
    ): List<TensorSpec> {
        require(parameters.tensorsCount == layout.size) {
            "Expected ${layout.size} tensors, got ${parameters.tensorsCount}"
        }

        return layout.mapIndexed { index, spec ->
            val decoded = decodeNpyFloat32(parameters.getTensors(index).toByteArray())

            require(decoded.shape.contentEquals(spec.shape)) {
                "Tensor[$index:${spec.name}] shape mismatch: expected=${spec.shape.contentToString()}, actual=${decoded.shape.contentToString()}"
            }

            TensorSpec(
                name = spec.name,
                shape = spec.shape.copyOf(),
                values = decoded.values
            )
        }
    }

    private data class DecodedNpyFloat32(
        val shape: IntArray,
        val values: FloatArray
    )

    private fun encodeNpyFloat32(shape: IntArray, values: FloatArray): ByteArray {
        val expected = shape.fold(1) { acc, v -> acc * v }
        require(values.size == expected) {
            "encodeNpyFloat32 shape/value mismatch: shape=${shape.contentToString()} values=${values.size} expected=$expected"
        }

        val shapeString = buildShapeString(shape)
        val headerDict = "{'descr': '<f4', 'fortran_order': False, 'shape': $shapeString, }"

        // NumPy .npy v1.0:
        // magic(6) + version(2) + header_len(2 little-endian) + header(padded, newline terminated)
        val preambleSize = 10
        val headerBytesRaw = headerDict.toByteArray(StandardCharsets.US_ASCII)

        var padding = 16 - ((preambleSize + headerBytesRaw.size + 1) % 16)
        if (padding == 16) padding = 0

        val headerFinal = (headerDict + " ".repeat(padding) + "\n")
            .toByteArray(StandardCharsets.US_ASCII)

        require(headerFinal.size <= 65535) {
            "NPY header too large for v1.0: ${headerFinal.size}"
        }

        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        out.write(byteArrayOf(VERSION_MAJOR, VERSION_MINOR))

        val headerLen = headerFinal.size
        out.write(byteArrayOf((headerLen and 0xFF).toByte(), ((headerLen ushr 8) and 0xFF).toByte()))
        out.write(headerFinal)

        val dataBuffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { dataBuffer.putFloat(it) }
        out.write(dataBuffer.array())

        return out.toByteArray()
    }

    private fun decodeNpyFloat32(bytes: ByteArray): DecodedNpyFloat32 {
        require(bytes.size >= 10) { "Invalid NPY payload: too short" }

        for (i in MAGIC.indices) {
            require(bytes[i] == MAGIC[i]) { "Invalid NPY magic at index $i" }
        }

        val major = bytes[6].toInt() and 0xFF
        val minor = bytes[7].toInt() and 0xFF
        require(major == 1 && minor == 0) {
            "Unsupported NPY version: $major.$minor"
        }

        val headerLen = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
        val headerStart = 10
        val headerEnd = headerStart + headerLen
        require(bytes.size >= headerEnd) { "Invalid NPY payload: truncated header" }

        val header = bytes.copyOfRange(headerStart, headerEnd).toString(StandardCharsets.US_ASCII).trim()

        require(header.contains("'descr': '<f4'") || header.contains("\"descr\": \"<f4\"")) {
            "Only float32 little-endian NPY is supported. Header=$header"
        }
        require(header.contains("False")) {
            "Fortran-order arrays are not supported. Header=$header"
        }

        val shape = parseShapeFromHeader(header)
        val count = shape.fold(1) { acc, v -> acc * v }

        val dataStart = headerEnd
        val dataBytes = bytes.size - dataStart
        require(dataBytes == count * 4) {
            "NPY data size mismatch: expected=${count * 4}, actual=$dataBytes"
        }

        val buffer = ByteBuffer.wrap(bytes, dataStart, dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val values = FloatArray(count)
        for (i in 0 until count) {
            values[i] = buffer.getFloat()
        }

        return DecodedNpyFloat32(shape, values)
    }

    private fun buildShapeString(shape: IntArray): String {
        return when (shape.size) {
            1 -> "(${shape[0]},)"
            else -> "(" + shape.joinToString(", ") + ")"
        }
    }

    private fun parseShapeFromHeader(header: String): IntArray {
        val shapeKeyIndex = header.indexOf("'shape':")
            .takeIf { it >= 0 }
            ?: header.indexOf("\"shape\":").takeIf { it >= 0 }
            ?: error("NPY header missing shape: $header")

        val open = header.indexOf('(', shapeKeyIndex)
        val close = header.indexOf(')', open)
        require(open >= 0 && close > open) { "Invalid NPY shape section: $header" }

        val inside = header.substring(open + 1, close)
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        require(inside.isNotEmpty()) { "Empty NPY shape: $header" }

        return inside.map { token ->
            token.toIntOrNull() ?: error("Invalid NPY shape token '$token' in header: $header")
        }.toIntArray()
    }
}
