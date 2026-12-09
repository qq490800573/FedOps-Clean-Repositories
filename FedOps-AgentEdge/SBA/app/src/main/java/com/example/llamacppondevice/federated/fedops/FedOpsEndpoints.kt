package com.example.llamacppondevice.federated.fedops

/**
 * Runtime environment used by the Android FedOps client.
 *
 * LOCAL:
 *   Android Emulator
 *   -> 10.0.2.2
 *   -> Mac localhost
 *   -> SSH tunnel
 *   -> PC/WSL local FedOps
 *
 * LOCAL_USB:
 *   Physical Android Device
 *   -> 127.0.0.1
 *   -> adb reverse
 *   -> Mac localhost
 *   -> SSH tunnel
 *   -> PC/WSL local FedOps
 *
 * PRODUCTION:
 *   Android Device
 *   -> real CCL FedOps server
 */
enum class FedOpsEnvironment {
    LOCAL,
    LOCAL_USB,
    PRODUCTION
}

data class FedOpsEndpoints(
    val serverManagerBaseUrl: String,
    val flowerHost: String
)

object FedOpsConfig {

    /**
     * Android Emulator
     */
    val LOCAL = FedOpsEndpoints(
        serverManagerBaseUrl = "http://10.0.2.2:28000",
        flowerHost = "10.0.2.2"
    )

    /**
     * Physical Android device connected to Mac through USB.
     *
     * Requires:
     * adb reverse tcp:28000 tcp:28000
     * adb reverse tcp:50051 tcp:50051
     */
    val LOCAL_USB = FedOpsEndpoints(
        serverManagerBaseUrl = "http://127.0.0.1:28000",
        flowerHost = "127.0.0.1"
    )

    val PRODUCTION = FedOpsEndpoints(
        serverManagerBaseUrl = "http://ccl.gachon.ac.kr:40019",
        flowerHost = "ccl.gachon.ac.kr"
    )

    fun endpoints(
        environment: FedOpsEnvironment
    ): FedOpsEndpoints {
        return when (environment) {
            FedOpsEnvironment.LOCAL -> LOCAL
            FedOpsEnvironment.LOCAL_USB -> LOCAL_USB
            FedOpsEnvironment.PRODUCTION -> PRODUCTION
        }
    }
}