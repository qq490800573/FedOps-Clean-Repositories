package com.example.llamacppondevice.federated.inference

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Restricted, non-executable NumPy reader for the converter's float32 C-order parameter packs. */
object NpzParameterArchive {
    private const val MAX_BYTES = 512L * 1024L * 1024L
    fun read(file: File, shapes: Map<String, LongArray>): Map<String, DeviceFloatInput> {
        require(shapes.isNotEmpty())
        var consumed = 0L
        return ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().toList()
            val names = shapes.keys.map { "$it.npy" }.toSet()
            require(entries.size == names.size && entries.map { it.name }.toSet() == names) { "NPZ parameter names mismatch" }
            shapes.mapValues { (name, shape) ->
                val entry = zip.getEntry("$name.npy")
                require(!entry.isDirectory && entry.size in 0..MAX_BYTES) { "Invalid parameter entry size" }
                consumed = Math.addExact(consumed, entry.size)
                require(consumed <= MAX_BYTES) { "Parameter archive exceeds memory limit" }
                val bytes = zip.getInputStream(entry).use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= entry.size) { "NPZ entry exceeds declared size" }
                        output.write(buffer, 0, n)
                    }
                    require(total == entry.size) { "Truncated NPZ entry" }
                    output.toByteArray()
                }
                DeviceFloatInput(shape.copyOf(), decode(bytes, shape))
            }
        }
    }

    fun decode(bytes: ByteArray, expectedShape: LongArray): FloatArray {
        require(bytes.size >= 10 && bytes[0] == 0x93.toByte() && String(bytes, 1, 5, Charsets.US_ASCII) == "NUMPY") { "Invalid NPY magic" }
        val major = bytes[6].toInt() and 255
        require(major in 1..3 && bytes[7] == 0.toByte()) { "Unsupported NPY version" }
        val width = if (major == 1) 2 else 4
        require(bytes.size >= 8 + width)
        val lengthBuffer = ByteBuffer.wrap(bytes, 8, width).order(ByteOrder.LITTLE_ENDIAN)
        val length = if (width == 2) lengthBuffer.short.toInt() and 65535 else lengthBuffer.int
        require(length >= 0 && length <= bytes.size - 8 - width) { "Invalid NPY header length" }
        val header = String(bytes, 8 + width, length, Charsets.UTF_8)
        require(Regex("['\"]descr['\"]\\s*:\\s*['\"](?:<f4|\\|f4)['\"]").containsMatchIn(header)) { "Only little-endian float32 parameters supported" }
        require(Regex("['\"]fortran_order['\"]\\s*:\\s*False(?:\\s*[,}])").containsMatchIn(header)) { "C-order parameters required" }
        val shapeText = Regex("['\"]shape['\"]\\s*:\\s*\\(([^)]*)\\)").find(header)?.groupValues?.get(1) ?: error("NPY shape missing")
        val shape = shapeText.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty)?.toLong() }.toLongArray()
        require(shape.contentEquals(expectedShape) && shape.all { it > 0 }) { "NPY parameter shape mismatch" }
        val count = shape.fold(1L) { size, dim -> Math.multiplyExact(size, dim) }
        require(count in 1..Int.MAX_VALUE.toLong())
        val offset = 8 + width + length
        require(Math.multiplyExact(count, 4L) == (bytes.size - offset).toLong()) { "NPY parameter byte count mismatch" }
        val buffer = ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(count.toInt()).also { buffer.get(it); require(it.all(Float::isFinite)) { "Nonfinite NPY parameter" } }
    }
}
