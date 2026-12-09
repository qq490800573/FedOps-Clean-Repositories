package com.example.llamacppondevice.engine

import android.util.Log
import com.example.llamacppondevice.flwr.ClientMessage
import com.example.llamacppondevice.flwr.FlowerServiceGrpc
import com.example.llamacppondevice.flwr.ServerMessage
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.stub.StreamObserver
import java.util.concurrent.TimeUnit

class FlowerGrpcClient(
    private val host: String,
    private val port: Int
) {

    companion object {
        private const val TAG = "FlowerGrpcClient"
    }

    private var channel: ManagedChannel? = null
    private var requestObserver: StreamObserver<ClientMessage>? = null

    fun connect() {
        if (channel != null) return

        channel = ManagedChannelBuilder
            .forAddress(host, port)
            .usePlaintext()
            .maxInboundMessageSize(64 * 1024 * 1024)
            .build()

        Log.i(TAG, "gRPC channel created: $host:$port")
        Log.i(TAG, "gRPC config: plaintext=true, host=$host, port=$port, keepalive=disabled")
    }

    fun join(
        onServerMessage: (ServerMessage) -> Unit,
        onError: (Throwable) -> Unit,
        onCompleted: () -> Unit
    ) {
        val ch = channel ?: throw IllegalStateException("Channel is not connected")

        val stub = FlowerServiceGrpc.newStub(ch)

        requestObserver = stub.join(object : StreamObserver<ServerMessage> {
            override fun onNext(value: ServerMessage) {
                Log.i(TAG, "ServerMessage received")
                onServerMessage(value)
            }

            override fun onError(t: Throwable) {
                Log.e(TAG, "Join stream error", t)
                onError(t)
            }

            override fun onCompleted() {
                Log.i(TAG, "Join stream completed")
                onCompleted()
            }
        })

        Log.i(TAG, "Join stream opened")
        Log.i(TAG, "Using service=FlowerService method=Join path=/flwr.proto.FlowerService/Join")
    }

    fun send(message: ClientMessage) {
        val observer = requestObserver ?: throw IllegalStateException("Join stream is not opened")
        observer.onNext(message)
        Log.i(TAG, "ClientMessage sent")
    }

    fun complete() {
        requestObserver?.onCompleted()
        requestObserver = null
        Log.i(TAG, "Client stream completed")
    }

    fun close() {
        try {
            complete()
        } catch (_: Throwable) {
        }

        channel?.shutdown()
        channel?.awaitTermination(3, TimeUnit.SECONDS)
        channel = null
        Log.i(TAG, "gRPC channel closed")
    }
}
