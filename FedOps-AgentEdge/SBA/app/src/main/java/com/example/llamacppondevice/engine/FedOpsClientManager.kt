package com.example.llamacppondevice.engine

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class FedOpsClientManager(
    private val fedopsTaskId: String,
    private val serverBaseUrl: String = DEFAULT_SERVER_BASE,
    private val sessionStarter: suspend () -> Unit
) {

    companion object {
        private const val TAG = "FedOpsClientManager"
        private const val DEFAULT_SERVER_BASE = "http://ccl.gachon.ac.kr:40019"
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 10000
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var isRunning = false

    @Volatile
    private var isTraining = false

    @Volatile
    private var clientOnline = true

    @Volatile
    private var clientTraining = false

    @Volatile
    private var hasStartedOnce = false

    private val deviceMac = "android-client"
    private val deviceHostname = "android-engine"

    fun start() {
        if (isRunning) return
        isRunning = true

        scope.launch {
            Log.i(TAG, "Manager loop started (taskId=$fedopsTaskId)")

            while (isRunning) {
                try {
                    registerClient()

                    val ready = checkServerReady()

                    Log.i(
                        TAG,
                        "FL_ready=$ready, isTraining=$isTraining, clientOnline=$clientOnline, clientTraining=$clientTraining"
                    )

                    if (ready && !isTraining && !hasStartedOnce) {
                        Log.i(TAG, "Triggering federated session start")
                        hasStartedOnce = true
                        isTraining = true
                        clientTraining = true

                        try {
                            sessionStarter()
                            Log.i(TAG, "Federated session finished")
                        } finally {
                            isTraining = false
                            clientTraining = false
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Manager loop error", t)
                }

                delay(5000)
            }
        }
    }

    fun stop() {
        isRunning = false
        scope.cancel()
    }

    private suspend fun checkServerReady(): Boolean = withContext(Dispatchers.IO) {
        val url = "${serverBaseUrl.trimEnd('/')}/FLSe/info/$fedopsTaskId/android-client"
        val responseText = httpGet(url) ?: return@withContext false

        return@withContext try {
            val root = JSONObject(responseText)
            val serverStatus = root.optJSONObject("Server_Status") ?: return@withContext false
            val flReady = serverStatus.optBoolean("FLSeReady", false)
            val glModelV = serverStatus.optInt("GL_Model_V", -1)
            Log.i(TAG, "FLSe/info parsed: FLSeReady=$flReady, GL_Model_V=$glModelV, raw=$responseText")
            flReady
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse FLSe/info response: $responseText", t)
            false
        }
    }

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }

        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }

            if (code !in 200..299) {
                Log.e(TAG, "HTTP GET failed: url=$url, code=$code, response=$responseText")
                null
            } else {
                responseText ?: ""
            }
        } catch (t: Throwable) {
            Log.e(TAG, "HTTP GET exception: url=$url", t)
            null
        } finally {
            conn.disconnect()
        }
    }
    private fun registerClient() {
        val url = "${serverBaseUrl.trimEnd('/')}/FLSe/RegisterFLTask"

        val body = JSONObject()
            .put("FL_task_ID", fedopsTaskId)
            .put("Device_mac", deviceMac)
            .put("Device_hostname", deviceHostname)
            .put("Device_online", clientOnline)
            .put("Device_training", clientTraining)
            .toString()

        val response = httpPutJson(url, body)
        if (response == null) {
            Log.w(TAG, "RegisterFLTask failed")
        } else {
            Log.i(TAG, "RegisterFLTask success: $response")
        }
    }
    private fun httpPutJson(url: String, jsonBody: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }

        return try {
            conn.outputStream.use { output ->
                output.write(jsonBody.toByteArray(Charsets.UTF_8))
                output.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }

            if (code !in 200..299) {
                Log.e(TAG, "HTTP PUT failed: url=$url, code=$code, body=$jsonBody, response=$responseText")
                null
            } else {
                responseText ?: ""
            }
        } catch (t: Throwable) {
            Log.e(TAG, "HTTP PUT exception: url=$url", t)
            null
        } finally {
            conn.disconnect()
        }
    }
}
