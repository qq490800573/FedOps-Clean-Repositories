package com.example.llamacppondevice.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtTrainingSession
import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout
import com.example.llamacppondevice.federated.runtime.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** One graph/session implementation, selected by the installed manifest, never Task names. */
class ManifestOrtTrainingRuntime(
    private val root: File,
    private val data: GenericTensorDataProvider,
    private val checkLocalSession: (() -> Unit)? = null,
    private val requireAuthorization: suspend () -> Unit
) : FederatedTrainingRuntime {
    private val declaration = JSONObject(File(root, "contracts/conversion.json").readText())
    private val mapping = JSONObject(File(root, "contracts/training_parameter_mapping.json").readText())
    private val bundle = JSONObject(File(root, "installed-manifest.json").readText()).getJSONObject("deviceBundle")
    private val expected = bundle.getJSONObject("modelContract").getJSONArray("parameters")
    private val input = mapping.getString("modelInput")
    private val target = mapping.getString("targetInput")
    private val shape = declaration.getJSONObject("model").getJSONObject("input").getJSONArray("shape")
        .let { a -> checkedTensorShape(a).map(Int::toLong).toLongArray() }
    private val train = declaration.getJSONObject("training")
    // Source recipes must match the declaration bytes covered by the installed manifest.
    private val sourceEvaluation = if (train.has("sourceEvaluation"))
        validateDerivedSourceEvaluation(root, declaration, bundle) else null
    override val defaultFitConfig: FitConfig get() = FitConfig(train.optInt("epochs",1),train.getInt("batchSize"),train.getDouble("learningRate").toFloat())
    private val layout: List<FlowerTensorLayout>
    override val parameterLayout: List<FlowerTensorLayout> get() = layout.map { FlowerTensorLayout(it.name,it.shape.copyOf()) }
    init {
        require(bundle.getString("schemaVersion")=="1.2.0" && bundle.getJSONObject("runtime").getString("id")=="onnxruntime-training-cpu" && bundle.getJSONObject("runtime").getString("version")=="1.19.2+fedops.1")
        val derived = declaration.getString("schemaVersion") == "1.2.0" && declaration.getJSONObject("model").getString("format") == "fedops.main-python-derived:v1"
        val genericRegression = isGenericRegressionDeclaration(declaration)
        require(if (derived) declaration.getString("schemaVersion")=="1.2.0" && declaration.getString("scope") == "pre-fl-compatibility" && declaration.getJSONObject("model").getString("format") == "fedops.main-python-derived:v1"
            else (genericRegression || declaration.getString("schemaVersion") in setOf("1.0.0","1.1.0")) && declaration.getJSONObject("model").getString("format") == "fedops.declarative-torch-graph:v1")
        if (genericRegression) {
            require(com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI == "3.0.0") { "ANDROID_REGRESSION_ABI_REQUIRED" }
            validateGenericRegressionEvaluation(declaration)
            validateGenericRegressionArtifacts(root,declaration,bundle,mapping)
            data.requireContract(declaration)
        }
        require(declaration.getJSONObject("runtime").getString("ortVersion") == "1.19.2")
        require(input.isNotBlank() && target.isNotBlank() && input!=target) { "TRAINING_GRAPH_INPUT_MAPPING_INVALID" }
        require(mapping.getString("optimizerStatePolicy") == "reset-per-fit-ins")
        require(train.getString("loss") == "CrossEntropyLoss" || ((derived || genericRegression) && train.getString("loss") == "MSELoss"))
        if(declaration.getString("schemaVersion")=="1.1.0") require(com.example.llamacppondevice.BuildConfig.FEDOPS_ANDROID_RUNTIME_ABI in setOf("2.1.0","2.2.0","3.0.0"))
        val optimizer=JSONObject(File(root,"contracts/optimizer_contract.json").readText())
        require(optimizer.getString("optimizer")==train.getString("optimizer"))
        if(train.getString("optimizer")=="Adam") {
            require(declaration.getString("schemaVersion") in setOf("1.1.0","1.2.0") && train.getJSONObject("optimizerParameters").getDouble("weightDecay")==0.0)
            require(optimizer.getString("lowering")=="Adam-zero-decay-exact")
        } else require(train.getString("optimizer")=="AdamW")
        val sourceClip=train.getJSONObject("optimizerParameters")
        require(sourceClip.isNull("maxGradientNorm")==optimizer.isNull("maxGradientNorm"))
        if(!sourceClip.isNull("maxGradientNorm"))require(sourceClip.getDouble("maxGradientNorm")==optimizer.getDouble("maxGradientNorm"))
        val parameters = mapping.getJSONArray("parameters")
        require(parameters.length() > 0 && parameters.length() == expected.length())
        val names = mutableSetOf<String>()
        layout = List(parameters.length()) { i ->
            val p = parameters.getJSONObject(i); val spec = expected.getJSONObject(i); val name = spec.getString("name")
            require((p.get("index") is Int || p.get("index") is Long) && names.add(name) && name.isNotBlank() && p.getInt("index") == i && p.getString("sourceName") == name && p.getString("ortCheckpointName") == name)
            require(p.getString("dtype") == "float32" && spec.getString("dtype") == "float32")
            val dimensions = checkedTensorShape(spec.getJSONArray("shape"))
            require(dimensions.all { it > 0 } && dimensions.fold(1L) { n, d -> n * d } <= 16000000)
            require(p.getJSONArray("shape").toString() == spec.getJSONArray("shape").toString())
            FlowerTensorLayout(name, dimensions)
        }
        val identity=JSONObject(File(root,"installed-manifest.json").readText()).getJSONObject("deviceBundle").getJSONObject("modelContract").getString("parameterSignatureFingerprint")
        require(identity==genericParameterFingerprint(layout)) { "PARAMETER_CONTRACT_MISMATCH: fingerprint" }
        val full=JSONObject(File(root,"contracts/generic_parameter_contract.json").readText())
        require(full.getString("bufferPolicy")=="reject-for-training" && full.getJSONArray("buffers").length()==0)
        val specs=full.getJSONArray("parameters");require(specs.length()==layout.size)
        layout.forEachIndexed { i,p -> val row=specs.getJSONObject(i)
            require(row.getString("name")==p.name && row.getString("kind")=="parameter" && row.getBoolean("trainable") && row.getBoolean("aggregate")) }
    }
    /** Candidate planning only. No Fit, Evaluate, or authorization is performed here.
     * The formal caller must later verify the Source/production-client evidence and data provider. */
    internal fun diagnosticSourceFitPlan(config: Map<String, Any>): SourceFitPlan {
        require(sourceEvaluation != null && declaration.optString("scope") == "pre-fl-compatibility" &&
            train.optString("fitEvaluationPolicy") == "main-python-v1" &&
            train.optString("federatedEvaluationPartition") == "test") { "SOURCE_FIT_PLAN_NOT_SUPPORTED" }
        val defaults = defaultFitConfig
        return SourceFitPolicy.resolve(defaults.localEpochs, defaults.batchSize, defaults.learningRate,
            defaults.numRounds, config)
    }
    /** Local diagnostic only: no Campaign, grant elevation, FitRes or publication.
     * Explicit provider splits are required. Content coverage is not proof of partition identity. */
    internal suspend fun diagnosticSourceFit(
        parameters: FlowerParameters,
        config: Map<String, Any>
    ): JSONObject {
        currentCoroutineContext().ensureActive(); requireAuthorization()
        val plan = diagnosticSourceFitPlan(config)
        validate(parameters)
        // A nonempty test list is insufficient: legacy JSON providers alias test to validation.
        data.requireSourceDiagnosticPartitions(declaration)
        val trainingRows = data.samples("train")
        val validationRows = data.samples("eval")
        val testRows = data.samples("test")
        require(trainingRows.isNotEmpty() && validationRows.isNotEmpty() && testRows.isNotEmpty()) {
            "SOURCE_FIT_EXPLICIT_PARTITIONS_REQUIRED"
        }
        fun rowKey(row: GenericTensorSample): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val bytes = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            fun add(v: Long) { bytes.clear(); bytes.putLong(v); digest.update(bytes.array()) }
            add(row.values.size.toLong()); row.values.forEach { add(it.toRawBits().toLong()) }
            add(row.target); val continuous = row.continuousTarget
            add(continuous?.size?.toLong() ?: -1L)
            continuous?.forEach { add(it.toRawBits().toLong()) }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        val checkpoint = File(root,"model/checkpoint")
        fun checkpointHash(): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            checkpoint.inputStream().use { stream ->
                val buffer = ByteArray(65536)
                while (true) { val n = stream.read(buffer); if (n < 0) break; digest.update(buffer,0,n) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        val originalCheckpointHash = checkpointHash()
        CheckpointOptimizerParity.withFile(checkpoint) { it.requireFresh() }
        var originalDigest = ""
        val (updated, measured) = session().use { active ->
            originalDigest = verificationParameterDigest(readParameters(active))
            importParameters(active, parameters)
            active.setLearningRate(plan.learningRate)
            val context = currentCoroutineContext()
            val result = runSourceFitEpochs(plan, trainingRows, { data.trainingEpoch() }, ::rowKey,
                { context.ensureActive(); requireAuthorization() }) { batch ->
                var loss = Float.NaN
                inputs(batch) { tensors ->
                    active.trainStep(tensors).use { value -> loss = runtimeLoss(value) }
                    active.optimizerStep(); active.lazyResetGrad()
                }
                loss
            }
            readParameters(active) to result
        }
        val updatedDigest = verificationParameterDigest(updated)
        require(updatedDigest != verificationParameterDigest(parameters)) { "SOURCE_FIT_PARAMETERS_UNCHANGED" }
        val trainingEvaluationRows = checkedSourceEpoch(trainingRows, data.trainingEpoch(), ::rowKey)
        val trainResult = evaluateRows(updated, trainingEvaluationRows, localVerification=true,
            evaluationBatchSize=plan.trainBatchSize)
        val valResult = evaluateRows(updated, validationRows, localVerification=true,
            evaluationBatchSize=plan.evaluationBatchSize)
        val testResult = evaluateRows(updated, testRows, localVerification=true,
            evaluationBatchSize=plan.evaluationBatchSize)
        require(trainResult.numExamples == measured.numExamples && valResult.numExamples == validationRows.size &&
            testResult.numExamples == testRows.size) { "SOURCE_FIT_EVALUATION_COUNT_MISMATCH" }
        session().use { restored -> require(verificationParameterDigest(readParameters(restored)) == originalDigest) {
            "SOURCE_FIT_CHECKPOINT_RESTORE_MISMATCH"
        } }
        require(checkpointHash() == originalCheckpointHash) { "SOURCE_FIT_CHECKPOINT_BYTES_CHANGED" }
        currentCoroutineContext().ensureActive(); requireAuthorization()
        fun metrics(result: EvaluateExecutionResult) = JSONObject()
            .put("numExamples", result.numExamples).put("loss", result.loss.toDouble())
            .put("accuracy", result.accuracy?.toDouble() ?: JSONObject.NULL)
            .put("additionalMetrics", JSONObject(result.additionalMetrics))
        return JSONObject().put("status", "SOURCE_FIT_DIAGNOSTIC_COMPLETED")
            .put("formalExecutionAuthorized", false).put("partitionIdentityVerified", false)
            .put("explicitLocalPartitionIndicesVerified", true)
            .put("epochs", plan.epochs).put("trainBatchSize", plan.trainBatchSize)
            .put("evaluationBatchSize", plan.evaluationBatchSize).put("learningRate", plan.learningRate.toDouble())
            .put("numExamples", measured.numExamples).put("optimizerSteps", measured.batches)
            .put("meanTrainingBatchLoss", measured.meanBatchLoss)
            .put("inputParametersSha256", verificationParameterDigest(parameters))
            .put("updatedParametersSha256", updatedDigest).put("checkpointRestoreVerified", true)
            .put("train", metrics(trainResult)).put("val", metrics(valResult)).put("test", metrics(testResult))
    }

    private suspend fun checkTrainingWork() {
        val instruction = currentCoroutineContext()[FlowerTrainingInstruction]
        if (instruction == null || checkLocalSession == null) {
            requireAuthorization()
        } else {
            instruction.checkActive()
            checkLocalSession.invoke()
        }
    }

    override suspend fun authorizeExecution() {
        require(declaration.optString("scope") != "pre-fl-compatibility") { "EXECUTION_BLOCKED: PR-A bundle supports pre-FL verification only" }
        requireAuthorization()
    }
    override suspend fun authorizeMainExecution() {
        requireAuthorization()
        require((declaration.getString("schemaVersion")=="1.1.0" || isGenericRegressionDeclaration(declaration)) && train.optString("fitEvaluationPolicy")=="main-python-v1" && train.optString("federatedEvaluationPartition")=="test") { "RUNTIME_CAPABILITY_MISMATCH: Main fit/evaluate contract" }
    }
    override fun validate(parameters: FlowerParameters) {
        require(parameters.tensors.size == layout.size) { "PARAMETER_CONTRACT_MISMATCH" }
        parameters.tensors.zip(layout).forEach { (tensor, spec) ->
            require(tensor.name == spec.name && tensor.shape.contentEquals(spec.shape) && tensor.values.size.toLong() == spec.shape.fold(1L) { n, d -> n * d } && tensor.values.all(Float::isFinite)) { "PARAMETER_CONTRACT_MISMATCH" }
        }
    }
    private fun runtimeLoss(result: ai.onnxruntime.OrtSession.Result): Float {
        val tensor=result.get(0) as OnnxTensor
        require(tensor.info.type==ai.onnxruntime.OnnxJavaType.FLOAT &&
            tensor.floatBuffer.remaining()==1) { "RUNTIME_LOSS_SHAPE_MISMATCH" }
        return tensor.floatBuffer.get(0).also {
            require(it.isFinite() && it>=0) { "RUNTIME_LOSS_NONFINITE" }
        }
    }
    private fun session(checkpoint: File = File(root,"model/checkpoint")) = OrtEnvironment.getEnvironment().let { env ->
        check(env.isTrainingEnabled) { "RUNTIME_CAPABILITY_MISMATCH: ORT Training unavailable" }
        env.createTrainingSession(checkpoint.path,File(root,"model/training_model.onnx").path,
            File(root,"model/eval_model.onnx").path,File(root,"model/optimizer_model.onnx").path)
    }
    private fun importParameters(session: OrtTrainingSession, parameters: FlowerParameters) {
        validate(parameters)
        require(session.trainInputNames == setOf(input,target)) { "RUNTIME_CAPABILITY_MISMATCH: graph inputs" }
        parameters.tensors.forEach { p -> OrtNamedParameters.write(session,p.name,p.shape.map(Int::toLong).toLongArray(),p.values) }
        val roundtrip = readParameters(session)
        require(parameters.tensors.zip(roundtrip.tensors).all { (a,b) -> a.values.contentEquals(b.values) }) { "PARAMETER_CONTRACT_MISMATCH: import" }
    }
    private fun readParameters(session: OrtTrainingSession) = FlowerParameters(layout.map { p ->
        FlowerTensor(p.name,p.shape.copyOf(),OrtNamedParameters.read(session,p.name,p.shape.map(Int::toLong).toLongArray()))
    }).also(::validate)
    private fun inputs(rows: List<GenericTensorSample>, operation: (Map<String,OnnxTensor>) -> Unit) {
        val width = shape.fold(1L) { n,d -> n*d }.toInt()
        require(rows.isNotEmpty() && rows.all { it.values.size == width && it.values.all(Float::isFinite) })
        val floats = FloatArray(rows.size*width) { rows[it/width].values[it%width] }
        val regression = train.getString("loss") == "MSELoss"
        val targetShape = if (regression) declaration.getJSONObject("data").getJSONObject("target").getJSONArray("shape").let { a -> checkedTensorShape(a).map(Int::toLong).toLongArray() } else longArrayOf()
        val targetWidth = targetShape.fold(1L) { n, d -> Math.multiplyExact(n, d) }.toInt()
        if (regression) require(rows.all { it.continuousTarget?.let { y -> y.size == targetWidth && y.all(Float::isFinite) } == true })
        else { val classes=declaration.getJSONObject("data").getJSONObject("target").getJSONArray("classes").length()
            require(classes>0 && rows.all { it.continuousTarget == null && it.target in 0 until classes.toLong() }) }
        val env = OrtEnvironment.getEnvironment()
        OnnxTensor.createTensor(env,FloatBuffer.wrap(floats),longArrayOf(rows.size.toLong())+shape).use { x ->
            val labels = if (regression) OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(rows.size * targetWidth) { rows[it / targetWidth].continuousTarget!![it % targetWidth] }), longArrayOf(rows.size.toLong()) + targetShape)
                else OnnxTensor.createTensor(env,LongBuffer.wrap(LongArray(rows.size) { rows[it].target }),longArrayOf(rows.size.toLong()))
            labels.use { y -> operation(linkedMapOf(input to x,target to y)) }
        }
    }
    /** Local diagnostic only: one real batch, fresh checkpoint, no FIT/Campaign or grant bypass. */
    suspend fun verifyInstallation(output: File, evaluateUpdated:Boolean=false, progress: (String)->Unit): JSONObject {
        val started=System.nanoTime()
        fun checkpoint(stage:String) { currentStage=stage; progress(stage); check((System.nanoTime()-started)/1_000_000<90000) { "RUNTIME_VERIFICATION_TIMEOUT: $stage" } }
        currentCoroutineContext().ensureActive();requireAuthorization()
        val batchSize=train.getInt("batchSize")
        val heap=java.lang.Runtime.getRuntime()
        RuntimeVerificationBudget.check(batchSize,layout.sumOf { p->p.shape.fold(1L){n,d->Math.multiplyExact(n,d.toLong())} },
            shape.fold(1L){n,d->Math.multiplyExact(n,d)},heap.maxMemory()-(heap.totalMemory()-heap.freeMemory()))
        val rows=data.trainingEpoch().take(batchSize)
        require(rows.size==batchSize) { "LOCAL_SAMPLES_INSUFFICIENT: need a complete Source batch" }
        check(output.isDirectory || output.mkdirs())
        checkpoint("CHECKPOINT_LOADING")
        var loss=Double.NaN
        var inputHash="";var updateHash="";var parityError=Double.NaN
        var localEvaluation:EvaluateExecutionResult?=null
        val evaluationParameters = session().use { active ->
            val initial=readParameters(active)
            importParameters(active,initial)
            inputHash=verificationParameterDigest(initial)
            active.saveCheckpoint(File(output,"fresh.checkpoint").toPath(),true)
            CheckpointOptimizerParity.withFile(File(output,"fresh.checkpoint")) { it.requireFresh() }
            checkpoint("PRECHECK_PASSED")
            val lr=train.getDouble("learningRate");require(lr.isFinite() && lr>0)
            active.setLearningRate(lr.toFloat())
            inputs(rows) { tensors ->
                checkpoint("FORWARD_BACKWARD")
                active.trainStep(tensors).use { result ->
                    loss=runtimeLoss(result).toDouble()
                    require(loss.isFinite() && loss>=0) { "RUNTIME_LOSS_NONFINITE" }
                }
                checkpoint("OPTIMIZER_STEP")
                active.optimizerStep();active.lazyResetGrad()
            }
            val updated=readParameters(active)
            updateHash=verificationParameterDigest(updated)
            require(inputHash!=updateHash) { "RUNTIME_PARAMETERS_UNCHANGED" }
            active.saveCheckpoint(File(output,"updated.checkpoint").toPath(),true)
            val op=train.getJSONObject("optimizerParameters");val betas=op.getJSONArray("betas")
            checkpoint("OPTIMIZER_PARITY")
            parityError=CheckpointOptimizerParity.withFile(File(output,"updated.checkpoint")) { it.verifyFirstAdamWStep(initial,updated,lr,op.getDouble("weightDecay"),op.getDouble("epsilon"),betas.getDouble(0),betas.getDouble(1)) }
            if(evaluateUpdated) updated else null
        }
        // Close the native training session before opening the evaluation session.
        if(evaluationParameters != null) {
            checkpoint("LOCAL_EVALUATION")
            localEvaluation=evaluateRows(evaluationParameters,data.evaluationBatches(),localVerification=true)
        }
        // Reload original checkpoint: the diagnostic must not modify the installation.
        session().use { restored -> require(verificationParameterDigest(readParameters(restored))==inputHash) { "CHECKPOINT_RESTORE_MISMATCH" } }
        currentCoroutineContext().ensureActive();requireAuthorization();checkpoint("RUNTIME_VERIFICATION_PASSED")
        return JSONObject().put("tensorCount",layout.size).put("numExamples",rows.size).put("loss",loss)
            .put("inputParametersSha256",inputHash).put("updatedParametersSha256",updateHash)
            .put("optimizerMaxAbsError",parityError).put("durationMs",(System.nanoTime()-started)/1_000_000)
            .apply {localEvaluation?.let{ measured ->
                val e=JSONObject().put("numExamples",measured.numExamples).put("loss",measured.loss).put("accuracy",measured.accuracy ?: JSONObject.NULL)
                if(sourceEvaluation!=null) e.put("primaryMetric",measured.primaryMetric ?: JSONObject.NULL).put("additionalMetrics",JSONObject(measured.additionalMetrics))
                put("evaluation",e)
            }}
    }
    suspend fun trainStandalone(
        output: File,
        progress: (String) -> Unit
    ): JSONObject {
        currentCoroutineContext().ensureActive()
        requireAuthorization()

        val config = defaultFitConfig

        require(config.localEpochs in 1..100)
        require(config.batchSize in 1..1024)
        require(config.learningRate.isFinite() && config.learningRate > 0f)

        check(output.isDirectory || output.mkdirs()) {
            "LOCAL_TRAIN_OUTPUT_DIRECTORY_FAILED"
        }

        val checkpoint = File(output, "updated.checkpoint")
        check(!checkpoint.exists()) {
            "LOCAL_TRAIN_CHECKPOINT_ALREADY_EXISTS"
        }

        progress("LOCAL_TRAIN_PREPARING")

        var inputDigest = ""
        var outputDigest = ""

        val trainCoroutineContext = currentCoroutineContext()

        val metrics = session().use { active ->
            currentCoroutineContext().ensureActive()
            requireAuthorization()

            val initial = readParameters(active)
            inputDigest = verificationParameterDigest(initial)

            active.setLearningRate(config.learningRate)

            progress("LOCAL_TRAIN_RUNNING")

            val fit = runGenericFitBatches(
                data,
                config,
                train.optString("metricReduction") == "mean-of-batch-means",
                requireAuthorization
            ) { batch ->
                trainCoroutineContext.ensureActive()

                var batchLoss = Float.NaN

                inputs(batch) { tensors ->
                    active.trainStep(tensors).use { result ->
                        batchLoss = runtimeLoss(result)
                    }

                    require(batchLoss.isFinite()) {
                        "LOCAL_TRAIN_LOSS_NONFINITE"
                    }

                    active.optimizerStep()
                    active.lazyResetGrad()
                }

                batchLoss
            }

            currentCoroutineContext().ensureActive()
            requireAuthorization()

            val updated = readParameters(active)
            outputDigest = verificationParameterDigest(updated)

            check(inputDigest != outputDigest) {
                "LOCAL_TRAIN_PARAMETERS_UNCHANGED"
            }

            progress("LOCAL_TRAIN_SAVE_CHECKPOINT")

            active.saveCheckpoint(checkpoint.toPath(), true)

            fit
        }

        check(checkpoint.isFile && checkpoint.length() > 0L) {
            "LOCAL_TRAIN_CHECKPOINT_MISSING"
        }

        progress("LOCAL_TRAIN_RELOAD_CHECKPOINT")

        val restored = loadStandaloneParameters(checkpoint)
        val restoredDigest = verificationParameterDigest(restored)

        check(restoredDigest == outputDigest) {
            "LOCAL_TRAIN_CHECKPOINT_RELOAD_MISMATCH"
        }

        currentCoroutineContext().ensureActive()
        requireAuthorization()

        progress("LOCAL_TRAIN_EVALUATING")
        val evaluationRows = data.evaluationBatches()
        val evaluation = evaluateRows(restored, evaluationRows, localVerification = true)
        check(evaluation.numExamples == evaluationRows.size && evaluation.loss.isFinite() &&
            (evaluation.accuracy?.isFinite() ?: true) && evaluation.additionalMetrics.values.all(Double::isFinite)) {
            "LOCAL_TRAIN_EVALUATION_INVALID"
        }

        progress("LOCAL_TRAIN_COMPLETED")

        return JSONObject()
            .put("status", "LOCAL_TRAIN_COMPLETED")
            .put("mode", "standalone-full-source-epochs")
            .put("epochs", config.localEpochs)
            .put("batchSize", config.batchSize)
            .put("learningRate", config.learningRate.toDouble())
            .put("numExamples", metrics.numExamples)
            .put("loss", metrics.loss.toDouble())
            .put("inputParametersSha256", inputDigest)
            .put("updatedParametersSha256", outputDigest)
            .put("checkpointReloadVerified", true)
            .put("evaluation", JSONObject()
                .put("numExamples", evaluation.numExamples)
                .put("loss", evaluation.loss.toDouble())
                .put("accuracy", evaluation.accuracy ?: JSONObject.NULL)
                .put("primaryMetric", evaluation.primaryMetric ?: JSONObject.NULL)
                .put("additionalMetrics", JSONObject(evaluation.additionalMetrics)))
    }

    /**
     * Read the exact trained parameters from a standalone checkpoint.
     * No FL grant or parameter publication is performed.
     */
    suspend fun loadStandaloneParameters(
        checkpoint: File
    ): FlowerParameters {
        currentCoroutineContext().ensureActive()
        requireAuthorization()

        check(checkpoint.isFile && checkpoint.length() > 0L) {
            "LOCAL_TRAIN_CHECKPOINT_UNAVAILABLE"
        }

        return session(checkpoint).use { active ->
            readParameters(active)
        }
    }

    var currentStage: String = "NOT_STARTED"
        private set
    override suspend fun fit(parameters: FlowerParameters, config: FitConfig): FitExecutionResult {
        require(config.localEpochs in 1..100 && config.batchSize in 1..1024 && config.learningRate.isFinite() && config.learningRate > 0)
        if(declaration.getString("schemaVersion")=="1.1.0" || isGenericRegressionDeclaration(declaration)) require(config.localEpochs==train.getInt("epochs") && config.batchSize==train.getInt("batchSize")) { "TRAINING_CONTRACT_MISMATCH: Source epochs/batch" }
        require(kotlin.math.abs(config.learningRate-train.getDouble("learningRate"))<1e-7) { "TRAINING_CONTRACT_MISMATCH: learning rate" }
        if (currentCoroutineContext()[FlowerTrainingInstruction] == null) authorizeExecution() else checkTrainingWork()
        validate(parameters)
        val instruction = currentCoroutineContext()[FlowerTrainingInstruction]
        var metrics:GenericFitMetrics?=null
        val updated = session().use { active ->
            importParameters(active,parameters); active.setLearningRate(train.getDouble("learningRate").toFloat())
            metrics=runGenericFitBatches(data,config,train.optString("metricReduction")=="mean-of-batch-means",::checkTrainingWork){batch->
                var batchLoss=Float.NaN
                inputs(batch){tensors->
                    val step = {
                        active.trainStep(tensors).use { result -> batchLoss=runtimeLoss(result) }
                        require(batchLoss.isFinite()); active.optimizerStep(); active.lazyResetGrad()
                    }
                    if (instruction == null) step() else instruction.ortStep(step)
                }
                batchLoss
            }
            readParameters(active)
        }
        val fit=checkNotNull(metrics)
        require(parameters.tensors.zip(updated.tensors).any { (a,b) -> !a.values.contentEquals(b.values) }) { "ORT returned unchanged parameters" }
        // The pinned Main Python Core evaluates its shuffled training loader once
        // after fit, then validation. Preserve both the metrics and shared RNG use.
        val trainingEvaluation=if(train.optString("fitEvaluationPolicy")=="main-python-v1") evaluateRows(updated,data.trainingEpoch()) else null
        val evaluation = evaluate(updated)
        checkTrainingWork()
        return FitExecutionResult(updated,fit.numExamples,trainingEvaluation?.loss ?: fit.loss,evaluation.accuracy,"Manifest-driven ORT training",evaluation.primaryMetric,evaluation.additionalMetrics)
    }
    suspend fun infer(parameters: FlowerParameters, samples: List<FloatArray>): List<FloatArray> {
        authorizeExecution();validate(parameters);require(samples.size in 1..1024)
        val width=shape.fold(1L){n,d->n*d}.toInt();require(samples.all{it.size==width && it.all(Float::isFinite)})
        val env=OrtEnvironment.getEnvironment();val tensors=mutableListOf<OnnxTensor>()
        try {
            val feeds=linkedMapOf<String,OnnxTensor>()
            val inputTensor=OnnxTensor.createTensor(env,FloatBuffer.wrap(FloatArray(samples.size*width){samples[it/width][it%width]}),longArrayOf(samples.size.toLong())+shape)
            tensors.add(inputTensor);feeds[input]=inputTensor
            parameters.tensors.forEachIndexed { index,p ->
                val tensor=OnnxTensor.createTensor(env,FloatBuffer.wrap(p.values),p.shape.map(Int::toLong).toLongArray())
                tensors.add(tensor);feeds["param_${index.toString().padStart(2,'0')}"]=tensor
            }
            return env.createSession(File(root,"model/inference_dynamic.onnx").path).use { active ->
                require(active.inputNames==feeds.keys)
                active.run(feeds).use { result ->
                    val buffer=(result.get(0) as OnnxTensor).floatBuffer;require(buffer.remaining()%samples.size==0)
                    val classes=buffer.remaining()/samples.size
                    List(samples.size){FloatArray(classes){buffer.get().also{value->require(value.isFinite())}}}
                }
            }
        } finally {tensors.forEach {it.close()}}
    }
    override suspend fun evaluate(parameters: FlowerParameters): EvaluateExecutionResult = evaluateRows(parameters,data.evaluationBatches())
    override suspend fun evaluateFederated(parameters: FlowerParameters): EvaluateExecutionResult = evaluateRows(parameters,if(train.optString("federatedEvaluationPartition")=="test") data.samples("test") else data.evaluationBatches())
    private suspend fun evaluateRows(parameters: FlowerParameters, rows: List<GenericTensorSample>,
        localVerification: Boolean = false, evaluationBatchSize: Int = train.getInt("batchSize")): EvaluateExecutionResult {
        require(evaluationBatchSize in 1..1024 && (localVerification || evaluationBatchSize == train.getInt("batchSize"))) { "SOURCE_EVALUATION_BATCH_INVALID" }
        // Standalone evaluation uses the same local authorization as its training run.
        // Federated evaluation uses the formal execution gate.
        val instruction = currentCoroutineContext()[FlowerTrainingInstruction]
        if (localVerification) requireAuthorization() else if (instruction == null) authorizeExecution() else checkTrainingWork()
        validate(parameters)
        require(rows.isNotEmpty());var sum = 0.0;var correct = 0;var batches=0
        val regression = isGenericRegressionDeclaration(declaration)
        val regressionMetrics = if (regression) RegressionEvaluationAccumulator(validateGenericRegressionEvaluation(declaration)) else null
        val recipe = sourceEvaluation?.getString("recipe")
        if (recipe != null && declaration.optString("scope") == "pre-fl-compatibility")
            require(localVerification) { "SOURCE_EVALUATION_DIAGNOSTIC_ONLY" }
        if (declaration.optString("scope")=="pre-fl-compatibility" && train.getString("loss")=="MSELoss")
            require(recipe=="scalar-regression-tolerance-v1") { "SOURCE_EVALUATION_RECIPE_REQUIRED" }
        val sourceClassification = if (recipe=="classification-weighted-f1-v1")
            SourceClassificationMetrics(sourceEvaluation!!.getInt("classes")) else null
        val sourceRegression = if (recipe=="scalar-regression-tolerance-v1")
            SourceScalarRegressionMetrics(sourceEvaluation!!.getDouble("absoluteTolerance"),sourceEvaluation!!.getDouble("relativeTolerance")) else null
        session().use { active ->
            importParameters(active,parameters)
            for (batch in rows.asSequence().chunked(evaluationBatchSize)) {
                currentCoroutineContext().ensureActive()
                checkTrainingWork()
                inputs(batch) { tensors ->
                    val outputBatch = if (instruction == null) active.evalStep(tensors)
                        else instruction.ortStep { active.evalStep(tensors) }
                    outputBatch.use { result ->
                    val loss = runtimeLoss(result);require(loss.isFinite());sum+=if(train.optString("metricReduction")=="mean-of-batch-means") loss else loss*batch.size;batches++
                    val output=result.get(1) as OnnxTensor
                    if(regression || sourceRegression != null) {
                        val targetShape=declaration.getJSONObject("data").getJSONObject("target")
                            .getJSONArray("shape").let { checkedTensorShape(it).map(Int::toLong).toLongArray() }
                        require(output.info.type==ai.onnxruntime.OnnxJavaType.FLOAT &&
                            output.info.shape.contentEquals(longArrayOf(batch.size.toLong())+targetShape)) {
                            "EVALUATION_OUTPUT_SHAPE_MISMATCH"
                        }
                    }
                    val logits=output.floatBuffer
                    if (sourceClassification != null) {
                        val classes=sourceEvaluation!!.getInt("classes")
                        require(output.info.type==ai.onnxruntime.OnnxJavaType.FLOAT &&
                            output.info.shape.contentEquals(longArrayOf(batch.size.toLong(),classes.toLong()))) { "EVALUATION_OUTPUT_SHAPE_MISMATCH" }
                        require(logits.remaining().toLong()==batch.size.toLong()*classes) { "EVALUATION_OUTPUT_SHAPE_MISMATCH" }
                        sourceClassification.addBatch(FloatArray(logits.remaining()){logits.get()},LongArray(batch.size){batch[it].target},loss)
                    } else if (sourceRegression != null) {
                        require(logits.remaining()==batch.size) { "EVALUATION_OUTPUT_SHAPE_MISMATCH" }
                        sourceRegression.addBatch(FloatArray(batch.size){logits.get()},FloatArray(batch.size){checkNotNull(batch[it].continuousTarget).single()})
                    } else if (regressionMetrics != null) {
                        for (row in batch) { val target=checkNotNull(row.continuousTarget)
                            regressionMetrics.add(FloatArray(target.size){logits.get()},target) }
                        require(!logits.hasRemaining()) { "EVALUATION_OUTPUT_SHAPE_MISMATCH" }
                    } else { val classes=declaration.getJSONObject("data").getJSONObject("target").getJSONArray("classes").length()
                        for (row in batch) {var best=Float.NEGATIVE_INFINITY;var prediction=0;repeat(classes) { k -> val value=logits.get();require(value.isFinite());if(value>best){best=value;prediction=k} };if(prediction.toLong()==row.target)correct++} }
                } }
            }
        }
        currentCoroutineContext().ensureActive();checkTrainingWork()
        val sourceResult=sourceClassification?.result() ?: sourceRegression?.result()
        if(sourceResult!=null) {
            require(sourceResult.loss.isFinite() && sourceResult.loss.toFloat().isFinite() && sourceResult.accuracy.isFinite() && sourceResult.additional.values.all(Double::isFinite))
            val description = if (declaration.optString("scope") == "pre-fl-compatibility")
                "Source-bound diagnostic evaluation" else "Source-bound ORT classification evaluation"
            return EvaluateExecutionResult(rows.size,sourceResult.loss.toFloat(),sourceResult.accuracy.toFloat(),
                description,"accuracy",sourceResult.additional)
        }
        if (regressionMetrics != null) {
            val metrics=regressionMetrics.result();return EvaluateExecutionResult(rows.size,metrics.getValue("mse").toFloat(),
                metrics.getValue("accuracy").toFloat(),"Source-bound ORT regression evaluation","accuracy",metrics.filterKeys { it != "accuracy" && it != "mse" })
        }
        return EvaluateExecutionResult(rows.size,(sum/(if(train.optString("metricReduction")=="mean-of-batch-means") batches else rows.size)).toFloat(),correct.toFloat()/rows.size,"Same-version ORT eval")
    }
}


internal fun genericParameterFingerprint(layout: List<FlowerTensorLayout>): String {
    val canonical=layout.joinToString(prefix="[",postfix="]",separator=",") { row ->
        val elements=row.shape.fold(1L){n,d->n*d}
        "{\"dtype\":\"float32\",\"elements\":$elements,\"name\":${JSONObject.quote(row.name)},\"shape\":[${row.shape.joinToString(",")}] }".replace("] }","]}")
    }
    return java.security.MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
}

internal fun verificationParameterDigest(parameters: FlowerParameters): String {
    val digest=java.security.MessageDigest.getInstance("SHA-256")
    val scratch=java.nio.ByteBuffer.allocate(65536).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    fun flush(){if(scratch.position()>0){digest.update(scratch.array(),0,scratch.position());scratch.clear()}}
    parameters.tensors.forEach { p ->
        require(p.values.all(Float::isFinite))
        flush();digest.update(p.name.toByteArray(Charsets.UTF_8));digest.update(0.toByte())
        p.shape.forEach { d->if(scratch.remaining()<4)flush();scratch.putInt(d) }
        p.values.forEach { v->if(scratch.remaining()<4)flush();scratch.putFloat(v) }
        flush()
    }
    return digest.digest().joinToString(""){"%02x".format(it)}
}

internal fun isGenericRegressionDeclaration(declaration: JSONObject): Boolean =
    declaration.optString("schemaVersion") == "1.2.0" && !declaration.has("scope") &&
        declaration.getJSONObject("model").optString("format") == "fedops.declarative-torch-graph:v1"

/** Versioned, Source-bound metrics: no dataset/task identities or default tolerances. */
internal fun validateGenericRegressionEvaluation(declaration: JSONObject): JSONObject {
    val training=declaration.getJSONObject("training");val target=declaration.getJSONObject("data").getJSONObject("target")
    require(training.getString("loss")=="MSELoss" && training.getString("lossReduction")=="mean")
    require(target.getString("semantic")=="continuous" && target.getString("dtype")=="float32" && !target.has("classes"))
    require(target.getJSONArray("shape").toString()==declaration.getJSONObject("model").getJSONObject("output").getJSONArray("shape").toString())
    val e=training.getJSONObject("evaluationContract")
    require(e.keys().asSequence().toSet()==setOf("schemaVersion","sourcePath","sourceSha256","functionSha256","policy","denominator","primaryMetric","additionalMetrics","absoluteTolerance","relativeTolerance"))
    require(e.getString("schemaVersion")=="1.0.0" && e.getString("policy")=="tensor-error-tolerance-v1" && e.getString("denominator")=="examples")
    require(e.getString("sourcePath")=="federated_task/local_training/training.py" && e.getString("sourceSha256").matches(Regex("[a-f0-9]{64}")) && e.getString("functionSha256").matches(Regex("[a-f0-9]{64}")))
    require(e.getString("primaryMetric")=="accuracy" && e.getJSONArray("additionalMetrics").toString()=="[\"mae\",\"rmse\"]")
    require(listOf("absoluteTolerance","relativeTolerance").all { e.get(it) is Number && e.getDouble(it).isFinite() && e.getDouble(it)>=0 })
    return e
}
internal class RegressionEvaluationAccumulator(private val contract: JSONObject) {
    private var squared=0.0;private var absolute=0.0;private var hits=0L;private var examples=0L
    fun add(prediction: FloatArray,target: FloatArray) {
        require(prediction.isNotEmpty() && prediction.size==target.size && prediction.all(Float::isFinite) && target.all(Float::isFinite))
        examples++
        prediction.indices.forEach { i ->
            // Match Source float32 element arithmetic before double-precision accumulation.
            val error=prediction[i]-target[i];require(error.isFinite())
            squared+=(error*error).toDouble();absolute+=kotlin.math.abs(error).toDouble()
            val tolerance=maxOf(contract.getDouble("absoluteTolerance").toFloat(),kotlin.math.abs(target[i])*contract.getDouble("relativeTolerance").toFloat())
            if(kotlin.math.abs(error)<=tolerance)hits++
        }
    }
    fun result(): Map<String,Double> { require(examples>0);val mse=squared/examples
        return mapOf("mse" to mse,"accuracy" to hits.toDouble()/examples,"mae" to absolute/examples,"rmse" to kotlin.math.sqrt(mse)).also { require(it.values.all(Double::isFinite)) } }
}


/** Validate the server-attested bundle and exact optimizer semantics before JNI. */
internal fun validateGenericRegressionArtifacts(root: File, declaration: JSONObject,
    bundle: JSONObject, mapping: JSONObject) {
    genericRegressionDataBinding(declaration)
    validateGenericRegressionEvaluation(declaration)
    val files=bundle.getJSONArray("files")
    fun verifiedJson(path: String): JSONObject {
        val matches=(0 until files.length()).map { files.getJSONObject(it) }.filter { it.getString("path")==path }
        require(matches.size==1) { "RUNTIME_CONTRACT_MISSING: $path" }
        val expected=matches.single()
        val bytes=File(root,path).readBytes()
        val sha=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(bytes.size.toLong()==expected.getLong("size") && sha==expected.getString("sha256")) {
            "RUNTIME_CONTRACT_HASH_MISMATCH: $path"
        }
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }
    val recorded=verifiedJson("contracts/conversion.json")
    require(tensorContractDigest(recorded)==tensorContractDigest(declaration)) { "RUNTIME_DECLARATION_CHANGED" }
    val input=verifiedJson("contracts/conversion_input.json")
    val source=input.getJSONObject("source")
    val published=bundle.getJSONObject("provenance").getJSONObject("source")
    for(key in listOf("taskId","releaseId","revision","modelVersionId","checkpointSha256",
        "sourceIdentityDigest","sourceInventoryDigest","parameterSignatureFingerprint")) {
        require(source.get(key)==published.get(key)) { "REGRESSION_SOURCE_IDENTITY_MISMATCH: $key" }
    }
    for(key in listOf("model","data","training","runtime")) {
        require(tensorContractDigest(input.getJSONObject(key))==tensorContractDigest(declaration.getJSONObject(key))) {
            "REGRESSION_SOURCE_CONTRACT_MISMATCH: $key"
        }
    }
    val storedMapping=verifiedJson("contracts/training_parameter_mapping.json")
    require(tensorContractDigest(mapping)==tensorContractDigest(storedMapping) &&
        mapping.getString("modelInput")==declaration.getJSONObject("model").getJSONObject("input").getString("name") &&
        mapping.getString("modelOutput")==declaration.getJSONObject("model").getJSONObject("output").getString("name") &&
        mapping.getString("optimizerStatePolicy")=="reset-per-fit-ins" &&
        mapping.getString("order")=="source-parameter-signature") { "TRAINING_GRAPH_INPUT_MAPPING_INVALID" }
    val optimizer=verifiedJson("contracts/optimizer_contract.json")
    val train=declaration.getJSONObject("training")
    val parameters=train.getJSONObject("optimizerParameters")
    require(train.getString("optimizer")=="Adam" && optimizer.getString("optimizer")=="Adam" &&
        optimizer.getString("loss")=="MSELoss" && optimizer.getString("reduction")=="mean" &&
        optimizer.getString("lowering")=="Adam-zero-decay-exact" &&
        optimizer.getString("adamMode")=="pytorch" &&
        optimizer.getString("parameterScope")=="all-trainable" &&
        optimizer.getString("optimizerStatePolicy")=="reset-per-fit-ins" &&
        optimizer.getDouble("weightDecay")==0.0 && parameters.getDouble("weightDecay")==0.0) {
        "REGRESSION_OPTIMIZER_CAPABILITY_MISMATCH"
    }
    require(train.getInt("epochs") in 1..100 && train.getInt("batchSize") in 1..1024)
    val learningRate=train.getDouble("learningRate")
    require(learningRate.isFinite() && learningRate>0 && learningRate==optimizer.getDouble("learningRate")) {
        "REGRESSION_OPTIMIZER_VALUE_MISMATCH"
    }
    val epsilon=parameters.getDouble("epsilon")
    require(epsilon.isFinite() && epsilon>0 && epsilon==optimizer.getDouble("epsilon"))
    val betas=parameters.getJSONArray("betas");val actual=optimizer.getJSONArray("betas")
    require(betas.length()==2 && actual.length()==2 &&
        (0..1).all { betas.getDouble(it).isFinite() && betas.getDouble(it)>=0.0 && betas.getDouble(it)<1.0 &&
            betas.getDouble(it)==actual.getDouble(it) }) { "REGRESSION_OPTIMIZER_BETAS_MISMATCH" }
    require(parameters.isNull("maxGradientNorm")==optimizer.isNull("maxGradientNorm") &&
        (parameters.isNull("maxGradientNorm") || parameters.getDouble("maxGradientNorm")==optimizer.getDouble("maxGradientNorm")))
}


/** Validate Source evaluation semantics separately from execution authorization. */
internal fun validateDerivedSourceEvaluation(root: File, declaration: JSONObject, bundle: JSONObject): JSONObject {
    val schema = declaration.getString("schemaVersion")
    val modelFormat = declaration.getJSONObject("model").getString("format")
    val diagnostic = schema == "1.2.0" && declaration.optString("scope") == "pre-fl-compatibility" &&
        modelFormat == "fedops.main-python-derived:v1"
    val train = declaration.getJSONObject("training")
    val formalClassification = schema == "1.1.0" && !declaration.has("scope") &&
        modelFormat == "fedops.declarative-torch-graph:v1" &&
        train.optString("fitEvaluationPolicy") == "main-python-v1" &&
        train.optString("federatedEvaluationPartition") == "test" &&
        train.optString("loss") == "CrossEntropyLoss" &&
        train.optJSONObject("sourceEvaluation")?.optString("recipe") == "classification-weighted-f1-v1"
    require(diagnostic || formalClassification) { "SOURCE_EVALUATION_SCOPE_INVALID" }
    val files=bundle.getJSONArray("files")
    val entries=(0 until files.length()).map { files.getJSONObject(it) }.filter { it.getString("path")=="contracts/conversion.json" }
    require(entries.size==1) { "SOURCE_EVALUATION_DECLARATION_NOT_BOUND" }
    val bytes=File(root,"contracts/conversion.json").readBytes()
    val sha=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    require(entries.single().getLong("size")==bytes.size.toLong() && entries.single().getString("sha256")==sha &&
        tensorContractDigest(JSONObject(bytes.toString(Charsets.UTF_8)))==tensorContractDigest(declaration)) { "SOURCE_EVALUATION_DECLARATION_HASH_MISMATCH" }
    val target=declaration.getJSONObject("data").getJSONObject("target")
    val e=train.getJSONObject("sourceEvaluation")
    val common=setOf("schemaVersion","sourcePath","sourceSha256","functionAstSha256","outputShape","loss","recipe","lossReduction","primaryMetric","additionalMetrics")
    require(e.getString("schemaVersion")=="1.0.0" && e.getString("sourcePath")=="federated_task/local_training/training.py" &&
        e.getString("sourceSha256").matches(Regex("[a-f0-9]{64}")) && e.getString("functionAstSha256").matches(Regex("[a-f0-9]{64}")) &&
        e.getString("loss")==train.getString("loss") && e.getString("primaryMetric")=="accuracy" &&
        e.getJSONArray("outputShape").toString()==declaration.getJSONObject("model").getJSONObject("output").getJSONArray("shape").toString()) { "SOURCE_EVALUATION_CONTRACT_INVALID" }
    when(e.getString("recipe")) {
        "classification-weighted-f1-v1" -> {
            val classes=e.getInt("classes")
            require(e.keys().asSequence().toSet()==common+"classes" && e.get("classes") is Int && classes in 2..65536 &&
                e.getString("loss")=="CrossEntropyLoss" && e.getString("lossReduction")=="mean-of-batch-means" &&
                e.getJSONArray("additionalMetrics").toString()=="[\"f1_score\"]" && e.getJSONArray("outputShape").toString()=="[$classes]" &&
                target.getString("semantic")=="class-index" && target.getString("dtype")=="int64" && (if (formalClassification) target.getJSONArray("shape").toString() == "[1]"
                  else target.getJSONArray("shape").length() == 0) &&
                target.getJSONArray("classes").length()==classes && (0 until classes).all { target.getJSONArray("classes").get(it)==it }) { "SOURCE_CLASSIFICATION_EVALUATION_INVALID" }
        }
        "scalar-regression-tolerance-v1" -> {
            require(e.keys().asSequence().toSet()==common+setOf("absoluteTolerance","relativeTolerance") &&
                e.getString("loss")=="MSELoss" && e.getString("lossReduction")=="sum-squared-error-per-example" &&
                e.getJSONArray("additionalMetrics").toString()=="[\"mae\",\"rmse\"]" && e.getJSONArray("outputShape").toString()=="[1]" &&
                target.getString("semantic")=="continuous" && target.getString("dtype")=="float32" && target.getJSONArray("shape").toString()=="[1]" &&
                target.getJSONArray("classes").length()==0 && listOf("absoluteTolerance","relativeTolerance").all { e.get(it) is Number && e.getDouble(it) in 0.0..1e12 }) { "SOURCE_REGRESSION_EVALUATION_INVALID" }
        }
        else -> error("SOURCE_EVALUATION_RECIPE_UNSUPPORTED")
    }
    return e
}
