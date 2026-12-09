package com.example.llamacppondevice.engine

import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class FedOpsHttpClient(
    private val serverUrl: String
) {
    companion object {
        private const val TAG = "FedOpsHttpClient"
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 10000

//        private const val REGISTER_PATH = "/fl/registerFLTask"
//        private const val GLOBAL_MODEL_PATH = "/fl/global-model"
//        private const val LOCAL_UPDATE_PATH = "/fl/local-update"

    }

    fun getServerAddress(taskId: String): String? {
        val url = "${serverUrl.trimEnd('/')}/FLSe/getPort/$taskId"
        val response = get(url) ?: return null

        return try {
            val json = org.json.JSONObject(response)
            val port = json.getInt("port")
            val serverAddress = "ccl.gachon.ac.kr:$port"
            Log.i(TAG, "Resolved Flower server address: $serverAddress for taskId=$taskId")
            serverAddress
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse getPort response: $response", t)
            null
        }
    }

    private fun get(url: String): String? {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }

        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.use { input ->
                java.io.BufferedReader(java.io.InputStreamReader(input, Charsets.UTF_8)).readText()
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

//    fun registerClient(
//        fedopsTaskId: String,
//        localTaskId: String
//    ): Boolean {
//        val body = JSONObject()
//            .put("FL_task_ID", fedopsTaskId)
//            .put("Device_mac", "android-client")
//            .put("Device_hostname", "android-device")
//            .put("Device_online", true)
//            .put("Device_training", false)
//
//        val response = postJson("/FLSe/RegisterFLTask", body.toString()) ?: return false
//        Log.i(TAG, "registerClient response=$response")
//        return true
//    }

//    fun fetchGlobalModel(
//        fedopsTaskId: String,
//        localTaskId: String
//    ): String? {
//        val body = JSONObject()
//            .put("fedopsTaskId", fedopsTaskId)
//            .put("localTaskId", localTaskId)
//
//        val response = postJson(GLOBAL_MODEL_PATH, body.toString())
//        Log.i(TAG, "fetchGlobalModel response=$response")
//        return response
//    }

//    fun sendLocalUpdate(
//        localUpdateJson: String
//    ): Boolean {
//        val response = postJson(LOCAL_UPDATE_PATH, localUpdateJson) ?: return false
//        Log.i(TAG, "sendLocalUpdate response=$response")
//        return true
//    }

    private fun postJson(path: String, jsonBody: String): String? {
        val fullUrl = serverUrl.trimEnd('/') + path
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(jsonBody)
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }

            if (code !in 200..299) {
                Log.e(TAG, "HTTP POST failed: url=$fullUrl, code=$code, body=$jsonBody, response=$responseText")
                null
            } else {
                responseText ?: ""
            }
        } catch (t: Throwable) {
            Log.e(TAG, "HTTP POST exception: url=$fullUrl", t)
            null
        } finally {
            conn.disconnect()
        }
    }
}
