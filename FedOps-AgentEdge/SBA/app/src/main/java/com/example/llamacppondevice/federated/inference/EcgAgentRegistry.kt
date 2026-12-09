package com.example.llamacppondevice.federated.inference

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** Persist only a validated selection, never serialize model weights or the session. */
class EcgAgentRegistry(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("fedops_ecg_agent", Context.MODE_PRIVATE)
    data class Binding(val versionId: String, val sourceSha256: String, val sourceFile: File)

    fun activate(model: File, versionId: String) {
        require(Regex("[0-9a-f]{24}").matches(versionId)) { "Invalid registry version ID" }
        val expected = EcgDynamicOrtRuntime.SOURCE_SHA
        require(model.isFile && digest(model).equals(expected, ignoreCase = true)) { "Source checksum mismatch" }
        require(model.canonicalPath.startsWith(File(app.filesDir,"fedops/model-artifacts/${EcgDynamicOrtRuntime.TASK_ID}/").canonicalPath + File.separator)) {
            "Checkpoint not in the verified ECG cache"
        }
        check(prefs.edit().putString("version", versionId).putString("sha", expected)
            .putString("file", model.canonicalPath).commit()) { "Unable to persist agent binding" }
    }

    fun active(): Binding? {
        val version = prefs.getString("version", null) ?: return null
        val sha = prefs.getString("sha", null) ?: return null
        val path = prefs.getString("file", null) ?: return null
        val file = File(path)
        if (!Regex("[0-9a-f]{24}").matches(version) || !sha.equals(EcgDynamicOrtRuntime.SOURCE_SHA,true) || !file.isFile) return null
        val cache = File(app.filesDir,"fedops/model-artifacts/${EcgDynamicOrtRuntime.TASK_ID}").canonicalPath
        if (!file.canonicalPath.startsWith(cache + File.separator)) return null
        if (digest(file) != sha) return null
        return Binding(version, sha, file)
    }

    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf=ByteArray(8192)
            while (true) { val n=input.read(buf); if (n<0) break; md.update(buf,0,n) }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
