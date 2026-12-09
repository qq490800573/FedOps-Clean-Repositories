package com.example.llamacppondevice.engine

import com.example.llamacppondevice.flwr.ClientMessage
import com.example.llamacppondevice.flwr.Reason

object ProtoSmokeTest {

    fun parseServerAddress(serverAddress: String): Pair<String, Int> {
        val parts = serverAddress.split(":")
        require(parts.size == 2) { "Invalid serverAddress: $serverAddress" }
        return parts[0] to parts[1].toInt()
    }

    fun buildDisconnectAckMessage(): ClientMessage {
        return ClientMessage.newBuilder()
            .setDisconnectRes(
                ClientMessage.DisconnectRes.newBuilder()
                    .setReason(Reason.ACK)
                    .build()
            )
            .build()
    }
}