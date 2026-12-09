package com.example.healthcollector.agent

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.example.llamacppondevice.agent.IEcgAgentService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Calls an explicitly selected SBA service; never runs model inference in HealthCollector. */
class EcgAgentClient(private val context: Context) {
    suspend fun predict(samples: FloatArray): String {
        require(samples.size == 256 && samples.all(Float::isFinite))
        return withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                var connected = false
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        connected = true
                        try {
                            val service = IEcgAgentService.Stub.asInterface(binder)
                            val status = service.getAgentStatus()
                            val json = org.json.JSONObject(status)
                            require(json.optString("status") == "ready") { "SBA Agent not ready: $status" }
                            val result = service.predict(samples)
                            if (continuation.isActive) continuation.resume(result)
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.cancel(e)
                        } finally {
                            runCatching { context.unbindService(this) }
                        }
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {
                        if (continuation.isActive) continuation.cancel(IllegalStateException("SBA disconnected"))
                    }
                    override fun onNullBinding(name: ComponentName?) {
                        if (continuation.isActive) continuation.cancel(IllegalStateException("SBA returned null binding"))
                    }
                }
                continuation.invokeOnCancellation {
                    // If cancellation happens during bind, release the connection.
                    runCatching { context.unbindService(connection) }
                }
                val intent = Intent().setComponent(ComponentName(
                    "com.example.llamacppondevice",
                    "com.example.llamacppondevice.federated.inference.EcgAgentService"
                ))
                try {
                    val ok = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                    if (!ok && continuation.isActive) continuation.cancel(IllegalStateException("SBA Agent service unavailable"))
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.cancel(e)
                }
            }
        }
    }
}
