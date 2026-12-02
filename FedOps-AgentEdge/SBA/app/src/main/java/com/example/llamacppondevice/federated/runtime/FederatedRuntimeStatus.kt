package com.example.llamacppondevice.federated.runtime

/**
 * High-level lifecycle state of the Android federated runtime.
 *
 * This type is intentionally task-agnostic so ECG, HAR, image and
 * future runtimes can share the same observable state model.
 */
enum class FederatedRuntimePhase {
    IDLE,
    WAITING_FOR_SERVER,
    CONNECTING,
    CONNECTED,
    WAITING_FOR_FIT,
    TRAINING,
    UPLOADING,
    EVALUATING,
    COMPLETED,
    ERROR
}

/**
 * Observable runtime status emitted by FedOpsClientManager.
 *
 * currentRound is the number of FIT_INS messages observed by the current
 * persistent Flower session. totalRounds comes from FIT_INS num_rounds.
 */
data class FederatedRuntimeStatus(
    val phase: FederatedRuntimePhase = FederatedRuntimePhase.IDLE,
    val currentRound: Int? = null,
    val totalRounds: Int? = null,
    val loss: Float? = null,
    val accuracy: Float? = null,
    val numExamples: Int? = null,
    val message: String = "",
    val error: String? = null
)
