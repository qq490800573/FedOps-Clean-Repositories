package com.example.llamacppondevice.engine

import com.fedops.data.CompactIdxRows
import com.fedops.data.DeclaredNumericOperators
import org.json.JSONObject

/** A bounded local snapshot; lazy row access. Not a formal qualification attestation. */
internal class CompactSourceTensorProvider(
    private val rows: CompactIdxRows.Rows,
    private val ops: List<DeclaredNumericOperators.Step>,
    private val partitions: SourceDiagnosticPartitions,
    contract: JSONObject,
    private val sampler: TorchCpuSampler?
): GenericTensorDataProvider {
    private val lookup=FloatArray(256) { DeclaredNumericOperators.transform(it.toDouble(),ops) }
    private val contractDigest=tensorContractDigest(contract)
    private fun view(indices: List<Int>): List<GenericTensorSample> = object: AbstractList<GenericTensorSample>() {
        override val size: Int get()=indices.size
        override fun get(index: Int): GenericTensorSample {
            val row=indices[index]
            return GenericTensorSample(rows.valuesWithLookup(row,lookup),rows.label(row).toLong())
        }
    }
    override fun samples(split: String): List<GenericTensorSample> = view(when(split){
        "train"->partitions.train;"eval","validation"->partitions.validation;"test"->partitions.test;else->error("UNKNOWN_PARTITION")
    })
    override fun trainingEpoch(): List<GenericTensorSample> = view(sampler?.shuffledEpoch(partitions.train.size)?.map { partitions.train[it] } ?: partitions.train)
    override fun requireContract(contract: JSONObject) { require(tensorContractDigest(contract)==contractDigest) { "DATA_CONTRACT_BINDING_MISMATCH" } }
    override fun requireSourceDiagnosticPartitions(contract: JSONObject) { requireContract(contract);sourceDiagnosticDataBinding(contract) }
}
