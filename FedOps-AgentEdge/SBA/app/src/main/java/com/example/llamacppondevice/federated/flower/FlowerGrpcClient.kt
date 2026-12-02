package com.example.llamacppondevice.federated.flower

import android.util.Log
import com.example.llamacppondevice.flwr.ClientMessage
import com.example.llamacppondevice.flwr.FlowerServiceGrpc
import com.example.llamacppondevice.flwr.ServerMessage
import com.example.llamacppondevice.flwr.Scalar
import io.grpc.ConnectivityState
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.stub.MetadataUtils
import java.util.concurrent.atomic.AtomicBoolean
import io.grpc.stub.StreamObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit


class FlowerGrpcClient(

    private val host: String,

    private val port: Int,

    /** True only for an authenticated, validated TLS Endpoint Discovery receipt. */
    private val tls: Boolean = false,

    private val joinCredential: String? = null

) {

    companion object {

        private const val TAG =
            "FlowerGrpcClient"


        private const val MAX_INBOUND_MESSAGE_SIZE =
            64 * 1024 * 1024


        private const val STATE_POLL_INTERVAL_MS =
            100L
    }


    private var channel: ManagedChannel? = null

    private val credentialUsed = AtomicBoolean(false)

    init {
        if (joinCredential != null) {
            require(tls && port == 443) {
                "Authorized Flower Join requires TLS"
            }
            require(
                Regex("fj1_[A-Za-z0-9_-]{43}")
                    .matches(joinCredential)
            ) {
                "Invalid Flower Join credential"
            }
        }
    }


    private var requestObserver:
            StreamObserver<ClientMessage>? = null


    /**
     * Client-visible endpoint.
     */
    val endpoint: String
        get() = "$host:$port"


    // ============================================================
    // Channel
    // ============================================================

    @Synchronized
    fun connect() {

        val existing =
            channel


        if (
            existing != null &&
            !existing.isShutdown &&
            !existing.isTerminated
        ) {

            Log.d(
                TAG,
                "gRPC channel already exists: $endpoint"
            )

            return
        }


        Log.i(
            TAG,
            "Creating gRPC channel: $endpoint"
        )


        // Never use plaintext for a production TLS endpoint. The platform's
        // default certificate chain and hostname verification remain active.
        val builder = ManagedChannelBuilder
            .forAddress(host, port)
            .maxInboundMessageSize(MAX_INBOUND_MESSAGE_SIZE)
        if (tls) builder.useTransportSecurity() else builder.usePlaintext()
        channel = builder.build()


        Log.i(
            TAG,
            "gRPC channel created: $endpoint"
        )
    }


    /**
     * Transport-only connectivity test.
     *
     * This method:
     *
     * - does NOT open FlowerService.Join
     * - does NOT send ClientMessage
     * - does NOT perform local training
     *
     * It only waits for the ManagedChannel to reach READY.
     *
     * Run from Dispatchers.IO.
     */
    fun awaitReady(
        timeoutMs: Long = 5000L
    ): Boolean {

        val ch =
            channel
                ?: throw IllegalStateException(
                    "Channel is not connected"
                )


        val deadline =
            System.currentTimeMillis() +
                    timeoutMs


        var previousState:
                ConnectivityState? = null


        Log.i(
            TAG,
            "Waiting for gRPC READY: " +
                    "$endpoint, timeout=${timeoutMs}ms"
        )


        while (
            System.currentTimeMillis() <
            deadline
        ) {

            val state =
                ch.getState(
                    true
                )


            // -----------------------------------------------------
            // Log only state changes.
            // -----------------------------------------------------

            if (
                state != previousState
            ) {

                Log.i(
                    TAG,
                    "gRPC state changed: " +
                            "$previousState -> $state " +
                            "($endpoint)"
                )


                previousState =
                    state
            }


            when (state) {

                ConnectivityState.READY -> {

                    Log.i(
                        TAG,
                        "gRPC channel READY: $endpoint"
                    )

                    return true
                }


                ConnectivityState.SHUTDOWN -> {

                    Log.e(
                        TAG,
                        "gRPC channel SHUTDOWN: $endpoint"
                    )

                    return false
                }


                ConnectivityState.TRANSIENT_FAILURE -> {

                    /*
                     * Do not immediately fail.
                     *
                     * gRPC may recover before timeout.
                     */

                    Log.w(
                        TAG,
                        "gRPC channel transient failure: " +
                                endpoint
                    )
                }


                ConnectivityState.CONNECTING -> {

                    // State change is already logged above.
                }


                ConnectivityState.IDLE -> {

                    // getState(true) requests connection.
                }
            }


            try {

                Thread.sleep(
                    STATE_POLL_INTERVAL_MS
                )

            } catch (
                interrupted:
                InterruptedException
            ) {

                Thread.currentThread()
                    .interrupt()


                Log.w(
                    TAG,
                    "gRPC READY wait interrupted: " +
                            endpoint
                )


                return false
            }
        }


        val finalState =
            ch.getState(
                false
            )


        Log.w(
            TAG,
            "gRPC READY timeout: " +
                    "$endpoint, " +
                    "finalState=$finalState"
        )


        return false
    }


    // ============================================================
    // Flower Join stream
    // ============================================================

    /**
     * Open:
     *
     * /flwr.proto.FlowerService/Join
     *
     * This is the low-level bidirectional stream entry used by
     * both the diagnostic Join smoke test and the real FedOps ECG session.
     */
    fun join(

        onServerMessage:
            (ServerMessage) -> Unit,

        onError:
            (Throwable) -> Unit,

        onCompleted:
            () -> Unit

    ) {

        val ch =
            channel
                ?: throw IllegalStateException(
                    "Channel is not connected"
                )


        check(
            requestObserver == null
        ) {
            "Join stream is already opened"
        }


        val baseStub = FlowerServiceGrpc.newStub(ch)

        val stub = if (joinCredential != null) {
            check(credentialUsed.compareAndSet(false, true)) {
                "Flower Join credential already used"
            }

            val metadata = Metadata()

            metadata.put(
                Metadata.Key.of(
                    "authorization",
                    Metadata.ASCII_STRING_MARSHALLER
                ),
                "Bearer $joinCredential"
            )

            baseStub.withInterceptors(
                MetadataUtils.newAttachHeadersInterceptor(metadata)
            )
        } else {
            baseStub
        }


        requestObserver =
            stub.join(

                object :
                    StreamObserver<ServerMessage> {


                    override fun onNext(
                        value: ServerMessage
                    ) {

                        Log.i(
                            TAG,
                            "ServerMessage received: " +
                                    "msgCase=${value.msgCase}, " +
                                    "serializedSize=${value.serializedSize}"
                        )


                        // Phase-3B:
                        // Inspect the server instruction before any
                        // training / response handling is enabled.
                        logServerMessageDetails(
                            value
                        )


                        onServerMessage(
                            value
                        )
                    }


                    override fun onError(
                        t: Throwable
                    ) {

                        Log.e(
                            TAG,
                            "Join stream error",
                            t
                        )


                        requestObserver =
                            null


                        onError(
                            t
                        )
                    }


                    override fun onCompleted() {

                        Log.i(
                            TAG,
                            "Join stream completed"
                        )


                        requestObserver =
                            null


                        onCompleted()
                    }
                }
            )


        Log.i(
            TAG,
            "Join stream opened: " +
                    "/flwr.proto.FlowerService/Join"
        )
    }


    /**
     * Phase-3A protocol smoke test.
     *
     * Open FlowerService.Join and wait only for the first
     * ServerMessage from Flower.
     *
     * No ClientMessage is sent.
     * No model parameters are processed.
     * No local training is started.
     *
     * The temporary Join stream is completed after the first
     * message (or timeout), because this method is only for
     * protocol discovery.
     */
    suspend fun joinAndAwaitFirstServerMessage(
        timeoutMs: Long = 15000L
    ): ServerMessage? {

        val firstMessage =
            CompletableDeferred<ServerMessage?>()


        Log.i(
            TAG,
            "Opening Flower Join smoke test: " +
                    "$endpoint, timeout=${timeoutMs}ms"
        )


        join(

            onServerMessage = { message ->

                if (!firstMessage.isCompleted) {

                    Log.i(
                        TAG,
                        "First Flower ServerMessage: " +
                                "msgCase=${message.msgCase}, " +
                                "serializedSize=${message.serializedSize}"
                    )


                    firstMessage.complete(
                        message
                    )
                }
            },

            onError = { throwable ->

                if (!firstMessage.isCompleted) {

                    Log.e(
                        TAG,
                        "Flower Join smoke test error",
                        throwable
                    )


                    firstMessage.completeExceptionally(
                        throwable
                    )
                }
            },

            onCompleted = {

                if (!firstMessage.isCompleted) {

                    Log.w(
                        TAG,
                        "Flower Join completed before " +
                                "the first ServerMessage"
                    )


                    firstMessage.complete(
                        null
                    )
                }
            }
        )


        val result =
            try {

                withTimeoutOrNull(
                    timeoutMs
                ) {

                    firstMessage.await()
                }

            } finally {

                /*
                 * Phase-3A only probes the first server message.
                 * Do not keep this temporary stream alive.
                 */

                runCatching {
                    complete()
                }
            }


        if (result == null) {

            Log.w(
                TAG,
                "No ServerMessage received within " +
                        "${timeoutMs}ms"
            )

        } else {

            Log.i(
                TAG,
                "Flower Join smoke test succeeded: " +
                        "msgCase=${result.msgCase}, " +
                        "serializedSize=${result.serializedSize}"
            )
        }


        return result
    }



    // ============================================================
    // Phase-3B ServerMessage inspection
    // ============================================================

    /**
     * Inspect the first Flower instruction without performing
     * local training or sending any response.
     *
     * Current goal:
     *
     * FIT_INS
     *   -> tensor_type
     *   -> tensor count
     *   -> tensor byte sizes / file magic
     *   -> config
     *
     * This lets us determine whether the FedOps ECG task uses the
     * same trainable parameter space as the Android ECG runtime.
     */
    private fun logServerMessageDetails(
        message: ServerMessage
    ) {

        when (message.msgCase) {

            ServerMessage.MsgCase.FIT_INS -> {

                val fitIns =
                    message.fitIns

                val parameters =
                    fitIns.parameters


                Log.i(
                    TAG,
                    "========== FIT_INS INSPECTION =========="
                )


                Log.i(
                    TAG,
                    "tensor_type=${parameters.tensorType}"
                )


                Log.i(
                    TAG,
                    "tensor_count=${parameters.tensorsCount}"
                )


                parameters.tensorsList
                    .forEachIndexed { index, tensor ->

                        val bytes =
                            tensor.toByteArray()


                        val preview =
                            bytes
                                .take(16)
                                .joinToString(" ") { byte ->

                                    "%02X".format(
                                        byte.toInt() and 0xFF
                                    )
                                }


                        Log.i(
                            TAG,
                            "tensor[$index]: " +
                                    "bytes=${bytes.size}, " +
                                    "magic=$preview"
                        )
                    }


                Log.i(
                    TAG,
                    "config_count=${fitIns.configCount}"
                )


                fitIns.configMap
                    .forEach { (key, scalar) ->

                        Log.i(
                            TAG,
                            "config[$key]=" +
                                    scalarToDebugString(
                                        scalar
                                    )
                        )
                    }


                Log.i(
                    TAG,
                    "========================================"
                )
            }


            ServerMessage.MsgCase.GET_PARAMETERS_INS -> {

                Log.i(
                    TAG,
                    "GET_PARAMETERS_INS received"
                )
            }


            ServerMessage.MsgCase.GET_PROPERTIES_INS -> {

                Log.i(
                    TAG,
                    "GET_PROPERTIES_INS received"
                )
            }


            ServerMessage.MsgCase.EVALUATE_INS -> {

                Log.i(
                    TAG,
                    "EVALUATE_INS received"
                )
            }


            ServerMessage.MsgCase.RECONNECT_INS -> {

                Log.i(
                    TAG,
                    "RECONNECT_INS received: " +
                            "seconds=${message.reconnectIns.seconds}"
                )
            }


            ServerMessage.MsgCase.MSG_NOT_SET -> {

                Log.w(
                    TAG,
                    "ServerMessage msgCase is MSG_NOT_SET"
                )
            }


            else -> {

                Log.i(
                    TAG,
                    "Unhandled ServerMessage type: " +
                            message.msgCase
                )
            }
        }
    }


    /**
     * Render Flower Scalar values in a compact form suitable for Logcat.
     *
     * Large byte fields are not dumped; only their size is logged.
     */
    private fun scalarToDebugString(
        scalar: Scalar
    ): String {

        return when (
            scalar.scalarCase
        ) {

            Scalar.ScalarCase.DOUBLE -> {

                "DOUBLE(${scalar.double})"
            }


            Scalar.ScalarCase.UINT64 -> {

                "UINT64(${scalar.uint64})"
            }


            Scalar.ScalarCase.SINT64 -> {

                "SINT64(${scalar.sint64})"
            }


            Scalar.ScalarCase.BOOL -> {

                "BOOL(${scalar.bool})"
            }


            Scalar.ScalarCase.STRING -> {

                "STRING(${scalar.string})"
            }


            Scalar.ScalarCase.BYTES -> {

                val data =
                    scalar.bytes
                        .toByteArray()


                "BYTES(size=${data.size})"
            }


            Scalar.ScalarCase.SCALAR_NOT_SET -> {

                "NOT_SET"
            }


            else -> {

                scalar.scalarCase.toString()
            }
        }
    }


    /**
     * True while the client-side request stream is available for responses.
     */
    fun isJoinOpen(): Boolean =
        requestObserver != null


    // ============================================================
    // Send Flower message
    // ============================================================

    fun send(
        message: ClientMessage
    ) {

        val observer =
            requestObserver
                ?: throw IllegalStateException(
                    "Join stream is not opened"
                )


        observer.onNext(
            message
        )


        Log.d(
            TAG,
            "ClientMessage sent"
        )
    }


    // ============================================================
    // Complete Join stream
    // ============================================================

    fun complete() {

        val observer =
            requestObserver
                ?: return


        runCatching {

            observer.onCompleted()

        }.onFailure {

            Log.w(
                TAG,
                "Failed to complete Join stream",
                it
            )
        }


        requestObserver =
            null


        Log.i(
            TAG,
            "Client stream completed"
        )
    }


    // ============================================================
    // Close
    // ============================================================

    fun close() {

        runCatching {

            complete()
        }


        val ch =
            channel


        if (ch != null) {

            Log.i(
                TAG,
                "Closing gRPC channel: $endpoint"
            )


            ch.shutdown()


            val terminated =
                runCatching {

                    ch.awaitTermination(
                        3,
                        TimeUnit.SECONDS
                    )

                }.getOrDefault(
                    false
                )


            if (!terminated) {

                Log.w(
                    TAG,
                    "gRPC graceful shutdown timeout; " +
                            "forcing shutdown: $endpoint"
                )


                ch.shutdownNow()
            }
        }


        channel = null


        Log.i(
            TAG,
            "gRPC channel closed: $endpoint"
        )
    }
}
