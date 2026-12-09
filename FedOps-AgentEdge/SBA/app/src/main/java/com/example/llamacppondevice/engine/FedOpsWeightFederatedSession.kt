package com.example.llamacppondevice.engine

import com.example.llamacppondevice.IEngineCallback
import kotlinx.coroutines.CompletableDeferred

class FedOpsWeightFederatedSession(
    private val localTaskId: String,
    private val fedopsTaskId: String,
    private val serverUrl: String,
    private val payloadJson: String,
    private val callback: IEngineCallback,
    private val weightTrainingRunner: WeightTrainingRunner,
    private val weightLocalTrainer: WeightLocalTrainer
) {

    private val httpClient = FedOpsHttpClient(serverUrl)

    suspend fun start() {
        callback.onTrainingStatus(
            localTaskId,
            "FL_SESSION_CREATED fedopsTaskId=$fedopsTaskId"
        )

        val runResult = weightTrainingRunner.run(payloadJson)
        if (!runResult.success) {
            callback.onTrainingComplete(
                localTaskId,
                false,
                "FL session aborted before round start: ${runResult.message}"
            )
            return
        }

        callback.onTrainingStatus(
            localTaskId,
            "FL_SESSION_READY samples=${runResult.sampleCount} sequences=${runResult.sequenceCount}"
        )

        callback.onTrainingStatus(localTaskId, "FL_RESOLVING_SERVER_ADDRESS")

        val serverAddress = httpClient.getServerAddress(fedopsTaskId)

        if (serverAddress.isNullOrBlank()) {
            callback.onTrainingComplete(
                localTaskId,
                false,
                "FL server address resolve failed for fedopsTaskId=$fedopsTaskId"
            )
            return
        }

        callback.onTrainingStatus(
            localTaskId,
            "FL_SERVER_ADDRESS_RESOLVED $serverAddress"
        )

        val parts = serverAddress.split(":")
        if (parts.size != 2) {
            callback.onTrainingComplete(
                localTaskId,
                false,
                "Invalid serverAddress format: $serverAddress"
            )
            return
        }

        val host = parts[0]
        val port = parts[1].toIntOrNull()
        if (port == null) {
            callback.onTrainingComplete(
                localTaskId,
                false,
                "Invalid serverAddress port: $serverAddress"
            )
            return
        }

        val grpcClient = FlowerGrpcClient(host, port)
        var successReported = false

        try {
            callback.onTrainingStatus(localTaskId, "FL_GRPC_CONNECTING")

            grpcClient.connect()

            callback.onTrainingStatus(localTaskId, "FL_GRPC_CONNECTED")

            val adapter = FlowerClientAdapter(weightLocalTrainer)
            val streamDone = CompletableDeferred<Unit>()
            var roundResponseSent = false
            var completionReported = false

            callback.onTrainingStatus(localTaskId, "FL_CLIENT_INITIALIZED")

            grpcClient.join(
                onServerMessage = { serverMessage ->
                    when {
                        serverMessage.hasReconnectIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_RECONNECT_INS")
                        }

                        serverMessage.hasGetPropertiesIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_GET_PROPERTIES")

                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setGetPropertiesRes(
                                    com.example.llamacppondevice.flwr.ClientMessage.GetPropertiesRes.newBuilder()
                                        .setStatus(
                                            com.example.llamacppondevice.flwr.Status.newBuilder()
                                                .setCode(com.example.llamacppondevice.flwr.Code.OK)
                                                .setMessage("ok")
                                                .build()
                                        )
                                        .build()
                                )
                                .build()

                            grpcClient.send(reply)

                            callback.onTrainingStatus(localTaskId, "FL_GET_PROPERTIES_RES_SENT")
                        }

                        serverMessage.hasGetParametersIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_GET_PARAMETERS")

                            val params = adapter.getParameters()
                            val protoParams = FlowerParameterCodec.toProto(
                                WeightLstmParameters(params.tensors)
                            )

                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setGetParametersRes(
                                    com.example.llamacppondevice.flwr.ClientMessage.GetParametersRes.newBuilder()
                                        .setStatus(
                                            com.example.llamacppondevice.flwr.Status.newBuilder()
                                                .setCode(com.example.llamacppondevice.flwr.Code.OK)
                                                .setMessage("ok")
                                                .build()
                                        )
                                        .setParameters(protoParams)
                                        .build()
                                )
                                .build()

                            grpcClient.send(reply)

                            callback.onTrainingStatus(
                                localTaskId,
                                "FL_GET_PARAMETERS_RES_SENT tensors=${params.tensors.size}"
                            )
                        }

                        serverMessage.hasFitIns() -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_FIT")
                            val localEpochs = extractLocalEpochs(serverMessage.fitIns.configMap)
                            callback.onTrainingStatus(localTaskId, "FL_FIT_CONFIG local_epochs=${localEpochs ?: "default"}")

                            val serverParameters = runCatching {
                                val decoded = FlowerParameterCodec.fromProto(serverMessage.fitIns.parameters)
                                FlowerParameters(decoded.tensors)
                            }.getOrElse { t ->
                                callback.onTrainingStatus(
                                    localTaskId,
                                    "FL_FIT_SERVER_PARAMETERS_DECODE_FAILED ${t.message}"
                                )
                                null
                            }
                            serverParameters?.tensors?.forEachIndexed { index, tensor ->
                                callback.onTrainingStatus(
                                    localTaskId,
                                    "FL_SERVER_PARAMS_DECODED[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}"
                                )
                            }

                            val fitResult = adapter.fit(
                                payloadJson = payloadJson,
                                serverParameters = serverParameters,
                                localEpochs = localEpochs,
                                onStatus = { status ->
                                    callback.onTrainingStatus(localTaskId, status)
                                }
                            )
                            fitResult.parameters.tensors.forEachIndexed { index, tensor ->
                                callback.onTrainingStatus(
                                    localTaskId,
                                    "FL_FIT_RESULT_PARAMS[$index] name=${tensor.name} shape=${tensor.shape.contentToString()} valueCount=${tensor.values.size}"
                                )
                            }

                            val localUpdateJson = buildLocalUpdateJson(fitResult)

                            callback.onTrainingStatus(
                                localTaskId,
                                "FL_FIT_RESULT_SERIALIZED size=${localUpdateJson.length}"
                            )

                            val protoParams = FlowerParameterCodec.toProto(
                                WeightLstmParameters(fitResult.parameters.tensors)
                            )

                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setFitRes(
                                    com.example.llamacppondevice.flwr.ClientMessage.FitRes.newBuilder()
                                        .setStatus(
                                            com.example.llamacppondevice.flwr.Status.newBuilder()
                                                .setCode(com.example.llamacppondevice.flwr.Code.OK)
                                                .setMessage("ok")
                                                .build()
                                        )
                                        .setParameters(protoParams)
                                        .setNumExamples(fitResult.numExamples.toLong())
                                        .build()
                                )
                                .build()

                            grpcClient.send(reply)

                            val localEval = weightLocalTrainer.evaluateLstm(payloadJson)

                            callback.onTrainingStatus(
                                localTaskId,
                                "LOCAL_FIT_EVAL_METRICS " +
                                        "mae=${localEval.mae} " +
                                        "mse=${localEval.mse} " +
                                        "rmse=${localEval.rmse}"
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
                                val decoded = FlowerParameterCodec.fromProto(serverMessage.evaluateIns.parameters)
                                FlowerParameters(decoded.tensors)
                            }.getOrElse { t ->
                                callback.onTrainingStatus(
                                    localTaskId,
                                    "FL_EVAL_SERVER_PARAMETERS_DECODE_FAILED ${t.message}"
                                )
                                null
                            }

                            val eval = adapter.evaluate(
                                payloadJson = payloadJson,
                                serverParameters = serverParameters
                            )

                            val evalResBuilder = com.example.llamacppondevice.flwr.ClientMessage.EvaluateRes.newBuilder()
                                .setStatus(
                                    com.example.llamacppondevice.flwr.Status.newBuilder()
                                        .setCode(com.example.llamacppondevice.flwr.Code.OK)
                                        .setMessage("ok")
                                        .build()
                                )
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

                            val reply = com.example.llamacppondevice.flwr.ClientMessage.newBuilder()
                                .setEvaluateRes(evalResBuilder.build())
                                .build()

                            grpcClient.send(reply)

                            callback.onTrainingStatus(
                                localTaskId,
                                "LOCAL_EVALUATE_METRICS " +
                                        "mae=${eval.metrics["mae"]} " +
                                        "mse=${eval.metrics["mse"]} " +
                                        "rmse=${eval.metrics["rmse"]}"
                            )

                            callback.onTrainingStatus(
                                localTaskId,
                                "FL_EVALUATE_RES_SENT loss=${eval.loss} numExamples=${eval.numExamples}"
                            )
                            roundResponseSent = true
                        }

                        else -> {
                            callback.onTrainingStatus(localTaskId, "FL_HANDLE_UNKNOWN_SERVER_MESSAGE")
                        }
                    }
                },
                onError = { t ->
                    val errorText = "${t::class.java.simpleName}: ${t.message.orEmpty()}"
                    val serverClosedAfterTraining = roundResponseSent &&
                            (errorText.contains("UNAVAILABLE", ignoreCase = true) ||
                                    errorText.contains("Cancelling all calls", ignoreCase = true))
                    if (serverClosedAfterTraining) {
                        callback.onTrainingStatus(
                            localTaskId,
                            "FL_SERVER_CLOSED_AFTER_TRAINING"
                        )
                        callback.onTrainingComplete(
                            localTaskId,
                            true,
                            "FL server closed after completed training rounds"
                        )
                        completionReported = true
                        successReported = true
                    } else {
                        callback.onTrainingStatus(
                            localTaskId,
                            "FL_JOIN_ERROR ${t.message}"
                        )
                        callback.onTrainingComplete(
                            localTaskId,
                            false,
                            "FL join failed: ${t.message}"
                        )
                        completionReported = true
                    }
                    if (!streamDone.isCompleted) {
                        streamDone.complete(Unit)
                    }
                },
                onCompleted = {
                    callback.onTrainingStatus(
                        localTaskId,
                        "FL_JOIN_COMPLETED"
                    )
                    if (!completionReported) {
                        callback.onTrainingComplete(
                            localTaskId,
                            true,
                            "FL server-driven round flow completed"
                        )
                        completionReported = true
                        successReported = true
                    }
                    if (!streamDone.isCompleted) {
                        streamDone.complete(Unit)
                    }
                }
            )

            callback.onTrainingStatus(localTaskId, "FL_JOIN_OPENED")

            streamDone.await()

        } catch (t: Throwable) {
            callback.onTrainingComplete(
                localTaskId,
                false,
                "FL session failed: ${t.message}"
            )
        } finally {
            callback.onTrainingStatus(localTaskId, "FL_GRPC_CLOSING")
            grpcClient.close()
            callback.onTrainingStatus(
                localTaskId,
                if (successReported) "FL_FINISHED" else "FL_GRPC_CLOSED"
            )
        }
    }

    private fun buildLocalUpdateJson(fitResult: FlowerFitResult): String {
        val tr = fitResult.trainingResult

        return org.json.JSONObject()
            .put("localTaskId", localTaskId)
            .put("fedopsTaskId", fedopsTaskId)
            .put("numExamples", fitResult.numExamples)
            .put("sampleCount", tr.sampleCount)
            .put("sequenceCount", tr.sequenceCount)
            .put("featureCount", tr.featureCount)
            .put("epochs", tr.epochs)
            .put("finalLoss", fitResult.loss)
            .put("tensorCount", fitResult.parameters.tensors.size)
            .toString()
    }

    private fun extractLocalEpochs(
        config: Map<String, com.example.llamacppondevice.flwr.Scalar>
    ): Int? {
        val scalar = config["local_epochs"] ?: config["epochs"] ?: return null
        return when {
            scalar.hasSint64() -> scalar.sint64.toInt()
            scalar.hasUint64() -> scalar.uint64.toInt()
            scalar.hasDouble() -> scalar.double.toInt()
            scalar.hasString() -> scalar.string.toIntOrNull()
            else -> null
        }?.coerceIn(1, 50)
    }
}
