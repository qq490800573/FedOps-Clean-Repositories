package com.example.llamacppondevice.federated.flower

import android.util.Log
import com.example.llamacppondevice.flwr.ClientMessage
import com.example.llamacppondevice.flwr.FlowerServiceGrpc
import com.example.llamacppondevice.flwr.ServerMessage
import io.grpc.ConnectivityState
import io.grpc.ManagedChannel
import io.grpc.okhttp.OkHttpChannelBuilder
import javax.net.ssl.SSLSocketFactory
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

    private val joinCredential: String? = null,

    private val tlsSocketFactory: SSLSocketFactory? = null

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
        val builder = OkHttpChannelBuilder
            .forAddress(host, port)
            .maxInboundMessageSize(MAX_INBOUND_MESSAGE_SIZE)
        if (tls) {
            builder.useTransportSecurity()
            tlsSocketFactory?.let { builder.sslSocketFactory(it) }
        } else builder.usePlaintext()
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

                        Log.w(TAG, "FLOWER_WIRE_RECEIVED type=${value.msgCase} bytes=${value.serializedSize}")
                        onServerMessage(
                            value
                        )
                    }


                    override fun onError(
                        t: Throwable
                    ) {

                        Log.w(TAG, "FLOWER_WIRE_TERMINAL grpc=${io.grpc.Status.fromThrowable(t).code}")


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

    /** Submit a message on the current Join stream. */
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
