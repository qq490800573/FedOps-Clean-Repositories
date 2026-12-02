package com.fedops.data

import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile

/** Format-driven uint8 IDX pairing. No filename, dataset or Task assumptions. */
object IdxPairDecoder {
    data class PairData(val shape: List<Int>, val images: List<IntArray>, val labels: IntArray, val inputEntry: String, val targetEntry: String)
    fun read(file: File): PairData {
        var images: List<IntArray>? = null
        var labels: IntArray? = null
        var shape: List<Int>? = null
        var inputName: String? = null
        var targetName: String? = null
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            var count = 0
            var expanded = 0L
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                require(++count <= 2048 && entry.size in 0..(64L*1024*1024)) { "DATA_ARCHIVE_LIMIT" }
                expanded += entry.size
                require(expanded <= 128L*1024*1024) { "DATA_ARCHIVE_LIMIT" }
                if (entry.isDirectory || entry.size < 4) continue
                DataInputStream(zip.getInputStream(entry).buffered()).use entryRead@{ input ->
                    val magic = input.readInt()
                    if (magic ushr 8 != 8) return@entryRead
                    val rank = magic and 255
                    require(rank in 1..8) { "INVALID_IDX_RANK" }
                    val dims = List(rank) { input.readInt().also { require(it > 0) } }
                    val rows = dims.first()
                    require(rows <= 100000) { "DATA_SOURCE_BATCH_CAPACITY_EXCEEDED" }
                    val width = dims.drop(1).fold(1) { a,b -> Math.multiplyExact(a,b) }
                    require(width in 1..65536 && rows.toLong()*width <= 2000000) { "DATA_SOURCE_BATCH_CAPACITY_EXCEEDED" }
                    require(entry.size == 4L + 4L*rank + rows.toLong()*width) { "INVALID_IDX_LENGTH" }
                    if (rank == 1) {
                        require(labels == null) { "AMBIGUOUS_IDX_LABELS" }
                        targetName = entry.name
                        labels = IntArray(rows) { input.readUnsignedByte() }
                    } else {
                        require(images == null) { "AMBIGUOUS_IDX_INPUTS" }
                        inputName = entry.name
                        shape = dims.drop(1)
                        images = List(rows) { IntArray(width) { input.readUnsignedByte() } }
                    }
                    require(input.read() == -1) { "INVALID_IDX_LENGTH" }
                }
            }
        }
        val x = checkNotNull(images) { "MISSING_IDX_INPUT" }
        val y = checkNotNull(labels) { "MISSING_IDX_LABELS" }
        require(x.size == y.size && x.size > 1) { "IDX_SAMPLE_COUNT_MISMATCH" }
        return PairData(checkNotNull(shape),x,y,checkNotNull(inputName),checkNotNull(targetName))
    }
}
