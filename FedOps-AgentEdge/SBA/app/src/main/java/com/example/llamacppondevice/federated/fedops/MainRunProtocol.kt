package com.example.llamacppondevice.federated.fedops

import com.example.llamacppondevice.flwr.Scalar
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout
import com.example.llamacppondevice.engine.genericParameterFingerprint
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Only authenticated API discovery constructs this scope; never persisted in logs. */
class MainRunProtocol(val scope: JSONObject, private val token: String, val path: String, private val requireSession: ()->Unit) {
    var expiresAt: Long=0
    private var fitRound=0
    private var rpcRound=0
    private var pendingFit: Int? = null
    private var failedFit = false
    fun campaignKey(): String {requireSession();require(!failedFit) { "FAILED_ROUND_REQUIRES_NEW_RUN_SESSION" };require(System.currentTimeMillis()/1000<expiresAt);return scope.getString("campaignKey")}
    fun bearer(): String {campaignKey();return token}
    fun admission(config: Map<String,Scalar>): Map<String,Scalar> {
        require(config["fedops_campaign_key"]?.string==campaignKey()) { "RUN_SESSION_MISMATCH" }
        return mapOf("fedops_participation_token" to text(token))
    }
    fun validate(config: Map<String,Scalar>,parameters: FlowerParameters,layout: List<FlowerTensorLayout>,fit: Boolean) {
        admission(config)
        require(!failedFit) { "FAILED_ROUND_REQUIRES_NEW_RUN_SESSION" }
        if (fit) require(pendingFit == null) { "FIT_ALREADY_IN_PROGRESS" }
        val scalar=config["fedops_round"] ?: error("MISSING_ROUND")
        require(scalar.hasSint64() && scalar.sint64 in 1..Int.MAX_VALUE.toLong()) { "INVALID_ROUND" }
        val round=scalar.sint64.toInt()
        require(round in 1..scope.getInt("requiredRounds") && round==(if(fit) fitRound+1 else fitRound)) { "STALE_OR_NONCONTIGUOUS_ROUND" }
        for((key,field) in listOf("fedops_run_id" to "runId","fedops_source_release_id" to "sourceReleaseId","fedops_base_model_id" to "baseModelVersionId","fedops_target_model_id" to "targetModelVersionId")) require(config[key]?.string==scope.getString(field)) { "RUN_SOURCE_MODEL_MISMATCH" }
        require(config["fedops_require_parameter_contract"]?.bool==true)
        val descriptor=JSONObject(config["fedops_parameter_contract"]?.string ?: error("MISSING_PARAMETER_CONTRACT"))
        require(descriptor.getInt("schemaVersion")==2 && descriptor.getString("selectionPolicy")=="pytorch-floating-state-fedbn-v2")
        require(descriptor.getString("fingerprint")==genericParameterFingerprint(layout))
        require(descriptor.getJSONArray("names").toString()==JSONArray(layout.map { it.name }).toString())
        validateLayout(parameters,layout)
        val expected=payload(parameters);val supplied=JSONArray(config["fedops_parameter_payload"]?.string ?: error("MISSING_PARAMETER_PAYLOAD"))
        require(expected.length()==supplied.length())
        for(i in 0 until expected.length()) for(key in listOf("shape","dtype","sha256")) require(expected.getJSONObject(i).get(key).toString()==supplied.getJSONObject(i).get(key).toString()) { "PARAMETER_PAYLOAD_MISMATCH" }
        rpcRound=round
        if(fit) pendingFit=round
    }
    fun completedFit(){campaignKey();require(!failedFit && pendingFit==fitRound+1 && rpcRound==pendingFit);fitRound=rpcRound;pendingFit=null}
    /** A failed/cancelled fit is not replayable: only new authenticated discovery may restart it. */
    fun failedFit(){failedFit=true;pendingFit=null}
    fun response(parameters: FlowerParameters?,layout: List<FlowerTensorLayout>): Map<String,Scalar> {
        campaignKey()
        val values=mutableMapOf("fedops_participation_token" to text(token),"fedops_run_id" to text(scope.getString("runId")),"fedops_source_release_id" to text(scope.getString("sourceReleaseId")),"fedops_round" to Scalar.newBuilder().setSint64(rpcRound.toLong()).build(),"fedops_base_model_id" to text(scope.getString("baseModelVersionId")),"fedops_target_model_id" to text(scope.getString("targetModelVersionId")))
        if(parameters!=null) {
            validateLayout(parameters,layout)
            values["fedops_require_parameter_contract"]=Scalar.newBuilder().setBool(true).build()
            values["fedops_parameter_contract"]=text(JSONObject().put("schemaVersion",2).put("selectionPolicy","pytorch-floating-state-fedbn-v2").put("fingerprint",genericParameterFingerprint(layout)).put("names",JSONArray(layout.map { it.name })).toString())
            values["fedops_parameter_payload"]=text(payload(parameters).toString())
        }
        return values
    }
    private fun validateLayout(parameters:FlowerParameters,layout:List<FlowerTensorLayout>) {
        require(parameters.tensors.size==layout.size && layout.map{it.name}.distinct().size==layout.size)
        parameters.tensors.zip(layout).forEach{(tensor,spec)->
            require(tensor.name==spec.name && tensor.shape.contentEquals(spec.shape) &&
                tensor.values.size==com.example.llamacppondevice.engine.checkedElementCount(spec.shape) && tensor.values.all(Float::isFinite)) { "PARAMETER_CONTRACT_MISMATCH" }
        }
    }
    private fun payload(parameters: FlowerParameters): JSONArray=JSONArray().apply {
        parameters.tensors.forEach { tensor ->
            val bytes=ByteBuffer.allocate(tensor.values.size*4).order(ByteOrder.LITTLE_ENDIAN)
            tensor.values.forEach { require(it.isFinite());bytes.putFloat(it) }
            val sha=MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString(""){"%02x".format(it)}
            put(JSONObject().put("shape",JSONArray(tensor.shape.toList())).put("dtype","<f4").put("sha256",sha))
        }
    }
    private fun text(value: String): Scalar=Scalar.newBuilder().setString(value).build()
}
