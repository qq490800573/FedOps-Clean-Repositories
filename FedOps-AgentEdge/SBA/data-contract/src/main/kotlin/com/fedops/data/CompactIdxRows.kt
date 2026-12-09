package com.fedops.data

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** Bounded uint8 IDX storage; materializes only one model input per read.
 * Raw local files only. No dataset names, implicit preprocessing, JSON, or training authorization.
 */
object CompactIdxRows {
    class Rows internal constructor(val shape: List<Int>, private val width: Int,
                                    private val pixels: ByteArray, private val labels: ByteArray) {
        val size: Int get() = labels.size
        fun label(index: Int): Int { require(index in 0 until size); return labels[index].toInt() and 255 }
        fun valuesWithLookup(index: Int, lookup: FloatArray): FloatArray {
            require(index in 0 until size && lookup.size==256)
            val offset=index*width
            return FloatArray(width) { j -> lookup[pixels[offset+j].toInt() and 255] }
        }
        fun values(index: Int, operators: List<DeclaredNumericOperators.Step>): FloatArray {
            require(index in 0 until size)
            val offset = index * width
            return FloatArray(width) { j -> DeclaredNumericOperators.transform((pixels[offset+j].toInt() and 255).toDouble(), operators) }
        }
    }
    private data class Raw(val dims: List<Int>, val bytes: ByteArray)
    private fun read(file: File, rankRange: IntRange): Raw {
        require(file.isFile && file.length() in 8..(64L*1024*1024)) { "IDX_FILE_SIZE" }
        return read(file.inputStream(), file.length(), rankRange)
    }
    private fun read(stream: InputStream, length: Long, rankRange: IntRange): Raw {
        require(length in 8..(64L*1024*1024)) { "IDX_FILE_SIZE" }
        return DataInputStream(stream.buffered()).use { input ->
            val magic = input.readInt(); val rank = magic and 255
            require(magic ushr 8 == 8 && rank in rankRange) { "IDX_TYPE_RANK" }
            val dims = List(rank) { input.readInt().also { require(it > 0) } }
            require(dims.first() <= 100000)
            val width = dims.drop(1).fold(1L) { a,b -> Math.multiplyExact(a,b.toLong()).also { require(it <= 65536) } }
            val count = Math.multiplyExact(dims.first().toLong(),width)
            require(count <= 64L*1024*1024 && length == 4L+4L*rank+count) { "IDX_LENGTH" }
            val payload = ByteArray(count.toInt()); input.readFully(payload); require(input.read() == -1)
            Raw(dims,payload)
        }
    }
    fun open(input: File, target: File): Rows {
        return paired(read(input,2..8),read(target,1..1))
    }
    fun openZip(file: File, inputName: String, targetName: String): Rows {
        require(file.isFile && file.length() in 1..(128L*1024*1024))
        require(inputName != targetName && listOf(inputName,targetName).all { name ->
            name.isNotBlank() && !name.startsWith("/") && !name.contains('\\') &&
                name.split('/').none { it.isEmpty() || it == "." || it == ".." }
        }) { "IDX_ENTRY_PATH" }
        return ZipFile(file).use { zip ->
            val entries=zip.entries().toList()
            require(entries.size<=2048 && entries.map { it.name }.distinct().size==entries.size) { "IDX_ARCHIVE_ENTRIES" }
            require(entries.all { it.size in 0..(64L*1024*1024) } && entries.sumOf { it.size }<=128L*1024*1024) { "IDX_ARCHIVE_LIMIT" }
            val x=entries.singleOrNull { it.name==inputName && !it.isDirectory } ?: error("IDX_INPUT_ENTRY_MISSING")
            val y=entries.singleOrNull { it.name==targetName && !it.isDirectory } ?: error("IDX_TARGET_ENTRY_MISSING")
            paired(read(zip.getInputStream(x),x.size,2..8),read(zip.getInputStream(y),y.size,1..1))
        }
    }
    private fun paired(x: Raw,y: Raw): Rows {
        require(x.dims.first() == y.dims.first() && y.bytes.size > 1) { "IDX_SAMPLE_COUNT_MISMATCH" }
        return Rows(x.dims.drop(1),x.bytes.size/y.bytes.size,x.bytes,y.bytes)
    }
}
