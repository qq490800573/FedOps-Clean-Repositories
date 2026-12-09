package com.example.llamacppondevice.rag.seed

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Loads a pre-built seed RAG pack from assets:
 *  - assets/rag_seed/manifest.json
 *  - assets/rag_seed/documents/<db_file>
 *
 * Copies files into:
 *  - <filesDir>/rag_seed/manifest.json
 *  - <filesDir>/rag_seed/<db_file>
 */
class SeedRagLoader(private val context: Context) {

    companion object {
        private const val TAG = "SeedRagLoader"
        private const val ASSETS_ROOT = "rag_seed"
        private const val ASSETS_MANIFEST = "$ASSETS_ROOT/manifest.json"
        private const val ASSETS_DOCS_DIR = "$ASSETS_ROOT/documents"
        private const val LOCAL_DIR = "rag_seed"
    }

    @Volatile private var cachedManifest: PackManifest? = null

    data class PackManifest(
        val embedModelId: String,
        val embedDim: Int,
        val prefixRule: PrefixRule,
        val normalize: Boolean,
        val vectorDtype: String,
        val vectorByteorder: String,
        val dbFileName: String,
        val dbSize: Long? = null,
        val dbSha256: String? = null,
    )

    sealed class PrefixRule {
        object None : PrefixRule()

        /**
         * Template-style prefix.
         * Example: "Instruct: {task}\n Query:{query}"
         */
        data class Template(
            val template: String,
            val task: String? = null,
        ) : PrefixRule()

        /**
         * Legacy E5 style: prefixQuery + q
         */
        data class E5(val prefixQuery: String) : PrefixRule()

        fun applyToQuery(q: String): String {
            return when (this) {
                None -> q
                is E5 -> if (q.startsWith(prefixQuery)) q else prefixQuery + q
                is Template -> {
                    val t = template
                    if (t.contains("{query}")) {
                        t.replace("{task}", task.orEmpty()).replace("{query}", q)
                    } else {
                        // if no placeholder, just prefix + q
                        t.replace("{task}", task.orEmpty()) + q
                    }
                }
            }
        }
    }

    fun invalidateCache() {
        cachedManifest = null
    }

    suspend fun ensureSeedPackReady(): PackManifest? = withContext(Dispatchers.IO) {
        cachedManifest?.let { return@withContext it }

        val localDir = File(context.filesDir, LOCAL_DIR)
        if (!localDir.exists()) localDir.mkdirs()

        val manifestText = runCatching {
            context.assets.open(ASSETS_MANIFEST).bufferedReader().use { it.readText() }
        }.getOrElse {
            Log.e(TAG, "Missing assets manifest at $ASSETS_MANIFEST", it)
            return@withContext null
        }

        val json = runCatching { JSONObject(manifestText) }
            .getOrElse {
                Log.e(TAG, "Invalid manifest JSON", it)
                return@withContext null
            }

        val embedModelId = json.optString("embed_model_id", "")
        val embedDim = json.optInt("embed_dim", -1)
        if (embedModelId.isBlank() || embedDim <= 0) {
            Log.e(TAG, "Invalid manifest: embed_model_id/embed_dim missing")
            return@withContext null
        }

        // ✅ prefix_rule: supports both string and object
        val prefixRuleAny = json.opt("prefix_rule")
        val prefixRule: PrefixRule = when (prefixRuleAny) {
            is String -> {
                when (prefixRuleAny.lowercase()) {
                    "e5" -> PrefixRule.E5(prefixQuery = json.optString("prefix_query", "query: "))
                    "none" -> PrefixRule.None
                    else -> PrefixRule.None
                }
            }
            is JSONObject -> {
                val template = prefixRuleAny.optString("template", "")
                val task = prefixRuleAny.optString("task", "").takeIf { it.isNotBlank() }

                // template이 있으면 Template 사용, 아니면 doc_prefix 등 다른 필드가 있어도 일단 None로
                if (template.isNotBlank()) PrefixRule.Template(template = template, task = task)
                else PrefixRule.None
            }
            else -> PrefixRule.None
        }

        val normalize = json.optBoolean("normalize", true)
        val vectorDtype = json.optString("vector_dtype", "float16")
        val vectorByteorder = json.optString("vector_byteorder", "little")

        // ✅ db file keys (old/new)
        val dbFileName =
            json.optString("db_file", "").takeIf { it.isNotBlank() }
                ?: json.optString("filename", "").takeIf { it.isNotBlank() }
                ?: "rag.sqlite"

        val dbSize =
            json.optLong("db_size", -1L).takeIf { it > 0 }
                ?: json.optLong("size", -1L).takeIf { it > 0 }

        val dbSha256 =
            json.optString("db_sha256", "").takeIf { it.isNotBlank() }
                ?: json.optString("sha256", "").takeIf { it.isNotBlank() }

        // write local manifest
        val localManifestFile = File(localDir, "manifest.json")
        if (!localManifestFile.exists() || localManifestFile.readText() != manifestText) {
            localManifestFile.writeText(manifestText)
        }

        // copy db if needed
        val localDbFile = File(localDir, dbFileName)
        val needCopy = !localDbFile.exists() || (dbSize != null && localDbFile.length() != dbSize)

        if (needCopy) {
            val assetDbPath = "$ASSETS_DOCS_DIR/$dbFileName"
            Log.i(TAG, "Copy seed db from assets: $assetDbPath -> ${localDbFile.absolutePath}")
            runCatching { copyAssetToFile(assetDbPath, localDbFile) }
                .onFailure {
                    Log.e(TAG, "Failed to copy seed db from assets: $assetDbPath", it)
                    return@withContext null
                }
        }

        // verify sha
        if (dbSha256 != null) {
            val hash = sha256Hex(localDbFile)
            if (!hash.equals(dbSha256, ignoreCase = true)) {
                Log.e(TAG, "DB sha256 mismatch. expected=$dbSha256 actual=$hash")
                return@withContext null
            }
        }

        val manifest = PackManifest(
            embedModelId = embedModelId,
            embedDim = embedDim,
            prefixRule = prefixRule,
            normalize = normalize,
            vectorDtype = vectorDtype,
            vectorByteorder = vectorByteorder,
            dbFileName = dbFileName,
            dbSize = dbSize,
            dbSha256 = dbSha256,
        )

        cachedManifest = manifest
        Log.i(TAG, "Seed pack ready. db=${localDbFile.name} dim=$embedDim model=$embedModelId prefix=${prefixRule::class.java.simpleName}")
        return@withContext manifest
    }

    fun getSeedDbFile(manifest: PackManifest): File {
        val localDir = File(context.filesDir, LOCAL_DIR)
        return File(localDir, manifest.dbFileName)
    }

    private fun copyAssetToFile(assetPath: String, outFile: File) {
        outFile.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input ->
            FileOutputStream(outFile).use { output ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
            }
        }
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(8192)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
