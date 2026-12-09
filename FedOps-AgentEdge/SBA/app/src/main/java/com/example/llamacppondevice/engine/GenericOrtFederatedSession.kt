package com.example.llamacppondevice.engine

import com.example.llamacppondevice.IEngineCallback
import com.example.llamacppondevice.flwr.ClientMessage
import com.example.llamacppondevice.flwr.Code
import com.example.llamacppondevice.flwr.Scalar
import com.example.llamacppondevice.flwr.Status
import com.example.llamacppondevice.toolai.FederatedToolRegistry
import com.example.llamacppondevice.toolai.FederatedToolSpec
import kotlinx.coroutines.CompletableDeferred

class GenericOrtFederatedSession(
    private val localTaskId: String,
    private val serverUrl: String,
    private val payloadJson: String,
    private val callback: IEngineCallback,
    private val registry: FederatedToolRegistry,
    private val spec: FederatedToolSpec
) {
    private val httpClient = FedOpsHttpClient(serverUrl)

    suspend fun start() {
        callback.onTrainingStatus(
            localTaskId,
            "FL_SESSION_CREATED toolId=${spec.toolId} fedopsTaskId=${spec.taskId} runtime=${spec.runtime}"
        )
        val address = httpClient.getServerAddress(spec.taskId)
        if (address.isNullOrBlank()) {
            callback.onTrainingComplete(localTaskId, false, "FL server address resolve failed: ${spec.taskId}")
            return
        }
        val host = address.substringBeforeLast(':')
        val port = address.substringAfterLast(':').toIntOrNull()
        if (host.isBlank() || port == null) {
            callback.onTrainingComplete(localTaskId, false, "Invalid FL server address: $address")
            return
        }

        GenericOrtFederatedTrainer(registry, spec, payloadJson).use { trainer ->
            val grpc = FlowerGrpcClient(host, port)
            val done = CompletableDeferred<Unit>()
            var roundResponseSent = false
            var completed = false
            try {
                callback.onTrainingStatus(localTaskId, "FL_GRPC_CONNECTING")
                grpc.connect()
                callback.onTrainingStatus(localTaskId, "FL_GRPC_CONNECTED")
                grpc.join(
                    onServerMessage = { message ->
                        when {
                            message.hasGetPropertiesIns() -> {
                                grpc.send(
                                    ClientMessage.newBuilder().setGetPropertiesRes(
                                        ClientMessage.GetPropertiesRes.newBuilder()
                                            .setStatus(okStatus())
                                            .putProperties("tool_id", Scalar.newBuilder().setString(spec.toolId).build())
                                            .putProperties("task_id", Scalar.newBuilder().setString(spec.taskId).build())
                                            .putProperties("runtime", Scalar.newBuilder().setString(spec.runtime).build())
                                    ).build()
                                )
                            }
                            message.hasGetParametersIns() -> {
                                grpc.send(
                                    ClientMessage.newBuilder().setGetParametersRes(
                                        ClientMessage.GetParametersRes.newBuilder()
                                            .setStatus(okStatus())
                                            .setParameters(OrtFlowerCodec.model(trainer.exportModel()))
                                    ).build()
                                )
                                callback.onTrainingStatus(localTaskId, "FL_GET_PARAMETERS_RES_SENT")
                            }
                            message.hasFitIns() -> {
                                trainer.applyGlobalArtifacts(
                                    OrtFlowerCodec.artifactBundle(message.fitIns.parameters)
                                )
                                val epochs = localEpochs(message.fitIns.configMap)
                                val result = trainer.fit(epochs) { status ->
                                    callback.onTrainingStatus(localTaskId, status)
                                }
                                grpc.send(
                                    ClientMessage.newBuilder().setFitRes(
                                        ClientMessage.FitRes.newBuilder()
                                            .setStatus(okStatus())
                                            .setParameters(OrtFlowerCodec.model(result.modelBytes))
                                            .setNumExamples(result.numExamples.toLong())
                                            .putMetrics("loss", Scalar.newBuilder().setDouble(result.loss).build())
                                    ).build()
                                )
                                callback.onTrainingStatus(
                                    localTaskId,
                                    "FL_FIT_RES_SENT numExamples=${result.numExamples} loss=${result.loss}"
                                )
                                roundResponseSent = true
                            }
                            message.hasEvaluateIns() -> {
                                trainer.applyGlobalArtifacts(
                                    OrtFlowerCodec.artifactBundle(message.evaluateIns.parameters)
                                )
                                val result = trainer.evaluate()
                                grpc.send(
                                    ClientMessage.newBuilder().setEvaluateRes(
                                        ClientMessage.EvaluateRes.newBuilder()
                                            .setStatus(okStatus())
                                            .setLoss(result.loss.toFloat())
                                            .setNumExamples(result.numExamples.toLong())
                                            .putMetrics("mae", Scalar.newBuilder().setDouble(result.mae).build())
                                            .putMetrics("mse", Scalar.newBuilder().setDouble(result.mse).build())
                                            .putMetrics("rmse", Scalar.newBuilder().setDouble(result.rmse).build())
                                    ).build()
                                )
                                callback.onTrainingStatus(
                                    localTaskId,
                                    "LOCAL_EVALUATE_METRICS mae=${result.mae} mse=${result.mse} rmse=${result.rmse}"
                                )
                                roundResponseSent = true
                            }
                        }
                    },
                    onError = { error ->
                        val expectedClose = roundResponseSent &&
                            error.message.orEmpty().contains("UNAVAILABLE", ignoreCase = true)
                        callback.onTrainingComplete(
                            localTaskId,
                            expectedClose,
                            if (expectedClose) "FL server closed after completed rounds"
                            else "FL join failed: ${error.message}"
                        )
                        completed = true
                        if (!done.isCompleted) done.complete(Unit)
                    },
                    onCompleted = {
                        if (!completed) {
                            callback.onTrainingComplete(localTaskId, true, "FL server-driven round flow completed")
                            completed = true
                        }
                        if (!done.isCompleted) done.complete(Unit)
                    }
                )
                callback.onTrainingStatus(localTaskId, "FL_JOIN_OPENED")
                done.await()
            } finally {
                grpc.close()
                callback.onTrainingStatus(localTaskId, if (completed) "FL_FINISHED" else "FL_GRPC_CLOSED")
            }
        }
    }

    private fun okStatus(): Status = Status.newBuilder()
        .setCode(Code.OK)
        .setMessage("ok")
        .build()

    private fun localEpochs(config: Map<String, Scalar>): Int? {
        val value = config["local_epochs"] ?: config["epochs"] ?: return null
        return when {
            value.hasSint64() -> value.sint64.toInt()
            value.hasUint64() -> value.uint64.toInt()
            value.hasDouble() -> value.double.toInt()
            value.hasString() -> value.string.toIntOrNull()
            else -> null
        }?.coerceAtLeast(1)
    }
}
