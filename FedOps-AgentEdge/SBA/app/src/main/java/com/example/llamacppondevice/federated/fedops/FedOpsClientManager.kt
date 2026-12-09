package com.example.llamacppondevice.federated.fedops

import android.util.Log
import com.example.llamacppondevice.federated.runtime.FlowerTrainingInstruction

import com.example.llamacppondevice.federated.flower.FlowerGrpcClient
import com.example.llamacppondevice.federated.flower.FlowerParameterCodec
import com.example.llamacppondevice.federated.flower.FlowerParameters

import com.example.llamacppondevice.federated.runtime.EvaluateExecutionResult
import com.example.llamacppondevice.federated.runtime.FederatedRuntimePhase
import com.example.llamacppondevice.federated.runtime.FederatedRuntimeStatus
import com.example.llamacppondevice.federated.runtime.FederatedTrainingRuntime
import com.example.llamacppondevice.federated.runtime.FitConfig
import com.example.llamacppondevice.federated.runtime.FitExecutionResult

import com.example.llamacppondevice.flwr.ClientMessage
import com.example.llamacppondevice.flwr.Code
import com.example.llamacppondevice.flwr.Scalar
import com.example.llamacppondevice.flwr.ServerMessage
import com.example.llamacppondevice.flwr.Status

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/**
 * Android FedOps client lifecycle manager.
 *
 * Generic Cross-task flow:
 *
 * FedOps register / heartbeat
 *      ↓
 * wait for existing FL runtime
 *      ↓
 * resolve Flower endpoint
 *      ↓
 * Flower gRPC READY
 *      ↓
 * keep FlowerService.Join open
 *      ↓
 * FIT_INS
 *      ↓
 * FlowerParameterCodec
 *      ↓
 * FederatedTrainingRuntime
 *      ↓
 * local training
 *      ↓
 * FIT_RES
 *      ↓
 * EVALUATE_INS
 *      ↓
 * FederatedTrainingRuntime.evaluate()
 *      ↓
 * EVALUATE_RES
 *      ↓
 * next round
 *
 *
 * Important:
 *
 * FedOpsClientManager no longer knows whether the current
 * task is ECG, MNIST, Fitbit, etc.
 *
 * Task-specific behavior is provided by:
 *
 * FederatedTrainingRuntime
 */
class FedOpsClientManager(

    private val fedopsTaskId: String,

    private val httpClient: FedOpsHttpClient,

    /**
     * Task-specific training runtime.
     *
     * Examples:
     *
     * EcgTrainingRuntime
     * MnistTrainingRuntime
     * FitbitTrainingRuntime
     */
    private val trainingRuntime:
    FederatedTrainingRuntime,

    private val deviceMac: String =
        DEFAULT_DEVICE_MAC,

    private val deviceHostname: String =
        DEFAULT_DEVICE_HOSTNAME,

    private val pollIntervalMs: Long =
        DEFAULT_POLL_INTERVAL_MS,

    /**
     * Local development Flower endpoint override.
     *
     * Physical Android device:
     *
     * Android
     *   127.0.0.1:50051
     *      ↓ adb reverse
     * Mac
     *      ↓ SSH forwarding
     * PC / WSL
     *      ↓ kubectl port-forward
     * Flower
     *
     * Production normally leaves these null.
     */
    private val flowerHostOverride: String? =
        null,

    private val flowerPortOverride: Int? =
        null,

    /**
     * false:
     * only perform Flower Join / first-message smoke test.
     *
     * true:
     * run the persistent FIT / EVALUATE session.
     */
    private val enableFederatedSession: Boolean =
        true,

    private val grpcReadyTimeoutMs: Long =
        DEFAULT_GRPC_READY_TIMEOUT_MS,

    private val joinFirstMessageTimeoutMs: Long =
        DEFAULT_JOIN_FIRST_MESSAGE_TIMEOUT_MS,

    /**
     * Task-agnostic runtime status callback used by the ViewModel/UI.
     *
     * A callback failure must never break the FL session.
     */
    private val flowerTlsSockets: ((String) -> javax.net.ssl.SSLSocketFactory?)? = null,

    private val requestJoinCredential: (suspend (String) -> String)? = null,

    private val onRuntimeStatusChanged:
        (FederatedRuntimeStatus) -> Unit = {}

) {


    companion object {

        private const val TAG =
            "FedOpsClientManager"

        private const val DEFAULT_DEVICE_MAC =
            "android-client"

        private const val DEFAULT_DEVICE_HOSTNAME =
            "android-device"

        private const val DEFAULT_POLL_INTERVAL_MS =
            5000L

        private const val DEFAULT_GRPC_READY_TIMEOUT_MS =
            5000L

        private const val DEFAULT_JOIN_FIRST_MESSAGE_TIMEOUT_MS =
            15000L
    }


    // ============================================================
    // Flower Endpoint
    // ============================================================

    private data class FlowerEndpoint(
        val host: String,
        val port: Int,
        val tls: Boolean = false
    ) {

        override fun toString(): String =
            "$host:$port"
    }


    // ============================================================
    // Coroutine Scope
    // ============================================================

    private val scope =
        CoroutineScope(
            SupervisorJob() +
                    Dispatchers.IO
        )


    private var managerJob:
            Job? =
        null


    // ============================================================
    // Runtime State
    // ============================================================

    @Volatile
    private var isRunning =
        false


    @Volatile
    private var isTraining =
        false


    @Volatile
    private var clientOnline =
        true


    @Volatile
    private var clientTraining =
        false


    @Volatile
    private var hasStartedOnce =
        false


    /**
     * Latest valid parameter state.
     *
     * Used for GET_PARAMETERS_INS.
     */
    @Volatile
    private var latestParameters:
            FlowerParameters? =
        null


    /**
     * Number of FIT_INS messages observed by the current persistent session.
     * Used only for UI observability; it does not affect FL behavior.
     */
    @Volatile
    private var observedFitRound =
        0


    @Volatile
    private var runtimeTotalRounds: Int? =
        null


    @Volatile
    private var runtimeLoss: Float? =
        null


    @Volatile
    private var runtimeAccuracy: Float? =
        null


    @Volatile
    private var runtimeNumExamples: Int? =
        null


    private var lastPublishedRuntimeStatus:
            FederatedRuntimeStatus? =
        null


    /**
     * Publish one runtime snapshot without changing the existing FL control flow.
     */
    private fun updateRuntimeStatus(
        phase: FederatedRuntimePhase,
        currentRound: Int? =
            observedFitRound.takeIf { it > 0 },
        totalRounds: Int? =
            runtimeTotalRounds,
        loss: Float? =
            runtimeLoss,
        accuracy: Float? =
            runtimeAccuracy,
        numExamples: Int? =
            runtimeNumExamples,
        message: String = "",
        error: String? = null
    ) {

        runtimeTotalRounds =
            totalRounds

        runtimeLoss =
            loss

        runtimeAccuracy =
            accuracy

        runtimeNumExamples =
            numExamples


        val status =
            FederatedRuntimeStatus(
                phase =
                    phase,

                currentRound =
                    currentRound,

                totalRounds =
                    totalRounds,

                loss =
                    loss,

                accuracy =
                    accuracy,

                numExamples =
                    numExamples,

                message =
                    message,

                error =
                    error
            )


        if (
            status ==
            lastPublishedRuntimeStatus
        ) {
            return
        }


        lastPublishedRuntimeStatus =
            status


        Log.i(
            TAG,
            "Runtime status: " +
                    "phase=${status.phase}, " +
                    "round=${status.currentRound}, " +
                    "totalRounds=${status.totalRounds}, " +
                    "loss=${status.loss}, " +
                    "accuracy=${status.accuracy}, " +
                    "numExamples=${status.numExamples}, " +
                    "message=${status.message}, " +
                    "error=${status.error}"
        )


        runCatching {
            onRuntimeStatusChanged(
                status
            )
        }.onFailure {
                callbackError ->

            Log.w(
                TAG,
                "Runtime status callback failed",
                callbackError
            )
        }
    }


    // ============================================================
    // Public Lifecycle
    // ============================================================

    fun start() {

        if (
            managerJob?.isActive ==
            true
        ) {

            Log.d(
                TAG,
                "Manager already running"
            )

            return
        }


        isRunning =
            true

        clientOnline =
            true

        observedFitRound =
            0

        runtimeTotalRounds =
            null

        runtimeLoss =
            null

        runtimeAccuracy =
            null

        runtimeNumExamples =
            null

        lastPublishedRuntimeStatus =
            null


        updateRuntimeStatus(
            phase =
                FederatedRuntimePhase.WAITING_FOR_SERVER,

            currentRound =
                null,

            totalRounds =
                null,

            loss =
                null,

            accuracy =
                null,

            numExamples =
                null,

            message =
                "Waiting for FedOps FL server"
        )


        Log.i(
            TAG,
            "Starting FedOps manager: " +
                    "taskId=$fedopsTaskId, " +
                    "device=$deviceMac, " +
                    "sessionEnabled=$enableFederatedSession"
        )


        managerJob =
            scope.launch {

                runManagerLoop()
            }
    }


    fun stop() {

        Log.i(
            TAG,
            "Stopping FedOps manager"
        )


        isRunning =
            false

        clientOnline =
            false


        managerJob
            ?.cancel()


        managerJob =
            null


        updateRuntimeStatus(
            phase =
                FederatedRuntimePhase.IDLE,

            message =
                "Federated runtime stopped"
        )
    }


    fun close() {

        Log.i(
            TAG,
            "Closing FedOps manager"
        )


        stop()


        scope.cancel()
    }


    /**
     * Allow a completed/failed FL session to be triggered again.
     */
    fun resetSessionTrigger() {

        hasStartedOnce =
            false

        latestParameters =
            null

        observedFitRound =
            0

        runtimeTotalRounds =
            null

        runtimeLoss =
            null

        runtimeAccuracy =
            null

        runtimeNumExamples =
            null

        lastPublishedRuntimeStatus =
            null


        Log.i(
            TAG,
            "Federated session trigger reset"
        )
    }


    fun isRunning(): Boolean =
        isRunning


    fun isTraining(): Boolean =
        isTraining


    // ============================================================
    // FedOps Manager Loop
    // ============================================================

    private suspend fun runManagerLoop() {

        Log.i(
            TAG,
            "Manager loop started " +
                    "(taskId=$fedopsTaskId)"
        )


        while (
            isRunning &&
            scope.isActive
        ) {

            try {

                // ------------------------------------------------
                // 1. Register / heartbeat
                // ------------------------------------------------

                
                    


                // ------------------------------------------------
                // 2. Query FedOps runtime state
                // ------------------------------------------------

                val runtimeStatus =
                    httpClient.joinRuntime(
                        taskId =
                            fedopsTaskId,

                        deviceMac =
                            deviceMac
                    )


                val ready =
                    runtimeStatus?.ready ==
                            true


                Log.i(
                    TAG,
                    "Authenticated runtime: " +
                            "FL_ready=$ready, " +
                            "serverFlower=${runtimeStatus?.flowerAddress}, " +
                            "isTraining=$isTraining, " +
                            "clientOnline=$clientOnline, " +
                            "clientTraining=$clientTraining"
                )


                if (
                    !ready &&
                    !isTraining &&
                    !hasStartedOnce
                ) {

                    updateRuntimeStatus(
                        phase =
                            FederatedRuntimePhase.WAITING_FOR_SERVER,

                        message =
                            (runtimeStatus?.flowerEndpointStatus ?: "Waiting for FedOps FL server")
                    )
                }


                // ------------------------------------------------
                // 3. FL runtime is ready
                // ------------------------------------------------

                if (
                    ready &&
                    !isTraining &&
                    !hasStartedOnce
                ) {

                    val endpoint =
                        resolveFlowerEndpoint(
                            runtimeStatus
                                ?.flowerAddress
                        )


                    if (
                        endpoint ==
                        null
                    ) {

                        Log.w(
                            TAG,
                            "FL server is ready, " +
                                    "but no usable Flower endpoint was found"
                        )


                        updateRuntimeStatus(
                            phase =
                                FederatedRuntimePhase.WAITING_FOR_SERVER,

                            message =
                                "FL server ready, but Flower endpoint is unavailable"
                        )

                    } else {

                        Log.i(
                            TAG,
                            "Resolved Flower endpoint: $endpoint"
                        )


                        updateRuntimeStatus(
                            phase =
                                FederatedRuntimePhase.CONNECTING,

                            message =
                                "Connecting to Flower: $endpoint"
                        )


                        // ----------------------------------------
                        // 4. Transport smoke test
                        // ----------------------------------------

                        val transportReady =
                            runFlowerTransportSmokeTest(
                                endpoint
                            )


                        if (
                            !transportReady
                        ) {

                            Log.w(
                                TAG,
                                "Flower gRPC transport NOT READY: " +
                                        endpoint
                            )


                            updateRuntimeStatus(
                                phase =
                                    FederatedRuntimePhase.CONNECTING,

                                message =
                                    "Flower not ready; retrying: $endpoint"
                            )

                        } else {

                            Log.i(
                                TAG,
                                "Flower gRPC transport READY: " +
                                        endpoint
                            )


                            updateRuntimeStatus(
                                phase =
                                    FederatedRuntimePhase.CONNECTED,

                                message =
                                    "Flower connected: $endpoint"
                            )


                            // ------------------------------------
                            // 5. Real FL session
                            // ------------------------------------

                            if (
                                enableFederatedSession
                            ) {

                                hasStartedOnce =
                                    true


                                try {

                                    runFlowerFederatedSession(
                                        endpoint
                                    )

                                } catch (
                                    t:
                                    Throwable
                                ) {

                                    /*
                                     * Allow retry after failure.
                                     */
                                    hasStartedOnce =
                                        false

                                    throw t
                                }

                            } else {

                                // --------------------------------
                                // Smoke-test only
                                // --------------------------------

                                val firstServerMessage =
                                    runFlowerJoinSmokeTest(
                                        endpoint
                                    )


                                if (
                                    firstServerMessage !=
                                    null
                                ) {

                                    inspectFirstMessage(
                                        firstServerMessage
                                    )


                                    hasStartedOnce =
                                        true
                                }
                            }
                        }
                    }
                }

            } catch (
                t:
                Throwable
            ) {

                if (t is com.example.llamacppondevice.federated.device.FlowerJoinWindowClosed) {
                    isRunning = false
                    clientOnline = false
                    updateRuntimeStatus(phase = FederatedRuntimePhase.ERROR,
                        message = "Server ready · Join window closed", error = "FLOWER_JOIN_DISABLED")
                    return
                }

                Log.e(
                    TAG,
                    "Manager loop error",
                    t
                )


                // A reconnect starts a new Flower stream without metrics from the failed one.
                observedFitRound = 0
                runtimeTotalRounds = null
                runtimeLoss = null
                runtimeAccuracy = null
                runtimeNumExamples = null
                updateRuntimeStatus(
                    phase =
                        FederatedRuntimePhase.ERROR,

                    message =
                        "Federated runtime error",

                    error =
                        t.message
                            ?: t::class.java.simpleName
                )
            }


            delay(
                pollIntervalMs
            )
        }


        Log.i(
            TAG,
            "Manager loop stopped"
        )
    }


    // ============================================================
    // Persistent Flower Session
    // ============================================================

    /**
     * Keep one Flower Join stream alive for the whole FL campaign.
     */
    private suspend fun runFlowerFederatedSession(
        endpoint: FlowerEndpoint
    ) {
        // Source-bound installations cannot fall back to an unauthenticated endpoint.
        check(requestJoinCredential == null || endpoint.tls) { "FLOWER_JOIN_TLS_REQUIRED" }
        val credential = if (endpoint.tls) {
            check(endpoint.port == 443) { "FLOWER_JOIN_TLS_REQUIRED" }
            checkNotNull(requestJoinCredential) { "FLOWER_JOIN_GRANT_PROVIDER_REQUIRED" }(endpoint.host)
        } else null

        val client =
            FlowerGrpcClient(
                host =
                    endpoint.host,

                port =
                    endpoint.port,
                tls =
                    endpoint.tls,
                joinCredential = credential,
                tlsSocketFactory = if (endpoint.tls) flowerTlsSockets?.invoke(endpoint.host) else null
            )


        val diagnosticSession = java.util.UUID.randomUUID().toString()
        Log.w(TAG, "FLOWER_FIT_TRACE session=$diagnosticSession stage=JOIN_OPEN elapsedMs=${android.os.SystemClock.elapsedRealtime()}")

        val sessionDone =
            CompletableDeferred<Unit>()
        val sessionContext = currentCoroutineContext()
        val sessionWork = SupervisorJob(sessionContext[Job])
        val messageScope = CoroutineScope(sessionContext + sessionWork)

        // Flower server messages share the same training state and must be processed
        // one at a time (a FIT cannot race a subsequent EVALUATE_INS).
        val messageMutex = kotlinx.coroutines.sync.Mutex()


        observedFitRound =
            0

        runtimeTotalRounds =
            null


        isTraining =
            true

        clientTraining =
            true


        // --------------------------------------------------------
        // Report training=true to FedOps
        // --------------------------------------------------------

        


        try {

            // ----------------------------------------------------
            // 1. Connect Flower transport
            // ----------------------------------------------------

            client.connect()


            val ready =
                client.awaitReady(
                    timeoutMs =
                        grpcReadyTimeoutMs
                )


            check(
                ready
            ) {
                "Flower session transport did not reach READY: $endpoint"
            }


            Log.i(
                TAG,
                "Opening persistent Flower session: $endpoint"
            )


            updateRuntimeStatus(
                phase =
                    FederatedRuntimePhase.WAITING_FOR_FIT,

                currentRound =
                    null,

                totalRounds =
                    null,

                message =
                    "Waiting for FIT_INS"
            )


            // ----------------------------------------------------
            // 2. Open FlowerService.Join
            // ----------------------------------------------------

            client.join(

                onServerMessage = {
                        message ->

                    messageScope.launch {
                        messageMutex.lock()
                        try {

                            val dispatch: suspend () -> Unit = {
                                handleServerMessage(client, message, sessionDone, diagnosticSession)
                            }
                            if (message.msgCase == ServerMessage.MsgCase.FIT_INS ||
                                message.msgCase == ServerMessage.MsgCase.EVALUATE_INS) {
                                val work = FlowerTrainingInstruction(trainingRuntime::authorizeExecution)
                                try {
                                    work.run(dispatch)
                                } finally {
                                    Log.i(TAG, "FLOWER_WORK session=$diagnosticSession type=${message.msgCase} ${work.summary()}")
                                }
                            } else dispatch()

                        } catch (
                            t:
                            Throwable
                        ) {

                            Log.e(
                                TAG,
                                "Flower message handling failed: " +
                                        "msgCase=${message.msgCase}",
                                t
                            )


                            if (
                                !sessionDone.isCompleted
                            ) {

                                sessionDone
                                    .completeExceptionally(
                                        t
                                    )
                            }


                            /*
                             * Ask Flower client stream to finish.
                             */
                            client.complete()
                        } finally {
                            messageMutex.unlock()
                        }
                    }
                },


                onError = {
                        throwable ->
                    sessionWork.cancel()

                    Log.e(
                        TAG,
                        "Persistent Flower session error",
                        throwable
                    )


                    if (
                        !sessionDone.isCompleted
                    ) {

                        sessionDone
                            .completeExceptionally(
                                throwable
                            )
                    }
                },


                onCompleted = {
                    sessionWork.cancel()

                    Log.i(
                        TAG,
                        "Persistent Flower session completed by Server"
                    )


                    if (
                        !sessionDone.isCompleted
                    ) {

                        sessionDone.complete(
                            Unit
                        )
                    }
                }
            )


            // ----------------------------------------------------
            // 3. Wait until campaign finishes
            // ----------------------------------------------------

            sessionDone.await()


            Log.i(
                TAG,
                "Federated Flower session finished"
            )


            updateRuntimeStatus(
                phase =
                    FederatedRuntimePhase.COMPLETED,

                message =
                    "Federated session completed"
            )

        } finally {

            // ----------------------------------------------------
            // Close Flower client
            // ----------------------------------------------------

            runCatching {

                client.close()
            }
            withContext(NonCancellable) { sessionWork.cancelAndJoin() }


            isTraining =
                false

            clientTraining =
                false


            // ----------------------------------------------------
            // Report training=false
            // ----------------------------------------------------

            runCatching {

                
            }
        }
    }


    // ============================================================
    // Flower ServerMessage Dispatcher
    // ============================================================

    private suspend fun handleServerMessage(
        client: FlowerGrpcClient,
        message: ServerMessage,
        sessionDone: CompletableDeferred<Unit>,
        diagnosticSession: String
    ) {

        when (
            message.msgCase
        ) {

            // ====================================================
            // FIT_INS
            // ====================================================

            ServerMessage.MsgCase.FIT_INS -> {
                val fitProtocol = httpClient.currentProtocol()
                val attempt = java.util.UUID.randomUUID().toString()
                var stage = "AUTHORIZATION"
                fun trace(value: String) {
                    stage = value
                    Log.w(TAG, "FLOWER_FIT_TRACE session=$diagnosticSession attempt=$attempt stage=$stage elapsedMs=${android.os.SystemClock.elapsedRealtime()}")
                }
                trace(stage)
                try {

                val work = checkNotNull(currentCoroutineContext()[FlowerTrainingInstruction])
                work.checkActive()
                val fitIns =
                    message.fitIns


                Log.i(
                    TAG,
                    "FIT_INS received: " +
                            "tensorType=${fitIns.parameters.tensorType}, " +
                            "tensorCount=${fitIns.parameters.tensorsCount}"
                )


                // ------------------------------------------------
                // Transport-level tensor inspection
                // ------------------------------------------------

                FlowerParameterCodec
                    .inspectProto(
                        fitIns.parameters
                    )
                    .forEach {
                            tensor ->

                        Log.i(
                            TAG,
                            "FIT_INS tensor[${tensor.index}] " +
                                    "shape=${tensor.shape.contentToString()}, " +
                                    "values=${tensor.valueCount}, " +
                                    "bytes=${tensor.byteCount}"
                        )
                    }


                // ------------------------------------------------
                // Decode using task runtime's Parameter Contract
                // ------------------------------------------------

                trace("PARAMETER_DECODE")
                val globalParameters =
                    FlowerParameterCodec.fromProto(
                        parameters =
                            fitIns.parameters,

                        layout =
                            trainingRuntime.parameterLayout
                    )


                // ------------------------------------------------
                // Runtime-specific parameter validation
                // ------------------------------------------------

                trace("PARAMETER_CONTRACT")
                fitProtocol?.validate(fitIns.configMap,globalParameters,trainingRuntime.parameterLayout,true)
                trainingRuntime.validate(
                    globalParameters
                )


                latestParameters =
                    globalParameters


                // ------------------------------------------------
                // Parse Server FIT configuration
                // ------------------------------------------------

                val fitConfig =
                    parseFitConfig(
                        fitIns.configMap
                    )


                Log.i(
                    TAG,
                    "FIT_INS contract PASSED: " +
                            "tensors=${globalParameters.tensors.size}, " +
                            "epochs=${fitConfig.localEpochs}, " +
                            "batchSize=${fitConfig.batchSize}, " +
                            "numRounds=${fitConfig.numRounds}, " +
                            "learningRate=${fitConfig.learningRate}"
                )


                observedFitRound +=
                    1

                runtimeTotalRounds =
                    fitConfig.numRounds


                updateRuntimeStatus(
                    phase =
                        FederatedRuntimePhase.TRAINING,

                    currentRound =
                        observedFitRound,

                    totalRounds =
                        fitConfig.numRounds,

                    message =
                        "FIT_INS received; local training started"
                )


                // ------------------------------------------------
                // Generic local runtime
                // ------------------------------------------------

                trace("NATIVE_FIT")
                val result =
                    trainingRuntime.fit(
                        parameters =
                            globalParameters,

                        config =
                            fitConfig
                    )


                // ------------------------------------------------
                // Validate parameters returned by local runtime
                // ------------------------------------------------

                trace("RESULT_CONTRACT")
                currentCoroutineContext().ensureActive()
                trainingRuntime.validate(
                    result.parameters
                )




                updateRuntimeStatus(
                    phase =
                        FederatedRuntimePhase.UPLOADING,

                    currentRound =
                        observedFitRound,

                    totalRounds =
                        fitConfig.numRounds,

                    loss =
                        result.loss,

                    accuracy =
                        result.accuracy,

                    numExamples =
                        result.numExamples,

                    message =
                        "Local training completed; uploading FIT_RES"
                )


                // ------------------------------------------------
                // Build FIT_RES
                // ------------------------------------------------

                trace("RESULT_ENCODE")
                val response =
                    buildFitResponse(
                        result, fitProtocol
                    )


                trace("RESULT_SEND")
                work.submit { client.send(response) }
                latestParameters = result.parameters
                trace("RESULT_SUBMITTED")
                // Only advance the local Run round after FIT_RES was submitted.
                // A send exception leaves the round failed, never falsely completed.
                fitProtocol?.completedFit()

                Log.i(
                    TAG,
                    "FIT_RES sent: " +
                            "numExamples=${result.numExamples}, " +
                            "tensorCount=${result.parameters.tensors.size}, " +
                            "loss=${result.loss}, " +
                            "accuracy=${result.accuracy}, " +
                            "message=${result.message}"
                )


                updateRuntimeStatus(
                    phase =
                        FederatedRuntimePhase.WAITING_FOR_FIT,

                    currentRound =
                        observedFitRound,

                    totalRounds =
                        fitConfig.numRounds,

                    loss =
                        result.loss,

                    accuracy =
                        result.accuracy,

                    numExamples =
                        result.numExamples,

                    message =
                        "FIT_RES sent; waiting for next server instruction"
                )
                } catch (error: Throwable) {
                    Log.w(TAG, "FLOWER_FIT_FAILURE session=$diagnosticSession attempt=$attempt stage=$stage type=${error.javaClass.simpleName} grpc=${io.grpc.Status.fromThrowable(error).code} elapsedMs=${android.os.SystemClock.elapsedRealtime()}")
                    fitProtocol?.failedFit()
                    throw error
                }
            }


            // ====================================================
            // EVALUATE_INS
            // ====================================================

            ServerMessage.MsgCase.EVALUATE_INS -> {
                val evaluateProtocol = httpClient.currentProtocol()
                val work = checkNotNull(currentCoroutineContext()[FlowerTrainingInstruction])
                work.checkActive()
                val evaluateIns =
                    message.evaluateIns


                Log.i(
                    TAG,
                    "EVALUATE_INS received: " +
                            "tensorCount=${evaluateIns.parameters.tensorsCount}"
                )


                // ------------------------------------------------
                // Decode using runtime Parameter Contract
                // ------------------------------------------------

                val parameters =
                    FlowerParameterCodec.fromProto(
                        parameters =
                            evaluateIns.parameters,

                        layout =
                            trainingRuntime.parameterLayout
                    )


                evaluateProtocol?.validate(evaluateIns.configMap,parameters,trainingRuntime.parameterLayout,false)
                trainingRuntime.validate(
                    parameters
                )


                latestParameters =
                    parameters


                updateRuntimeStatus(
                    phase =
                        FederatedRuntimePhase.EVALUATING,

                    message =
                        "EVALUATE_INS received; evaluating local model"
                )


                // ------------------------------------------------
                // Generic local evaluation
                // ------------------------------------------------

                val result =
                    trainingRuntime.evaluateFederated(
                        parameters
                    )


                // ------------------------------------------------
                // Build EVALUATE_RES
                // ------------------------------------------------

                val response = buildEvaluateResponse(result, evaluateProtocol)
                work.submit { client.send(response) }


                Log.i(
                    TAG,
                    "EVALUATE_RES sent: " +
                            "numExamples=${result.numExamples}, " +
                            "loss=${result.loss}, " +
                            "accuracy=${result.accuracy}, " +
                            "message=${result.message}"
                )


                updateRuntimeStatus(
                    phase =
                        FederatedRuntimePhase.WAITING_FOR_FIT,

                    loss =
                        result.loss,

                    accuracy =
                        result.accuracy,

                    numExamples =
                        result.numExamples,

                    message =
                        "Evaluation completed; waiting for next FIT_INS"
                )
            }


            // ====================================================
            // GET_PARAMETERS_INS
            // ====================================================

            ServerMessage.MsgCase.GET_PARAMETERS_INS -> {

                val parameters =
                    latestParameters


                client.send(
                    buildGetParametersResponse(
                        parameters
                    )
                )


                Log.i(
                    TAG,
                    "GET_PARAMETERS_RES sent: " +
                            if (
                                parameters !=
                                null
                            ) {

                                "tensorCount=${parameters.tensors.size}"

                            } else {

                                "not implemented / no local model yet"
                            }
                )
            }


            // ====================================================
            // GET_PROPERTIES_INS
            // ====================================================

            ServerMessage.MsgCase.GET_PROPERTIES_INS -> {
                if(httpClient.currentProtocol()!=null) trainingRuntime.authorizeMainExecution() else trainingRuntime.authorizeExecution()

                client.send(
                    buildGetPropertiesResponse(message.getPropertiesIns.configMap)
                )


                Log.i(
                    TAG,
                    "GET_PROPERTIES_RES sent: not implemented"
                )
            }


            // ====================================================
            // RECONNECT_INS
            // ====================================================

            ServerMessage.MsgCase.RECONNECT_INS -> {

                Log.i(
                    TAG,
                    "RECONNECT_INS received: " +
                            "seconds=${message.reconnectIns.seconds}; " +
                            "closing current federated session"
                )


                client.complete()


                if (
                    !sessionDone.isCompleted
                ) {

                    sessionDone.complete(
                        Unit
                    )
                }
            }


            // ====================================================
            // MSG_NOT_SET
            // ====================================================

            ServerMessage.MsgCase.MSG_NOT_SET -> {

                Log.w(
                    TAG,
                    "ServerMessage msgCase is MSG_NOT_SET"
                )
            }


            // ====================================================
            // Unknown / future message
            // ====================================================

            else -> {

                Log.w(
                    TAG,
                    "Unhandled ServerMessage: ${message.msgCase}"
                )
            }
        }
    }


    // ============================================================
    // FIT_RES
    // ============================================================

    private fun buildFitResponse(
        result: FitExecutionResult,
        protocol: MainRunProtocol?
    ): ClientMessage {
        require(result.numExamples > 0 && result.loss.isFinite() && result.loss >= 0) {
            "RUNTIME_RESULT_INVALID: finite loss and measured positive sample count required"
        }


        val fitRes =
            ClientMessage.FitRes
                .newBuilder()

                .setStatus(
                    okStatus()
                )

                .setParameters(
                    FlowerParameterCodec.toProto(
                        result.parameters
                    )
                )

                .setNumExamples(
                    result.numExamples
                        .toLong()
                )

                /*
                 * Generic task metrics.
                 *
                 * "loss" is the task runtime's final local loss.
                 *
                 * "final_loss" is retained temporarily for
                 * compatibility with the previous ECG result.
                 */
                .putMetrics(
                    "loss",
                    doubleScalar(
                        result.loss
                    )
                )

                .putMetrics(
                    "final_loss",
                    doubleScalar(
                        result.loss
                    )
                )

                .putAllMetrics(com.example.llamacppondevice.federated.runtime.measuredRuntimeMetrics(
                    result.accuracy, result.primaryMetric, result.additionalMetrics
                ).mapValues { (_, value) -> Scalar.newBuilder().setDouble(value).build() })

                .putAllMetrics(protocol?.response(result.parameters,trainingRuntime.parameterLayout) ?: emptyMap())
                .build()


        return ClientMessage
            .newBuilder()
            .setFitRes(
                fitRes
            )
            .build()
    }


    // ============================================================
    // EVALUATE_RES
    // ============================================================

    private fun buildEvaluateResponse(
        result: EvaluateExecutionResult,
        protocol: MainRunProtocol?
    ): ClientMessage {
        require(result.numExamples > 0 && result.loss.isFinite() && result.loss >= 0) {
            "RUNTIME_RESULT_INVALID: finite loss and measured positive sample count required"
        }


        val evaluateRes =
            ClientMessage.EvaluateRes
                .newBuilder()

                .setStatus(
                    okStatus()
                )

                .setLoss(
                    result.loss
                )

                .setNumExamples(
                    result.numExamples
                        .toLong()
                )

                .putAllMetrics(com.example.llamacppondevice.federated.runtime.measuredRuntimeMetrics(
                    result.accuracy, result.primaryMetric, result.additionalMetrics
                ).mapValues { (_, value) -> Scalar.newBuilder().setDouble(value).build() })

                .putAllMetrics(protocol?.response(null,trainingRuntime.parameterLayout) ?: emptyMap())
                .build()


        return ClientMessage
            .newBuilder()
            .setEvaluateRes(
                evaluateRes
            )
            .build()
    }


    // ============================================================
    // GET_PARAMETERS_RES
    // ============================================================

    private fun buildGetParametersResponse(
        parameters: FlowerParameters?
    ): ClientMessage {

        val responseBuilder =
            ClientMessage.GetParametersRes
                .newBuilder()


        if (
            parameters ==
            null
        ) {

            responseBuilder
                .setStatus(
                    flowerStatus(
                        code =
                            Code.GET_PARAMETERS_NOT_IMPLEMENTED,

                        message =
                            "No Android model state is available yet"
                    )
                )

        } else {

            responseBuilder
                .setStatus(
                    okStatus()
                )
                .setParameters(
                    FlowerParameterCodec.toProto(
                        parameters
                    )
                )
        }


        return ClientMessage
            .newBuilder()
            .setGetParametersRes(
                responseBuilder.build()
            )
            .build()
    }


    // ============================================================
    // GET_PROPERTIES_RES
    // ============================================================

    private fun buildGetPropertiesResponse(config: Map<String,Scalar>): ClientMessage {
        httpClient.currentProtocol()?.let { protocol ->
            return ClientMessage.newBuilder().setGetPropertiesRes(ClientMessage.GetPropertiesRes.newBuilder()
                .setStatus(okStatus()).putAllProperties(protocol.admission(config)).build()).build()
        }

        val response =
            ClientMessage.GetPropertiesRes
                .newBuilder()

                .setStatus(
                    flowerStatus(
                        code =
                            Code.GET_PROPERTIES_NOT_IMPLEMENTED,

                        message =
                            "Android generic federated client " +
                                    "does not expose properties"
                    )
                )

                .build()


        return ClientMessage
            .newBuilder()
            .setGetPropertiesRes(
                response
            )
            .build()
    }


    // ============================================================
    // Flower Status
    // ============================================================

    private fun okStatus(): Status {

        return flowerStatus(
            code =
                Code.OK,

            message =
                "OK"
        )
    }


    private fun flowerStatus(
        code: Code,
        message: String
    ): Status {

        return Status
            .newBuilder()

            .setCode(
                code
            )

            .setMessage(
                message
            )

            .build()
    }


    // ============================================================
    // Scalar Helpers
    // ============================================================

    private fun doubleScalar(
        value: Float
    ): Scalar {

        return Scalar
            .newBuilder()

            .setDouble(
                value
                    .toDouble()
            )

            .build()
    }


    // ============================================================
    // FIT_INS Configuration
    // ============================================================

    /**
     * Parse the existing FedOps FIT_INS configuration.
     *
     * Current Server sends:
     *
     * local_epochs
     * batch_size
     * num_rounds
     *
     * learning_rate is not currently provided,
     * therefore FitConfig's default 0.001f is used.
     */
    private fun parseFitConfig(config: Map<String,Scalar>): FitConfig =
        parseRuntimeFitConfig(config,trainingRuntime.defaultFitConfig)

    private fun scalarToInt(
        scalar: Scalar?,
        defaultValue: Int
    ): Int {

        if (
            scalar ==
            null
        ) {

            return defaultValue
        }


        return when (
            scalar.scalarCase
        ) {

            Scalar.ScalarCase.UINT64 ->

                scalar.uint64
                    .toInt()


            Scalar.ScalarCase.SINT64 ->

                scalar.sint64
                    .toInt()


            Scalar.ScalarCase.DOUBLE ->

                scalar.double
                    .toInt()


            Scalar.ScalarCase.STRING ->

                scalar.string
                    .toIntOrNull()
                    ?: defaultValue


            else ->

                defaultValue
        }
    }


    // ============================================================
    // Smoke-test Message Inspection
    // ============================================================

    private fun inspectFirstMessage(
        message: ServerMessage
    ) {

        Log.i(
            TAG,
            "Flower Join smoke test PASSED: " +
                    "msgCase=${message.msgCase}, " +
                    "serializedSize=${message.serializedSize}"
        )


        if (
            message.msgCase ==
            ServerMessage.MsgCase.FIT_INS
        ) {

            val fitIns =
                message.fitIns


            FlowerParameterCodec
                .inspectProto(
                    fitIns.parameters
                )
                .forEach {
                        tensor ->

                    Log.i(
                        TAG,
                        "FIT_INS tensor[${tensor.index}] " +
                                "shape=${tensor.shape.contentToString()}, " +
                                "values=${tensor.valueCount}, " +
                                "bytes=${tensor.byteCount}"
                    )
                }
        }
    }


    // ============================================================
    // Flower Endpoint Resolution
    // ============================================================

    /**
     * Priority:
     *
     * 1. Explicit local development override
     * 2. FedOps Server-provided Flower address
     */
    private fun resolveFlowerEndpoint(
        serverFlowerAddress: String?
    ): FlowerEndpoint? {


        // --------------------------------------------------------
        // 1. Local development override
        // --------------------------------------------------------

        if (
            flowerHostOverride !=
            null ||
            flowerPortOverride !=
            null
        ) {

            if (
                flowerHostOverride ==
                null ||
                flowerPortOverride ==
                null
            ) {

                Log.e(
                    TAG,
                    "Invalid Flower override: " +
                            "both host and port are required"
                )


                return null
            }


            Log.i(
                TAG,
                "Using local Flower endpoint override: " +
                        "$flowerHostOverride:$flowerPortOverride"
            )


            return FlowerEndpoint(
                host =
                    flowerHostOverride,

                port =
                    flowerPortOverride
            )
        }


        // --------------------------------------------------------
        // 2. FedOps Server-provided endpoint
        // --------------------------------------------------------

        val address =
            serverFlowerAddress
                ?.trim()
                ?.takeIf {
                    it.isNotEmpty()
                }
                ?: return null

        if (address.startsWith("grpcs://")) {
            val uri = runCatching { java.net.URI(address) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            if (uri.scheme != "grpcs" || uri.port != 443 || uri.rawUserInfo != null ||
                uri.rawQuery != null || uri.rawFragment != null ||
                uri.rawPath.orEmpty().isNotEmpty() ||
                !(host.matches(Regex("rt-[a-f0-9]{12}-[a-f0-9]{12}\\..+")) ||
                    httpClient.permitsFixedFlowerEndpoint(host))) {
                Log.e(TAG, "FLOWER_TLS_ENDPOINT_INVALID")
                return null
            }
            return FlowerEndpoint(host, 443, tls = true)
        }

        val separatorIndex =
            address.lastIndexOf(
                ':'
            )


        if (
            separatorIndex <=
            0 ||
            separatorIndex >=
            address.length -
            1
        ) {

            Log.e(
                TAG,
                "Invalid Flower address: $address"
            )


            return null
        }


        val host =
            address
                .substring(
                    0,
                    separatorIndex
                )
                .removePrefix(
                    "["
                )
                .removeSuffix(
                    "]"
                )


        val port =
            address
                .substring(
                    separatorIndex +
                            1
                )
                .toIntOrNull()


        if (
            host.isBlank() ||
            port ==
            null ||
            port !in
            1..65535
        ) {

            Log.e(
                TAG,
                "Invalid Flower address: $address"
            )


            return null
        }


        return FlowerEndpoint(
            host =
                host,

            port =
                port
        )
    }


    // ============================================================
    // Flower Transport Smoke Test
    // ============================================================

    private fun runFlowerTransportSmokeTest(
        endpoint: FlowerEndpoint
    ): Boolean {

        Log.i(
            TAG,
            "Starting Flower gRPC smoke test: $endpoint"
        )


        val client =
            FlowerGrpcClient(
                host =
                    endpoint.host,

                port =
                    endpoint.port,
                tls =
                    endpoint.tls,
                tlsSocketFactory = if (endpoint.tls) flowerTlsSockets?.invoke(endpoint.host) else null
            )


        return try {

            client.connect()


            val ready =
                client.awaitReady(
                    timeoutMs =
                        grpcReadyTimeoutMs
                )


            if (
                ready
            ) {

                Log.i(
                    TAG,
                    "Flower gRPC smoke test succeeded: $endpoint"
                )

            } else {

                Log.w(
                    TAG,
                    "Flower gRPC smoke test timed out: $endpoint"
                )
            }


            ready

        } catch (
            t:
            Throwable
        ) {

            Log.e(
                TAG,
                "Flower gRPC smoke test failed: $endpoint",
                t
            )


            false

        } finally {

            client.close()
        }
    }


    // ============================================================
    // Flower Join Smoke Test
    // ============================================================

    private suspend fun runFlowerJoinSmokeTest(
        endpoint: FlowerEndpoint
    ): ServerMessage? {
        check(!endpoint.tls && requestJoinCredential == null) { "FLOWER_AUTHORIZED_SMOKE_JOIN_DISABLED" }

        val client =
            FlowerGrpcClient(
                host =
                    endpoint.host,

                port =
                    endpoint.port,
                tls =
                    endpoint.tls
            )


        return try {

            client.connect()


            val ready =
                client.awaitReady(
                    timeoutMs =
                        grpcReadyTimeoutMs
                )


            if (
                !ready
            ) {

                null

            } else {

                client
                    .joinAndAwaitFirstServerMessage(
                        timeoutMs =
                            joinFirstMessageTimeoutMs
                    )
            }

        } finally {

            client.close()
        }
    }
}
/** FIT_INS overrides source defaults only when the server actually supplies a value. */
internal fun parseRuntimeFitConfig(config:Map<String,Scalar>,defaults:FitConfig):FitConfig {
    fun number(key:String,fallback:Double):Double {
        val s=config[key] ?: return fallback
        val n=when(s.scalarCase) {
            Scalar.ScalarCase.UINT64 -> s.uint64.toDouble()
            Scalar.ScalarCase.SINT64 -> s.sint64.toDouble()
            Scalar.ScalarCase.DOUBLE -> s.double
            Scalar.ScalarCase.STRING -> s.string.toDoubleOrNull() ?: error("FIT_CONFIG_INVALID: $key")
            else -> error("FIT_CONFIG_INVALID: $key")
        }
        require(n.isFinite() && n>0) { "FIT_CONFIG_INVALID: $key" };return n
    }
    fun integer(key:String,fallback:Int):Int {val n=number(key,fallback.toDouble());require(n<=Int.MAX_VALUE && n==n.toInt().toDouble()){ "FIT_CONFIG_INVALID: $key" };return n.toInt()}
    return FitConfig(integer("local_epochs",defaults.localEpochs),integer("batch_size",defaults.batchSize),
        number("learning_rate",defaults.learningRate.toDouble()).toFloat(),
        if(config.containsKey("num_rounds"))integer("num_rounds",1) else defaults.numRounds)
}
