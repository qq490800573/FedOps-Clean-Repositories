package com.example.healthcollector.aidl

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import com.example.healthcollector.IHealthCollectorDataService
import com.example.healthcollector.database.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

class HealthCollectorDataService : Service() {
    private val db: AppDatabase by lazy { AppDatabase.getInstance(applicationContext) }
    private val repository: PredictionInputRepository by lazy { PredictionInputRepository(db) }

    private val binder = object : IHealthCollectorDataService.Stub() {
        override fun getWeightPredictionInputJson(sequenceLength: Int): String = guardedCall("weight") {
            repository.buildWeightPredictionInputJson(sequenceLength)
        }

        override fun getStepsPredictionInputJson(windowHours: Int): String = guardedCall("steps") {
            repository.buildStepsPredictionInputJson(windowHours)
        }

        override fun getHealthCollectorStatusJson(): String = guardedCall("status") {
            repository.buildStatusJson(SERVICE_ACTION)
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action != SERVICE_ACTION) return null
        return binder
    }

    private fun guardedCall(type: String, block: suspend () -> String): String {
        if (!isCallerAllowed()) {
            return unavailable(type, 0, 0, "Caller is not allowed")
        }
        return runCatching {
            runBlocking(Dispatchers.IO) { block() }
        }.getOrElse { error ->
            unavailable(type, 0, 0, error.message ?: "HealthCollector AIDL call failed")
        }
    }

    private fun isCallerAllowed(): Boolean {
        val packages = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        return packages.any { it in ALLOWED_CALLER_PACKAGES }
    }

    private fun unavailable(type: String, required: Int, count: Int, message: String): String =
        JSONObject()
            .put("type", type)
            .put("available", false)
            .put("required", required)
            .put("count", count)
            .put("message", message)
            .toString()

    companion object {
        const val SERVICE_ACTION = "com.example.healthcollector.IHealthCollectorDataService"
        private val ALLOWED_CALLER_PACKAGES = setOf("com.example.llamacppondevice")
    }
}
