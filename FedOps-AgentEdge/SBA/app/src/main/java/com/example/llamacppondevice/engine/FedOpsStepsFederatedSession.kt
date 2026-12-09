package com.example.llamacppondevice.engine

import com.example.llamacppondevice.IEngineCallback
import kotlinx.coroutines.CompletableDeferred

class FedOpsStepsFederatedSession(
    private val localTaskId: String,
    private val fedopsTaskId: String,
    private val serverUrl: String,
    private val payloadJson: String,
    private val callback: IEngineCallback,
    private val stepsTrainingRunner: StepsTrainingRunner,
    private val stepsLocalTrainer: StepsLocalTrainer
) {
    private val httpClient = FedOpsHttpClient(serverUrl)

    suspend fun start() {
        callback.onTrainingStatus(localTaskId, "FL_STEPS_SESSION_CREATED fedopsTaskId=$fedopsTaskId")

        val runResult = stepsTrainingRunner.run(payloadJson)
        if (!runResult.success) {
            callback.onTrainingComplete(localTaskId, false, "Steps FL session aborted: ${runResult.message}")
            return
        }

        callback.onTrainingStatus(
            localTaskId,
            "FL_STEPS_SESSION_READY samples=${runResult.sampleCount} sequences=${runResult.sequenceCount}"
        )
        callback.onTrainingStatus(localTaskId, "FL_RESOLVING_SERVER_ADDRESS")

        val serverAddress = httpClient.getServerAddress(fedopsTaskId)
        if (serverAddress.isNullOrBlank()) {
            callback.onTrainingComplete(localTaskId, false, "FL server address resolve failed for fedopsTaskId=$fedopsTaskId")
            return
        }

        val parts = serverAddress.split(":")
        val host = parts.getOrNull(0).orEmpty()
        val port = parts.getOrNull(1)?.toIntOrNull()
        if (host.isBlank() || port == null) {
            callback.onTrainingComplete(localTaskId, false, "Invalid serverAddress format: $serverAddress")
            return
        }

        val grpcClient = FlowerGrpcClient(host, port)
        var successReported = false

        try {
            callback.onTrainingStatus(localTaskId, "FL_GRPC_CONNECTING")
            grpcClient.connect()
            callback.onTrainingStatus(localTaskId, "FL_GRPC_CONNECTED")

            val adapter = StepsFlowerClientAdapter(stepsLocalTrainer)
            val streamDone = CompletableDeferred<Unit>()
            var roundResponseSent = false
            var completionReported = false

            grpcClient.join(
                onServerMessage = { serverMessage ->
                    when {
                        serverMessage.hasReconnectIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_RECONNECT_INS")
                        }

                        serverMessage.hasGetPropertiesIns() -> {
                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setGetPropertiesRes(
                                    com.example.llamacppondevice.flwr.ClientMessage.GetPropertiesRes.newBuilder()
                                        .setStatus(okStatus())
                                        .build()
                                )
                                .build()
                            grpcClient.send(reply)
                            callback.onTrainingStatus(localTaskId, "FL_GET_PROPERTIES_RES_SENT")
                        }

                        serverMessage.hasGetParametersIns() -> {
                            val params = adapter.getParameters()
                            val protoParams = FlowerParameterCodec.toProto(params)
                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setGetParametersRes(
                                    com.example.llamacppondevice.flwr.ClientMessage.GetParametersRes.newBuilder()
                                        .setStatus(okStatus())
                                        .setParameters(protoParams)
                                        .build()
                                )
                                .build()
                            grpcClient.send(reply)
                            callback.onTrainingStatus(localTaskId, "FL_GET_PARAMETERS_RES_SENT tensors=${params.tensors.size}")
                        }

                        serverMessage.hasFitIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_FIT")
                            val localEpochs = extractLocalEpochs(serverMessage.fitIns.configMap)
                            callback.onTrainingStatus(localTaskId, "FL_FIT_CONFIG local_epochs=${localEpochs ?: "default"}")
                            val serverParameters = runCatching {
                                FlowerParameterCodec.fromProtoSteps(serverMessage.fitIns.parameters)
                            }.getOrElse { t ->
                                callback.onTrainingStatus(localTaskId, "FL_STEPS_FIT_SERVER_PARAMETERS_DECODE_FAILED ${t.message}")
                                null
                            }

                            val fitResult = adapter.fit(
                                payloadJson = payloadJson,
                                serverParameters = serverParameters,
                                localEpochs = localEpochs,
                                onStatus = { status -> callback.onTrainingStatus(localTaskId, status) }
                            )

                            val updated = StepsLinearParameters(fitResult.parameters.tensors)
                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setFitRes(
                                    com.example.llamacppondevice.flwr.ClientMessage.FitRes.newBuilder()
                                        .setStatus(okStatus())
                                        .setParameters(FlowerParameterCodec.toProto(updated))
                                        .setNumExamples(fitResult.numExamples.toLong())
                                        .build()
                                )
                                .build()
                            grpcClient.send(reply)

                            val localEval = stepsLocalTrainer.evaluate(payloadJson)
                            callback.onTrainingStatus(
                                localTaskId,
                                "LOCAL_FIT_EVAL_METRICS mae=${localEval.mae} mse=${localEval.mse} rmse=${localEval.rmse}"
                            )
                            callback.onTrainingStatus(
                                localTaskId,
                                "FL_FIT_RES_SENT numExamples=${fitResult.numExamples} loss=${fitResult.loss} tensors=${fitResult.parameters.tensors.size}"
                            )
                            roundResponseSent = true
                        }

                        serverMessage.hasEvaluateIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_EVALUATE")
                            val serverParameters = runCatching {
                                FlowerParameterCodec.fromProtoSteps(serverMessage.evaluateIns.parameters)
                            }.getOrElse { t ->
                                callback.onTrainingStatus(localTaskId, "FL_STEPS_EVAL_SERVER_PARAMETERS_DECODE_FAILED ${t.message}")
                                null
                            }

                            val eval = adapter.evaluate(payloadJson, serverParameters)
                            val evalResBuilder = com.example.llamacppondevice.flwr.ClientMessage.EvaluateRes.newBuilder()
                                .setStatus(okStatus())
                                .setLoss(eval.loss.toFloat())
                                .setNumExamples(eval.numExamples.toLong())

                            eval.metrics.forEach { (key, value) ->
                                evalResBuilder.putMetrics(
                                    key,
                                    com.example.llamacppondevice.flwr.Scalar.newBuilder()
                                        .setDouble(value)
                                        .build()
                                )
                            }

                            grpcClient.send(
                                com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                    .setEvaluateRes(evalResBuilder.build())
                                    .build()
                            )
                            callback.onTrainingStatus(
                                localTaskId,
                                "LOCAL_EVALUATE_METRICS mae=${eval.metrics["mae"]} mse=${eval.metrics["mse"]} rmse=${eval.metrics["rmse"]}"
                            )
                            callback.onTrainingStatus(localTaskId, "FL_EVALUATE_RES_SENT loss=${eval.loss} numExamples=${eval.numExamples}")
                            roundResponseSent = true
                        }

                        else -> callback.onTrainingStatus(localTaskId, "FL_HANDLE_UNKNOWN_SERVER_MESSAGE")
                    }
                },
                onError = { t ->
                    val errorText = "${t::class.java.simpleName}: ${t.message.orEmpty()}"
                    val serverClosedAfterTraining = roundResponseSent &&
                        (errorText.contains("UNAVAILABLE", ignoreCase = true) ||
                            errorText.contains("Cancelling all calls", ignoreCase = true))
                    if (serverClosedAfterTraining) {
                        callback.onTrainingStatus(localTaskId, "FL_SERVER_CLOSED_AFTER_TRAINING")
                        callback.onTrainingComplete(localTaskId, true, "FL server closed after completed training rounds")
                        successReported = true
                    } else {
                        callback.onTrainingStatus(localTaskId, "FL_JOIN_ERROR ${t.message}")
                        callback.onTrainingComplete(localTaskId, false, "FL join failed: ${t.message}")
                    }
                    completionReported = true
                    if (!streamDone.isCompleted) streamDone.complete(Unit)
                },
                onCompleted = {
                    callback.onTrainingStatus(localTaskId, "FL_JOIN_COMPLETED")
                    if (!completionReported) {
                        callback.onTrainingComplete(localTaskId, true, "FL server-driven round flow completed")
                        completionReported = true
                        successReported = true
                    }
                    if (!streamDone.isCompleted) streamDone.complete(Unit)
                }
            )

            callback.onTrainingStatus(localTaskId, "FL_JOIN_OPENED")
            streamDone.await()
        } catch (t: Throwable) {
            callback.onTrainingComplete(localTaskId, false, "FL session failed: ${t.message}")
        } finally {
            grpcClient.close()
            if (!successReported) {
                callback.onTrainingStatus(localTaskId, "FL_GRPC_CLOSED")
            } else {
                callback.onTrainingStatus(localTaskId, "FL_FINISHED")
            }
        }
    }

    private fun okStatus(): com.example.llamacppondevice.flwr.Status =
        com.example.llamacppondevice.flwr.Status.newBuilder()
            .setCode(com.example.llamacppondevice.flwr.Code.OK)
            .setMessage("ok")
            .build()

    private fun extractLocalEpochs(configMap: Map<String, com.example.llamacppondevice.flwr.Scalar>): Int? {
        val scalar = configMap["local_epochs"] ?: configMap["num_epochs"] ?: return null
        return when {
            scalar.hasSint64() -> scalar.sint64.toInt()
            scalar.hasDouble() -> scalar.double.toInt()
            scalar.hasBool() -> if (scalar.bool) 1 else 0
            scalar.hasString() -> scalar.string.toIntOrNull()
            else -> null
        }?.coerceAtLeast(1)
    }
}
