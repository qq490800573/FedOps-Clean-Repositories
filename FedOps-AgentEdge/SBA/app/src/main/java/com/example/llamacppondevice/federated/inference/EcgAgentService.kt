package com.example.llamacppondevice.federated.inference

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import com.example.llamacppondevice.agent.IEcgAgentService
import org.json.JSONArray
import org.json.JSONObject

/** Exported bound service; only the installed HealthCollector UID may invoke. */
class EcgAgentService : Service() {
    private val mutex = Any()
    private val registry by lazy { EcgAgentRegistry(applicationContext) }
    private var tool: EcgAgentTool? = null
    private var loadedVersion: String? = null

    private fun checkCaller() {
        com.example.llamacppondevice.security.BinderCallerPolicy.requireTrusted(this)
    }

    private fun ensureLoaded(): EcgAgentRegistry.Binding {
        val binding = registry.active() ?: error("Agent not built in SBA; open ECG Agent and press Build")
        if (tool == null || loadedVersion != binding.versionId) {
            tool?.close()
            tool = null
            loadedVersion = null
            val candidate = EcgAgentTool(applicationContext)
            try { candidate.bind(binding.sourceFile, binding.versionId) }
            catch (e: Throwable) { candidate.close(); throw e }
            tool = candidate
            loadedVersion = binding.versionId
        }
        return binding
    }

    private val binder = object : IEcgAgentService.Stub() {
        override fun getAgentStatus(): String {
            checkCaller()
            return synchronized(mutex) {
                try {
                    val binding = ensureLoaded()
                    JSONObject().put("status","ready").put("agentId","ecg-classification-agent")
                        .put("modelVersionId",binding.versionId).put("sourceSha256",binding.sourceSha256).toString()
                } catch (e: Exception) {
                    JSONObject().put("status","not_ready").put("message",e.message ?: "Unknown error").toString()
                }
            }
        }
        override fun predict(ecgSamples: FloatArray?): String {
            checkCaller()
            require(ecgSamples != null && ecgSamples.size == 256 && ecgSamples.all(Float::isFinite)) {
                "Exactly 256 finite ECG samples are required"
            }
            return synchronized(mutex) {
                val binding = ensureLoaded()
                val r = requireNotNull(tool).invoke(ecgSamples)
                JSONObject().put("status","success").put("agentId","ecg-classification-agent")
                    .put("modelVersionId",binding.versionId).put("sourceSha256",binding.sourceSha256)
                    .put("predictedClass",r.className)
                    .put("logits",JSONArray(r.logits.map { it.toDouble() }))
                    .put("probabilities",JSONArray(r.probabilities.map { it.toDouble() }))
                    .put("inferenceMs",r.inferenceMs).toString()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
    override fun onDestroy() {
        synchronized(mutex) { tool?.close(); tool = null; loadedVersion = null }
        super.onDestroy()
    }
}
