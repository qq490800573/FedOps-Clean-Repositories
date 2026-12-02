package com.example.llamacppondevice.engine

import org.json.JSONObject
import kotlin.math.sqrt

/** Data providers own samples, never model/parameter contracts. */
interface GenericTensorDataProvider {
    fun samples(split: String): List<GenericTensorSample>
    fun trainingEpoch(): List<GenericTensorSample> = samples("train")
    fun evaluationBatches(): List<GenericTensorSample> = samples("eval")
    fun requireSourceDiagnosticPartitions(contract: JSONObject) {
        error("SOURCE_FIT_EXPLICIT_PARTITIONS_REQUIRED")
    }
    fun requireContract(contract: JSONObject) {
        require(!isGenericRegressionDeclaration(contract)) { "DATA_CONTRACT_BINDING_REQUIRED" }
    }
}
data class GenericTensorSample(val values: FloatArray, val target: Long, val continuousTarget: FloatArray? = null)

/** Numeric tensors chosen by the user; no dataset-specific CSV or label guessing. */
class JsonTensorDataProvider(raw: String, contract: JSONObject) : GenericTensorDataProvider {
    private val contract = JSONObject(contract.toString())
    private val rows: List<GenericTensorSample>
    private val train: List<Int>
    private val eval: List<Int>
    private val test: List<Int>
    private val data = this.contract.getJSONObject("data")
    private var sampler: TorchCpuSampler? = null
    private var sourceDiagnosticPartitions: SourceDiagnosticPartitions? = null
    init {
        require(raw.toByteArray().size <= 8 * 1024 * 1024) { "MISSING_DATA_CONTRACT: dataset too large" }
        val value = JSONObject(raw)
        require(value.getString("schemaVersion") == "1.0.0")
        if (isGenericRegressionDeclaration(this.contract)) {
            val expected = genericRegressionDataBinding(this.contract)
            val supplied = value.optJSONObject("dataBinding")
            require(supplied != null && supplied.keys().asSequence().toSet() == expected.keys().asSequence().toSet() &&
                tensorContractDigest(supplied) == tensorContractDigest(expected)) {
                "DATA_CONTRACT_BINDING_MISMATCH: declare Source-preprocessed tensors and exact feature order"
            }
        }
        val dtype = data.getJSONObject("input").getString("dtype")
        require(dtype in setOf("float32", "int64", "uint8")) { "MISSING_DATA_CONTRACT: unsupported input dtype" }
        require(value.getString("dtype") == dtype)
        val shape = data.getJSONObject("input").getJSONArray("shape")
        require(value.getJSONArray("shape").toString() == shape.toString())
        val dimensions=checkedTensorShape(shape)
        val count=checkedElementCount(dimensions).toLong()
        require(count in 1..16000000)
        val array = value.getJSONArray("samples")
        require(array.length() in 2..100000 && count * array.length() <= 16000000)
        val targetContract = data.getJSONObject("target")
        val regression = targetContract.optString("semantic") == "continuous"
        val classes = if (regression) 0 else targetContract.getJSONArray("classes").length()
        require(if (regression) !targetContract.has("classes") ||
            (this.contract.optString("scope")=="pre-fl-compatibility" &&
                targetContract.getJSONArray("classes").length()==0) else classes > 0)
        val targetWidth = if (regression) targetContract.getJSONArray("shape").let { a ->
            checkedElementCount(checkedTensorShape(a))
        } else 0
        if (regression) require(targetContract.getString("dtype") == "float32" && targetWidth in 1..65536)
        rows = List(array.length()) { i ->
            val item = array.getJSONObject(i); val x = item.getJSONArray("values")
            require(x.length().toLong() == count)
            val continuous = if (regression) item.getJSONArray("target").let { a ->
                require(a.length() == targetWidth)
                FloatArray(targetWidth) { k -> require(a.get(k) is Number); a.getDouble(k).toFloat().also { require(it.isFinite()) } }
            } else null
            val y = if (regression) 0L else {
                val targetValue=item.get("target");require(targetValue is Int || targetValue is Long)
                item.getLong("target").also { require(it in 0 until classes.toLong()) }
            }
            val values = FloatArray(x.length()) { k ->
                require(x.get(k) is Number); val d = x.getDouble(k); require(d.isFinite())
                if (dtype != "float32") require(d % 1.0 == 0.0)
                if (dtype == "uint8") require(d in 0.0..255.0)
                d.toFloat().also { require(it.isFinite()) }
            }
            GenericTensorSample(preprocess(values, dimensions.copyOf()), y, continuous)
        }
        fun indices(name: String) = value.getJSONArray(name).let { a -> List(a.length()) {
            require(a.get(it) is Int || a.get(it) is Long) { "DATA_SPLIT_INDEX_MUST_BE_INTEGER" }
            val index=a.getLong(it);require(index in rows.indices.first.toLong()..rows.indices.last.toLong());index.toInt()
        } }
        val split=data.optJSONObject("split")
        if((contract.optString("schemaVersion")=="1.1.0" || (contract.optString("schemaVersion")=="1.2.0" && contract.optString("scope")!="pre-fl-compatibility" && contract.getJSONObject("model").optString("format")=="fedops.declarative-torch-graph:v1")) && split?.optString("policy")=="torch-random-split-v1") {
            require(!value.has("trainIndices") && !value.has("evalIndices")) { "MISSING_DATA_CONTRACT: Source split cannot be overridden" }
            val batching=data.getJSONObject("batching")
            require(batching.getString("order")=="torch-dataloader-v1" && !batching.getBoolean("dropLast"))
            require(split.getString("generatorSharing")=="split-and-training" && split.getString("evalPartition")=="validation" && split.getInt("minimumPartitionSize")==1)
            val seed=split.getLong("seed");require(seed==batching.getLong("seed"))
            val vf=split.getDouble("validationFraction");val tf=split.getDouble("testFraction")
            require(vf>0 && tf>0 && vf+tf<1)
            val generator=TorchCpuSampler(seed);val order=generator.permutation(rows.size)
            val validation=maxOf(1,(rows.size*vf).toInt());val test=maxOf(1,(rows.size*tf).toInt());val training=rows.size-validation-test
            require(training>0);train=order.take(training);eval=order.drop(training).take(validation);this.test=order.takeLast(test);sampler=generator
        } else {
            require(data.optJSONObject("batching")?.optString("order","sequential")?.let { it=="sequential" } ?: true)
            // Explicit three-way input is opt-in for the Main-derived diagnostic profile.
            // Legacy two-way datasets remain usable for older local verification, not diagnosticSourceFit.
            val diagnostic = this.contract.optString("schemaVersion") == "1.2.0" &&
                this.contract.optString("scope") == "pre-fl-compatibility" &&
                this.contract.getJSONObject("model").optString("format") == "fedops.main-python-derived:v1" &&
                this.contract.getJSONObject("training").has("sourceEvaluation")
            val supplied = value.optJSONObject("dataBinding")
            if (diagnostic && (value.has("testIndices") ||
                    supplied?.optString("policy") == "source-diagnostic-explicit-partitions-v1")) {
                val expected = sourceDiagnosticDataBinding(this.contract)
                require(supplied != null && tensorContractDigest(supplied) == tensorContractDigest(expected)) {
                    "SOURCE_DIAGNOSTIC_DATA_BINDING_MISMATCH"
                }
                val partitions = SourceDiagnosticPartitions.checked(rows.size, indices("trainIndices"),
                    indices("evalIndices"), indices("testIndices"))
                sourceDiagnosticPartitions = partitions
                train = partitions.train; eval = partitions.validation; test = partitions.test
                // Opt in only through an explicit, Source-bound declaration. Never reinterpret legacy imports.
                val rawEvidence = data.optJSONObject("rawSourceDeclaration")
                val splitDeclaration = rawEvidence?.optJSONObject("declaration")?.optJSONObject("mapping")?.optJSONObject("split")
                if (splitDeclaration?.has("epochOrder") == true) {
                    require(splitDeclaration.getString("epochOrder") == "torch-dataloader-shared-generator-v1") { "SOURCE_EPOCH_ORDER_UNSUPPORTED" }
                    val boundEvidence = requireNotNull(rawEvidence) { "SOURCE_RAW_EVIDENCE_REQUIRED" }
                    val importedEvidence = value.optJSONObject("rawSourceEvidence") ?: error("SOURCE_RAW_EVIDENCE_REQUIRED")
                    require(boundEvidence.getString("status") == "PARITY_UNVERIFIED" &&
                        boundEvidence.getString("sourceDataContractSha256") == data.getString("sourceDataContractSha256") &&
                        importedEvidence.getString("declarationDigest") == boundEvidence.getString("declarationDigest") &&
                        importedEvidence.getString("parityStatus") == "PARITY_UNVERIFIED") { "SOURCE_EPOCH_BINDING_MISMATCH" }
                    val sourceFileSha = importedEvidence.getString("sourceFileSha256")
                    require(sourceFileSha.matches(Regex("[a-f0-9]{64}"))) { "SOURCE_FILE_SHA_REQUIRED" }
                    sampler = DeclaredEpochSampler.resume(rows.size, splitDeclaration.getLong("seed"),
                        splitDeclaration.getDouble("validationFraction"), splitDeclaration.getDouble("testFraction"),
                        train, eval, test)
                }
            } else {
                train = indices("trainIndices"); eval = indices("evalIndices"); test = eval
            }
        }
        require(train.isNotEmpty() && eval.isNotEmpty())
        require((train + eval).all { it in rows.indices } && (train + eval).distinct().size == train.size + eval.size)
    }
    private fun preprocess(input: FloatArray, initialShape: IntArray): FloatArray {
        var values = input; var shape = initialShape
        val steps = data.getJSONArray("preprocessing")
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            when (step.getString("op")) {
                "identity", "cast-float32" -> Unit
                "normalize", "standardize" -> {
                    val perSample = step.optString("mode") == "per-sample"
                    val mean = if (perSample) values.map { it.toDouble() }.average() else step.optDouble("offset", 0.0)
                    val scale = if (perSample) maxOf(sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size), step.getDouble("epsilon")) else step.optDouble("scale", 1.0)
                    require(mean.isFinite() && scale.isFinite() && scale > 0)
                    values = FloatArray(values.size) { ((values[it] - mean) / scale).toFloat() }
                }
                "reshape" -> {
                    shape = checkedTensorShape(step.getJSONArray("shape"))
                    require(shape.all { it > 0 } && shape.fold(1L) { n, d -> n * d } == values.size.toLong())
                }
                "transpose" -> {
                    val axes = step.getJSONArray("axes").let { a -> IntArray(a.length()) { a.getInt(it) } }
                    require(axes.size == shape.size && axes.sorted() == shape.indices.toList())
                    val nextShape = IntArray(shape.size) { shape[axes[it]] }; val old = values
                    values = FloatArray(old.size) { linear ->
                        var rest = linear; val next = IntArray(shape.size)
                        for (axis in next.lastIndex downTo 0) { next[axis] = rest % nextShape[axis]; rest /= nextShape[axis] }
                        val coords = IntArray(shape.size); axes.forEachIndexed { axis, previous -> coords[previous] = next[axis] }
                        var source = 0; shape.indices.forEach { source = source * shape[it] + coords[it] }; old[source]
                    }; shape = nextShape
                }
                else -> error("MISSING_DATA_CONTRACT: unsupported preprocessing")
            }
        }
        val expected = contract.getJSONObject("model").getJSONObject("input").getJSONArray("shape")
        require(shape.contentEquals(checkedTensorShape(expected)) && values.all(Float::isFinite))
        return values
    }
    override fun trainingEpoch(): List<GenericTensorSample> {
        val selected=sampler?.shuffledEpoch(train.size)?.map { train[it] } ?: train
        return selected.map { rows[it] }
    }
    override fun evaluationBatches(): List<GenericTensorSample> {
        // Source contract shares its generator between split and training only.
        // Non-shuffled validation uses a separate generator and cannot consume it.
        return samples("eval")
    }
    override fun requireContract(contract: JSONObject) {
        require(tensorContractDigest(contract) == tensorContractDigest(this.contract)) {
            "DATA_CONTRACT_BINDING_MISMATCH: runtime declaration changed"
        }
    }
    /** Checks only indices and declared tensor stage in this local JSON, not the original Python dataset. */
    override fun requireSourceDiagnosticPartitions(contract: JSONObject) {
        requireContract(contract)
        val partitions = requireNotNull(sourceDiagnosticPartitions) { "SOURCE_FIT_EXPLICIT_PARTITIONS_REQUIRED" }
        require(train == partitions.train && eval == partitions.validation && test == partitions.test) {
            "SOURCE_DIAGNOSTIC_PARTITION_BINDING_MISMATCH"
        }
    }
    override fun samples(split: String): List<GenericTensorSample> {
        require(split in setOf("train","eval","test","validation"))
        return (when(split){"train"->train;"test"->test;else->eval}).map { rows[it] }
    }
}

/** Bounded content:// reads also work below Android API 33. */
fun readGenericTensorJson(stream: java.io.InputStream): String {
    val output=java.io.ByteArrayOutputStream();val chunk=ByteArray(8192)
    while(true) {val count=stream.read(chunk);if(count<0)break;require(output.size()+count<=8*1024*1024){"MISSING_DATA_CONTRACT: dataset too large"};output.write(chunk,0,count)}
    return output.toString("UTF-8")
}

/** Local diagnostic binding; neither provenance nor Source preprocessing execution is attested. */
internal fun sourceDiagnosticDataBinding(contract: JSONObject): JSONObject {
    require(contract.optString("schemaVersion") == "1.2.0" &&
        contract.optString("scope") == "pre-fl-compatibility" &&
        contract.getJSONObject("model").optString("format") == "fedops.main-python-derived:v1" &&
        contract.getJSONObject("training").optJSONObject("sourceEvaluation") != null) {
        "SOURCE_DIAGNOSTIC_PROFILE_REQUIRED"
    }
    val data = contract.getJSONObject("data")
    val preprocessing = data.getJSONArray("preprocessing")
    val sourceHash = data.getString("sourceDataContractSha256")
    require(data.getString("providerRequirement") == "source-compatible-preprocessed-tensor-batch" &&
        data.getJSONObject("input").getString("dtype") == "float32" &&
        preprocessing.length() == 1 && preprocessing.getJSONObject(0).getString("op") == "identity" &&
        sourceHash.matches(Regex("[a-f0-9]{64}"))) { "SOURCE_DIAGNOSTIC_TENSOR_STAGE_UNSUPPORTED" }
    return JSONObject().put("schemaVersion", "1.0.0")
        .put("policy", "source-diagnostic-explicit-partitions-v1")
        .put("stage", "source-preprocessed-tensor")
        .put("conversionContractSha256", tensorContractDigest(contract))
        .put("sourceDataContractSha256", sourceHash)
}

/** A declaration of user-supplied tensor stage; it does not attest Python execution. */
internal fun genericRegressionDataBinding(contract: JSONObject): JSONObject {
    require(isGenericRegressionDeclaration(contract)) { "GENERIC_REGRESSION_CONTRACT_REQUIRED" }
    val data = contract.getJSONObject("data")
    val input = data.getJSONObject("input")
    val target = data.getJSONObject("target")
    val model = contract.getJSONObject("model")
    require(data.getString("inputStage") == "source-preprocessed-tensor" &&
        data.getJSONArray("preprocessing").length() == 0) { "SOURCE_DATA_STAGE_UNSUPPORTED" }
    require(input.getString("dtype") == "float32" &&
        model.getJSONObject("input").getString("dtype") == "float32" &&
        target.getString("dtype") == "float32" && target.getString("semantic") == "continuous" &&
        !target.has("classes")) { "REGRESSION_TENSOR_DTYPE_MISMATCH" }
    val inputShape = input.getJSONArray("shape")
    val targetShape = target.getJSONArray("shape")
    require(inputShape.toString() == model.getJSONObject("input").getJSONArray("shape").toString() &&
        targetShape.toString() == model.getJSONObject("output").getJSONArray("shape").toString()) {
        "REGRESSION_TENSOR_SHAPE_MISMATCH"
    }
    val width = checkedElementCount(checkedTensorShape(inputShape))
    require(checkedElementCount(checkedTensorShape(targetShape)) in 1..65536)
    val preprocessing = data.getJSONObject("sourcePreprocessing")
    require(preprocessing.getString("path") == "federated_task/local_training/data_preparation.py" &&
        preprocessing.getString("sha256").matches(Regex("[a-f0-9]{64}"))) {
        "SOURCE_PREPROCESSING_IDENTITY_REQUIRED"
    }
    val features = data.getJSONArray("sourceFeatures")
    val names = org.json.JSONArray()
    val seen = mutableSetOf<String>()
    var featureWidth = 0
    for (i in 0 until features.length()) {
        val feature = features.getJSONObject(i)
        val name = feature.getString("name")
        require(name.isNotBlank() && seen.add(name)) { "SOURCE_FEATURE_ORDER_INVALID" }
        names.put(name)
        featureWidth = Math.addExact(featureWidth,
            checkedElementCount(checkedTensorShape(feature.getJSONArray("shape"))))
    }
    require(featureWidth == width) { "SOURCE_FEATURE_LAYOUT_UNSUPPORTED" }
    return JSONObject().put("schemaVersion", "1.0.0")
        .put("stage", "source-preprocessed-tensor")
        .put("sourcePreprocessingPath", preprocessing.getString("path"))
        .put("sourcePreprocessingSha256", preprocessing.getString("sha256"))
        .put("featureOrder", names).put("inputShape", inputShape).put("inputDtype", "float32")
        .put("targetShape", targetShape).put("targetDtype", "float32")
}

internal fun tensorContractDigest(value: JSONObject): String {
    val canonical = com.example.llamacppondevice.federated.device.SourceDeliveryManifest.canonical(
        com.google.gson.JsonParser.parseString(value.toString()))
    return java.security.MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
