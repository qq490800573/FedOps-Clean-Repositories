package com.example.llamacppondevice.engine

import com.example.llamacppondevice.federated.flower.FlowerParameters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.sqrt

/** Bounded diagnostic reader for ORT 1.19.2's official Checkpoint/OptimizerGroup/Tensor FlatBuffer schema.
 * Reads actual first-step moments, so Dropout RNG differences cannot masquerade as optimizer errors.
 * This neither edits checkpoints nor implements a production optimizer/trainer.
 */
// Each reader owns a fixed-size window. Independent moment windows avoid
// alternating seeks while comparing the two AdamW moment streams.
internal class CheckpointWindow(private val file: RandomAccessFile, private val limit: Int) {
    private val buffer = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
    private var base = -1
    private var loaded = 0
    private fun at(offset: Int, size: Int): Int {
        require(offset >= 0 && size in 1..8 && offset.toLong() + size <= limit)
        if (base < 0 || offset < base || offset.toLong() + size > base.toLong() + loaded) {
            base = offset
            loaded = minOf(buffer.capacity(), limit - offset)
            file.seek(base.toLong())
            file.readFully(buffer.array(), 0, loaded)
        }
        return offset - base
    }
    fun byte(offset: Int): Byte = buffer.get(at(offset, 1))
    fun int(offset: Int): Int = buffer.getInt(at(offset, 4))
    fun long(offset: Int): Long = buffer.getLong(at(offset, 8))
    fun ushort(offset: Int): Int = buffer.getShort(at(offset, 2)).toInt() and 65535
    fun float(offset: Int): Float = buffer.getFloat(at(offset, 4))
}

internal class CheckpointOptimizerParity private constructor(private val file: RandomAccessFile) {
    companion object {
        fun <T> withFile(checkpoint: File, action: (CheckpointOptimizerParity) -> T): T =
            RandomAccessFile(checkpoint, "r").use { action(CheckpointOptimizerParity(it)) }
    }
    private val limit = file.length().also { require(it in 8L..64000000L) }.toInt()
    private val data = CheckpointWindow(file, limit)
    private fun valid(offset: Int, size: Int) { require(offset >= 0 && size >= 0 && offset.toLong() + size <= limit) }
    private fun int(offset: Int): Int { valid(offset, 4); return data.int(offset) }
    private fun long(offset: Int): Long { valid(offset, 8); return data.long(offset) }
    private fun ushort(offset: Int): Int { valid(offset, 2); return data.ushort(offset) }
    private fun target(offset: Int): Int = Math.addExact(offset, int(offset)).also { valid(it, 4) }
    private fun field(table: Int, index: Int): Int {
        val vtable = Math.subtractExact(table, int(table))
        val slot = 4 + index * 2
        if (slot + 2 > ushort(vtable)) return 0
        val offset = ushort(vtable + slot)
        return if (offset == 0) 0 else (table + offset).also { valid(it, 1) }
    }
    private fun tables(table: Int, index: Int): List<Int> {
        val f = field(table, index); if (f == 0) return emptyList()
        val vector = target(f); val count = int(vector)
        require(count in 0..10000)
        valid(vector + 4, count * 4)
        return List(count) { target(vector + 4 + it * 4) }
    }
    private fun text(table: Int, index: Int): String {
        val position = target(field(table, index));val size = int(position)
        require(size in 1..1000);valid(position + 4, size)
        return ByteArray(size) { data.byte(position + 4 + it) }.toString(Charsets.UTF_8)
    }
    private class Moment(private val window: CheckpointWindow, private val offset: Int, private val count: Int) {
        operator fun get(index: Int): Float {
            require(index in 0 until count)
            return window.float(offset + index * 4).also { require(it.isFinite()) }
        }
    }
    private fun tensor(table: Int, expectedShape: IntArray): Moment {
        require(int(field(table, 3)) == 1) { "Checkpoint tensor is not float32" }
        val dims = target(field(table, 2))
        require(int(dims) == expectedShape.size)
        expectedShape.forEachIndexed { i, dimension -> require(long(dims + 4 + i * 8) == dimension.toLong()) }
        val external = field(table, 6)
        require(external == 0 || long(external) == -1L) { "External checkpoint data is not supported by this diagnostic" }
        val vector = target(field(table, 4));val bytes = int(vector)
        val count = expectedShape.fold(1) { a, b -> Math.multiplyExact(a, b) }
        require(bytes.toLong() == count.toLong() * 4L);valid(vector + 4, bytes)
        return Moment(CheckpointWindow(file, limit), vector + 4, count)
    }
    private val groups: List<Int>
    init {
        require(ByteArray(4) { data.byte(4 + it) }.toString(Charsets.US_ASCII) == "ODTC")
        val root = int(0)
        require(int(field(root, 0)) == 2) { "Unsupported ORT checkpoint version" }
        groups = tables(root, 2)
    }
    fun requireFresh() {
        groups.forEach { group -> val step = field(group, 1);require(step == 0 || long(step) == 0L) { "Optimizer state was not reset" } }
    }
    fun verifyFirstAdamWStep(before: FlowerParameters, after: FlowerParameters, learningRate: Double = 0.001, weightDecay: Double = 0.0001, epsilon: Double = 1e-8, beta1: Double = 0.9, beta2: Double = 0.999): Double {
        require(learningRate.isFinite() && learningRate>0 && weightDecay.isFinite() && weightDecay>=0 && epsilon.isFinite() && epsilon>0 && beta1 in 0.0..<1.0 && beta2 in 0.0..<1.0)
        require(groups.size == 1 && long(field(groups.single(), 1)) == 1L)
        val state = tables(groups.single(), 3).associateBy { text(it, 0) }
        require(state.size == before.tensors.size && after.tensors.size == before.tensors.size)
        var maxError = 0.0
        before.tensors.zip(after.tensors).forEach { (initial, updated) ->
            require(initial.name == updated.name && initial.shape.contentEquals(updated.shape))
            val moments = tables(checkNotNull(state[initial.name]), 1).associateBy { text(it, 0) }
            require(moments.keys == setOf("momentum0", "momentum1"))
            val first = tensor(checkNotNull(moments["momentum0"]), initial.shape)
            val second = tensor(checkNotNull(moments["momentum1"]), initial.shape)
            initial.values.indices.forEach { i ->
                val m = first[i]; val v = second[i]
                require(v >= 0f)
                // PyTorch AdamW mode 0: decoupled weight decay, bias-corrected moments, eps after sqrt(v_hat).
                val wanted = initial.values[i].toDouble() * (1.0 - learningRate * weightDecay) -
                    learningRate * (m.toDouble() / (1.0-beta1)) / (sqrt(v.toDouble() / (1.0-beta2)) + epsilon)
                val error = abs(wanted - updated.values[i])
                require(error <= 2e-6 + 1e-4 * abs(wanted)) { "AdamW mismatch ${initial.name}[$i]: $error" }
                maxError = maxOf(maxError, error)
            }
        }
        return maxError
    }
}
