package com.example.llamacppondevice.federated.ecg

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import com.example.llamacppondevice.engine.EcgOrtContract
import com.example.llamacppondevice.engine.GenericOrtFederatedTrainer

import com.example.llamacppondevice.federated.device.AssetDeviceReleaseSource
import com.example.llamacppondevice.federated.device.DeviceReleaseBundle
import com.example.llamacppondevice.federated.device.DeviceReleaseSource

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensorLayout

import com.example.llamacppondevice.federated.runtime.EvaluateExecutionResult
import com.example.llamacppondevice.federated.runtime.FederatedTrainingRuntime
import com.example.llamacppondevice.federated.runtime.FitConfig
import com.example.llamacppondevice.federated.runtime.FitExecutionResult

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


/**
 * Artifact-driven ECG implementation of FederatedTrainingRuntime.
 *
 * IMPORTANT:
 *
 * The public runtime interface and all FedOps Server / Flower transport
 * behavior remain unchanged.
 *
 * What changed:
 *
 * 1. FIT_INS tensor order / names / shapes now come from the converted
 *    Device Release:
 *
 *       contracts/parameter_contract.json
 *
 * 2. ECG input / label contract now comes from:
 *
 *       contracts/data_contract.json
 *
 * 3. Release identity and runtime selection come from:
 *
 *       metadata/DeviceTaskManifest.json
 *
 * 4. The current proven ECG numerical training implementation is retained as
 *    the compatibility backend:
 *
 *       EcgFullModelLocalTrainer
 *
 * This is intentional because the current converted Release contains
 * inference_model.onnx only. An inference ONNX graph cannot perform backward
 * propagation / optimizer.step().
 *
 * Therefore this class moves the runtime CONTROL + CONTRACT source to the
 * converted files now, while preserving the existing full-model ECG training
 * engine until Agent Studio exports real ORT Training artifacts.
 *
 * Server contract remains:
 *
 * FIT_INS
 *   ↓
 * Artifact parameter contract
 *   ↓
 * EcgFullModelLocalTrainer
 *   ↓
 * Artifact parameter validation
 *   ↓
 * FIT_RES
 */
class EcgTrainingRuntime(

    context: Context,
    private val sourceDirectory: File? = null,
    private val checkLocalSession: (() -> Unit)? = null,
    private val requireSourceExecution: (suspend () -> Unit)? = null,

    private val expectedRuntimeKey: String,
    private val expectedReleaseRevision: Int? = null,

    /**
     * Returns the currently prepared HealthCollector ECG dataset URI.
     */
    private val datasetUriProvider:
        () -> String,

    /**
     * Existing progress callback; kept unchanged.
     */
    private val onProgress:
        (String) -> Unit = {},

    /**
     * Optional Release source override.
     *
     * Current manual POC:
     *
     * AssetDeviceReleaseSource
     *
     * Future production:
     *
     * Registry downloader
     *   -> filesDir/device_releases/...
     *   -> FileDeviceReleaseSource
     *
     * No Server/port/API change is needed.
     */
    private val deviceReleaseSourceProvider:
        (() -> DeviceReleaseSource)? =
        null

) : FederatedTrainingRuntime {


    companion object {

        private const val TAG =
            "EcgTrainingRuntime"

        private const val EXPECTED_BACKEND =
            "existing-ecg-kotlin-full-model"
    }


    private val appContext =
        context.applicationContext


    private val extractor =
        EcgTrainingExtractor(
            appContext
        )


    private val trainer =
        EcgFullModelLocalTrainer(
            appContext
        )


    /**
     * Lazy loading prevents an app-start crash when the user has not yet
     * copied/downloaded a Device Release.
     *
     * The Release becomes mandatory when FL actually asks this runtime for
     * parameterLayout / fit / evaluate.
     */
    private val deviceRelease:
            DeviceReleaseBundle
        by lazy(
            LazyThreadSafetyMode.SYNCHRONIZED
        ) {

            val source =
                deviceReleaseSourceProvider
                    ?.invoke()
                    ?: AssetDeviceReleaseSource(
                        context =
                            appContext,

                        root =
                            DeviceReleaseBundle
                                .DEFAULT_ECG_ASSET_ROOT
                    )


            val release =
                DeviceReleaseBundle.load(
                    source
                )


            release.requireCurrentEcgCompatibility(expectedRuntimeKey)
            if (expectedReleaseRevision != null) {
                require(release.releaseRevision == expectedReleaseRevision) {
                    "Device Release revision mismatch: expected=$expectedReleaseRevision, " +
                        "actual=${release.releaseRevision}"
                }
            }


            /*
             * Transitional bridge:
             *
             * The converted JSON is now the authoritative wire-layout source,
             * but the current ECG math backend still has named fields that were
             * written for the proven legacy contract.
             *
             * Refuse to train if a future Release changes the architecture.
             */
            release
                .parameterContract
                .requireCompatibleWithLegacyLayout(
                    EcgParameterContract.layout
                )


            require(
                release
                    .federatedTrainingBackend ==
                    EXPECTED_BACKEND
            ) {
                "This ECG compatibility runtime cannot execute backend=" +
                    release.federatedTrainingBackend +
                    ". Expected=$EXPECTED_BACKEND"
            }


            Log.i(
                TAG,
                "Artifact-driven ECG Release ready: " +
                    "source=${release.sourceDescription}, " +
                    "release=${release.releaseRevision}, " +
                    "fingerprint=${release.parameterContract.fingerprint}"
            )


            release
        }


    // =================================================
    // Parameter Contract
    // =================================================

    /**
     * IMPORTANT:
     *
     * FedOpsClientManager uses this layout to decode FIT_INS tensors.
     *
     * It now comes from parameter_contract.json, not from a hard-coded ECG
     * layout in the manager/runtime.
     */
    override val parameterLayout:
            List<FlowerTensorLayout>
        get() = sourceDirectory?.let { EcgOrtContract.load(it).layout }
            ?: deviceRelease.parameterContract.layout


    override fun validate(
        parameters: FlowerParameters
    ) {
        sourceDirectory?.let { EcgOrtContract.load(it).validate(parameters); return }

        deviceRelease
            .parameterContract
            .validate(
                parameters
            )
    }


    // =================================================
    // FIT
    // =================================================

    private suspend fun checkTrainingWork() {
        val instruction = kotlinx.coroutines.currentCoroutineContext()[com.example.llamacppondevice.federated.runtime.FlowerTrainingInstruction]
        if (instruction == null || checkLocalSession == null) authorizeExecution() else {
            instruction.checkActive()
            checkLocalSession.invoke()
        }
    }

    override suspend fun authorizeExecution() {
        checkNotNull(requireSourceExecution) { "Source execution gate is required" }.invoke()
    }

    override suspend fun fit(
        parameters: FlowerParameters,
        config: FitConfig
    ): FitExecutionResult {
        sourceDirectory?.let { directory ->
            checkTrainingWork()
            val payload = extractor.extract(Uri.parse(datasetUriProvider().trim()))
            return withContext(Dispatchers.Default) {
                GenericOrtFederatedTrainer.fitEcg(directory, payload, parameters, config, ::checkTrainingWork, onProgress)
            }
        }

        val release =
            deviceRelease


        // ---------------------------------------------
        // 1. Validate FIT_INS against converted contract
        // ---------------------------------------------

        validate(
            parameters
        )


        // ---------------------------------------------
        // 2. Resolve current local dataset
        // ---------------------------------------------

        val uriString =
            datasetUriProvider()
                .trim()


        require(
            uriString.isNotBlank()
        ) {
            "Prepare ECG Dataset before starting federated training"
        }


        onProgress(
            "Device Release v${release.releaseRevision} · " +
                "contract=${release.parameterContract.fingerprint.take(12)}…"
        )


        onProgress(
            "FIT_INS received · reading ECG dataset"
        )


        // ---------------------------------------------
        // 3. Read HealthCollector dataset
        //
        // EcgTrainingExtractor remains the ECG-specific
        // local-data adapter.
        // ---------------------------------------------

        val payload =
            extractor.extract(
                Uri.parse(
                    uriString
                )
            )


        require(
            payload.classes.size ==
                release.dataContract.classes.size
        ) {
            "ECG local dataset class count does not match Device Release: " +
                "dataset=${payload.classes.size}, " +
                "release=${release.dataContract.classes.size}"
        }


        onProgress(
            "ECG dataset ready · " +
                "${payload.sampleCount} samples"
        )


        // ---------------------------------------------
        // 4. Training configuration
        //
        // Server FIT_INS remains authoritative for the
        // current campaign. Device Release values are
        // metadata/defaults and are NOT allowed to
        // override server instructions.
        // ---------------------------------------------

        val effectiveEpochs =
            config.localEpochs


        val effectiveBatchSize =
            config.batchSize


        val effectiveLearningRate =
            config.learningRate


        Log.i(
            TAG,
            "Training config: " +
                "server epochs=$effectiveEpochs, " +
                "batchSize=$effectiveBatchSize, " +
                "learningRate=$effectiveLearningRate; " +
                "release defaults=" +
                "epochs=${release.trainingContract.epochs}, " +
                "batchSize=${release.trainingContract.batchSize}, " +
                "learningRate=${release.trainingContract.learningRate}"
        )


        // ---------------------------------------------
        // 5. Current ECG training backend
        //
        // The runtime is now Release-driven for:
        //
        // - runtime identity
        // - parameter layout
        // - parameter validation
        // - data contract
        // - training metadata
        //
        // Actual backprop remains in the already-proven
        // EcgFullModelLocalTrainer because the current
        // generated artifact is inference-only ONNX.
        // ---------------------------------------------

        val result =
            withContext(
                Dispatchers.Default
            ) {

                trainer.train(
                    payload =
                        payload,

                    initialParameters =
                        parameters,

                    epochs =
                        effectiveEpochs,

                    batchSize =
                        effectiveBatchSize,

                    learningRate =
                        effectiveLearningRate,

                    onProgress = {
                            progress ->

                        onProgress(
                            progress
                        )
                    }
                )
            }


        // ---------------------------------------------
        // 6. Validate FIT_RES using converted contract
        // ---------------------------------------------

        validate(
            result.updatedParameters
        )


        onProgress(
            "Artifact-driven ECG local training complete · " +
                "loss=${result.initialLoss} -> ${result.finalLoss}"
        )


        // ---------------------------------------------
        // 7. Runtime-neutral result
        //
        // FedOpsClientManager continues building the
        // same FIT_RES as before.
        // ---------------------------------------------

        return FitExecutionResult(
            parameters =
                result.updatedParameters,

            numExamples =
                result.sampleCount,

            loss =
                result.finalLoss,

            accuracy =
                result.finalAccuracy,

            message =
                "Device Release v${release.releaseRevision} · " +
                    result.message
        )
    }


    // =================================================
    // EVALUATE
    // =================================================

    override suspend fun evaluate(
        parameters: FlowerParameters
    ): EvaluateExecutionResult {
        sourceDirectory?.let { directory ->
            checkTrainingWork()
            val payload = extractor.extract(Uri.parse(datasetUriProvider().trim()))
            return withContext(Dispatchers.Default) {
                GenericOrtFederatedTrainer.evaluateEcg(directory, payload, parameters, ::checkTrainingWork)
            }
        }

        val release =
            deviceRelease


        validate(
            parameters
        )


        val uriString =
            datasetUriProvider()
                .trim()


        require(
            uriString.isNotBlank()
        ) {
            "Prepare ECG Dataset before evaluation"
        }


        val payload =
            extractor.extract(
                Uri.parse(
                    uriString
                )
            )


        val metrics =
            withContext(
                Dispatchers.Default
            ) {

                trainer.evaluate(
                    payload =
                        payload,

                    initialParameters =
                        parameters
                )
            }


        return EvaluateExecutionResult(
            numExamples =
                payload.sampleCount,

            loss =
                metrics.loss,

            accuracy =
                metrics.accuracy,

            message =
                "Device Release v${release.releaseRevision} · " +
                    "ECG local evaluation complete"
        )
    }
}
