package com.example.llamacppondevice.federated.inference

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject
import kotlin.math.exp

/** Inference-only 15-input ECG runtime. Does not alter FIT_INS/FIT_RES. */
class EcgDynamicOrtRuntime(private val context: Context) : AutoCloseable {
    companion object {
        const val TASK_ID = "6aae906fb474d432947ad45e"
        const val VERSION_ID = "6aca4b76111c2ad86589fe36"
        const val SOURCE_SHA = "adf4cef991bea1693f92f5e4042a14ac9d962bd1d5ac481f6c8249ae25abb088"
        private const val ASSET_ROOT = "device_releases/ecgtoolai/dynamic_v1"
        private const val FINGERPRINT = "37d308896eb142a90235bf28ec73bf967e7a726d99cb4bcadadce658780ddb05"
    }
    private val env = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null
    private var weights: Map<String, FloatArray> = emptyMap()
    private var shapes: Map<String, LongArray> = emptyMap()

    data class Result(val logits: FloatArray, val probabilities: FloatArray, val className: String, val inferenceMs: Double)

    /** Bind any *verified ECG Registry version* whose source bytes match this weight pack. */
    fun load(verifiedCachedPth: File, versionId: String) {
        require(Regex("[0-9a-f]{24}").matches(versionId)) { "Invalid Registry model version ID" }
        val canonicalFile = verifiedCachedPth.canonicalFile
        val expectedCache = File(context.filesDir, "fedops/model-artifacts/$TASK_ID/$versionId").canonicalFile
        require(canonicalFile.path.startsWith(expectedCache.path + File.separator)) {
            "Checkpoint is not in the selected ECG task/version cache"
        }
        require(canonicalFile.name == "model.pth" && canonicalFile.isFile) {
            "Selected Registry checkpoint is missing or not a PTH file"
        }
        require(sha256(canonicalFile).equals(SOURCE_SHA, ignoreCase = true)) {
            "No matching verified weight pack for selected SHA-256"
        }
        val root = File(context.filesDir, "fedops/dynamic_ecg/v1")
        root.mkdirs()
        listOf("template/inference_dynamic_14_tensors.onnx", "template/inference_dynamic_14_tensors.onnx.data",
            "weights/global-v26_ordered14.npz", "contracts/dynamic_parameter_mapping.json",
            "contracts/parameter_contract.json", "validation/verification_report.json").forEach { relative ->
            val dest = File(root, relative)
            dest.parentFile?.mkdirs()
            context.assets.open("$ASSET_ROOT/$relative").use { input -> dest.outputStream().use(input::copyTo) }
        }
        val report = JSONObject(File(root, "validation/verification_report.json").readText())
        require(report.getJSONObject("gates").getJSONObject("G2").getString("status") == "PASS") { "Inference not validated" }
        val sources = report.getJSONObject("gates").getJSONObject("G0").getJSONObject("versions")
        require(sources.getString("global-v26").equals(SOURCE_SHA, ignoreCase = true)) {
            "Bundled weights do not match verified Registry source"
        }
        val contract = JSONObject(File(root,"contracts/parameter_contract.json").readText())
        require(contract.getString("fingerprint") == FINGERPRINT && contract.getInt("tensorCount") == 14)
        val mapping = JSONObject(File(root,"contracts/dynamic_parameter_mapping.json").readText())
        require(mapping.getString("parameterSignatureFingerprint") == FINGERPRINT)
        val params = mapping.getJSONArray("parameters")
        require(params.length() == 14)
        val archive = File(root, "weights/global-v26_ordered14.npz")
        val newWeights = linkedMapOf<String,FloatArray>()
        val newShapes = linkedMapOf<String,LongArray>()
        ZipFile(archive).use { zip ->
            repeat(params.length()) { index ->
                val p = params.getJSONObject(index)
                require(p.getInt("index") == index)
                val name = p.getString("onnxInput")
                require(name == "param_%02d".format(java.util.Locale.US,index))
                require(p.getString("dtype") == "float32")
                val jsonShape = p.getJSONArray("shape")
                val shape = LongArray(jsonShape.length()) { jsonShape.getLong(it) }
                val entry = zip.getEntry("$name.npy") ?: error("Missing NPZ tensor $name")
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                val parsed = readNpyFloat32(bytes, shape)
                newWeights[name] = parsed
                newShapes[name] = shape
            }
        }
        val modelFile = File(root,"template/inference_dynamic_14_tensors.onnx")
        val expectedHash = report.getString("dynamicTemplateSha256")
        require(sha256(modelFile) == expectedHash) { "ONNX template checksum mismatch" }
        session?.close()
        session = null
        OrtSession.SessionOptions().use { options ->
            val candidate = env.createSession(modelFile.absolutePath, options)
            val expected = (listOf("ecg") + newWeights.keys).toSet()
            if (candidate.inputNames != expected) {
                candidate.close()
                error("ONNX input mismatch: expected $expected, got ${candidate.inputNames}")
            }
            session = candidate
        }
        weights = newWeights
        shapes = newShapes
    }

    fun predict(signal: FloatArray): Result {
        require(signal.size == 256 && signal.all(Float::isFinite)) { "ECG must contain 256 finite float samples" }
        val active = requireNotNull(session) { "Call load() with a verified Registry model first" }
        val map = linkedMapOf<String,OnnxTensor>()
        val started = System.nanoTime()
        try {
            // Data contract: per-heartbeat z-score. Apply once, never normalize weights.
            val mean = signal.average().toFloat()
            val variance = signal.fold(0.0) { a,v -> a + (v-mean)*(v-mean) } / 256.0
            val std = kotlin.math.sqrt(variance).toFloat().coerceAtLeast(1e-6f)
            val normalized = FloatArray(256) { (signal[it]-mean)/std }
            // The current v4.1 ONNX template has a fixed batch dimension of 2.
            // Duplicate the same heartbeat for compatibility; take only row 0 below.
            // This is a smoke-test workaround, not native dynamic-batch support.
            val twoBeats = FloatArray(512) { normalized[it % 256] }
            map["ecg"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(twoBeats), longArrayOf(2, 1, 256))
            weights.forEach { (name, values) ->
                map[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(values), requireNotNull(shapes[name]))
            }
            active.run(map).use { outputs ->
                val tensor = outputs.get("logits").orElseThrow { IllegalStateException("Missing logits") } as OnnxTensor
                val logits = FloatArray(5)
                require(tensor.info.shape.contentEquals(longArrayOf(2, 5))) {
                    "Unexpected fixed-batch logits shape: ${tensor.info.shape.contentToString()}"
                }
                tensor.floatBuffer.get(logits) // first beat only; second is identical
                require(logits.all(Float::isFinite)) { "Nonfinite ECG logits" }
                val max = logits.maxOrNull()!!
                val exps = logits.map { exp((it-max).toDouble()) }
                val denom = exps.sum()
                val probs = FloatArray(5) { (exps[it]/denom).toFloat() }
                val index = probs.indices.maxByOrNull { probs[it] }!!
                return Result(logits,probs,arrayOf("N","S","V","F","Q")[index], (System.nanoTime()-started)/1e6)
            }
        } finally { map.values.forEach { it.close() } }
    }

    override fun close() { session?.close();session=null /* OrtEnvironment is process-global; do not close */ }

    private fun sha256(file:File):String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buf=ByteArray(8192)
            while(true) { val n=stream.read(buf); if(n<0)break;md.update(buf,0,n) }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Accepts the restricted np.savez, little-endian float32 C-order .npy format only. */
    private fun readNpyFloat32(bytes:ByteArray, expectedShape:LongArray):FloatArray {
        require(bytes.size>=10 && bytes[0]==0x93.toByte() && String(bytes,1,5,Charsets.US_ASCII)=="NUMPY")
        val major=bytes[6].toInt() and 255
        val hSize = if(major==1) 2 else 4
        require(major==1 || major==2 || major==3)
        val lenBuf=ByteBuffer.wrap(bytes,8,hSize).order(ByteOrder.LITTLE_ENDIAN)
        val headerLen=if(hSize==2)lenBuf.short.toInt() and 65535 else lenBuf.int
        require(headerLen >= 0 && headerLen <= bytes.size - (8 + hSize)) { "Invalid NPY header size: $headerLen" }
        val offset=8+hSize+headerLen
        require(offset<=bytes.size)
        val header=String(bytes,8+hSize,headerLen,Charsets.US_ASCII)
        require(Regex("['\"]descr['\"]\\s*:\\s*['\"](?:<f4|\\|f4)['\"]").containsMatchIn(header)) { "Unsupported NPY dtype: $header" }
        require(Regex("['\"]fortran_order['\"]\\s*:\\s*False").containsMatchIn(header))
        val shapeMatch=Regex("['\"]shape['\"]\\s*:\\s*\\(([^)]*)\\)").find(header) ?: error("NPY shape missing")
        val actual=shapeMatch.groupValues[1].split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty)?.toLong() }.toLongArray()
        require(actual.contentEquals(expectedShape)) { "NPY tensor shape mismatch" }
        val count=expectedShape.fold(1L,Math::multiplyExact)
        require(count > 0L && count <= Int.MAX_VALUE.toLong()) { "NPY tensor too large: $count" }
        val payloadLength = Math.multiplyExact(count, 4L)
        val available = bytes.size.toLong() - offset.toLong()
        require(available == payloadLength) {
            "NPY byte count mismatch: expected=$payloadLength, actual=$available"
        }
        val buffer=ByteBuffer.wrap(bytes,offset,bytes.size-offset).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val result=FloatArray(count.toInt());buffer.get(result)
        require(result.all(Float::isFinite))
        return result
    }
}
