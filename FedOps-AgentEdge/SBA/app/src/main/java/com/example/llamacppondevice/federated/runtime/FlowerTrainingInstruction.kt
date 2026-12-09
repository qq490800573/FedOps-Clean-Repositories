package com.example.llamacppondevice.federated.runtime

import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Scoped to one server instruction on its original stream. Only fresh remote admission can permit submission. */
internal class FlowerTrainingInstruction(
    private val authorize: suspend () -> Unit,
    private val now: () -> Long = System::nanoTime
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FlowerTrainingInstruction> {
        private const val PROBE_INTERVAL_MS = 5000L
        private const val PROBE_TIMEOUT_MS = 5000L
        private const val MAX_AGE_NS = (PROBE_INTERVAL_MS + PROBE_TIMEOUT_MS) * 1_000_000L
    }

    private val started = now()
    private val lastAdmission = AtomicLong()
    private val admissions = AtomicLong()
    private val admissionNs = AtomicLong()
    private val decision = Mutex()
    @Volatile private var denied = false
    private var batches = 0
    private var ortNs = 0L
    private var sendStatus = "not_submitted"

    private suspend fun admit() {
        val start = now()
        admissions.incrementAndGet()
        try {
            authorize()
            currentCoroutineContext().ensureActive()
        } finally {
            admissionNs.addAndGet(now() - start)
        }
    }

    suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        check(!denied && now() - lastAdmission.get() < MAX_AGE_NS) { "FLOWER_SESSION_AUTHORIZATION_STALE" }
    }

    suspend fun run(computeAndSubmit: suspend () -> Unit) = withContext(this) {
        admit()
        lastAdmission.set(now())
        coroutineScope {
            // Each instruction inherits stream cancellation. This independent watchdog also bounds
            // local computation when a transport partition delays the stream terminal callback.
            val watchdog = launch(Dispatchers.IO) {
                while (isActive) {
                    delay(PROBE_INTERVAL_MS)
                    decision.withLock {
                        checkActive()
                        try {
                            check(withTimeoutOrNull(PROBE_TIMEOUT_MS) { admit(); true } == true) {
                                "FLOWER_SESSION_ADMISSION_TIMEOUT"
                            }
                            checkActive()
                            lastAdmission.set(now())
                        } catch (cancelled: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            denied = true
                            throw IllegalStateException("FLOWER_SESSION_AUTHORIZATION_LOST", cancelled)
                        } catch (error: Exception) {
                            denied = true
                            throw error
                        }
                    }
                }
            }
            try {
                computeAndSubmit()
            } finally {
                watchdog.cancelAndJoin()
            }
        }
    }

    suspend fun submit(send: () -> Unit) = decision.withLock {
        checkActive()
        admit()
        checkActive()
        sendStatus = "sending"
        send()
        sendStatus = "submitted"
    }

    fun <T> ortStep(step: () -> T): T {
        val start = now()
        try {
            return step().also { batches++ }
        } finally {
            ortNs += now() - start
        }
    }

    fun summary() = "batchCount=$batches ortComputeMs=${ortNs / 1_000_000} " +
        "remoteAdmissionCount=${admissions.get()} remoteAdmissionMs=${admissionNs.get() / 1_000_000} " +
        "totalMs=${(now() - started) / 1_000_000} submission=$sendStatus"
}
