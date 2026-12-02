package com.example.llamacppondevice.federated.device

import android.util.Log
import org.json.JSONObject

/**
 * Parsed, validated representation of one converted Device Release.
 *
 * The runtime consumes this abstraction instead of reading hard-coded ECG
 * metadata from Kotlin.
 */
data class DeviceDataContract(

    val inputName: String,

    val inputShape:
        List<String>,

    val inputDtype: String,

    val targetName: String,

    val targetDtype: String,

    val classes:
        List<String>,

    val preprocessing: String
)


data class DeviceTrainingContract(

    val epochs: Int?,

    val batchSize: Int?,

    val learningRate: Float?,

    val optimizer: String?,

    val loss: String?
)


data class DeviceReleaseBundle(

    val sourceDescription: String,

    val schemaVersion: Int,

    val releaseRevision: Int,

    val runtimeKey: String,

    val displayName: String?,

    val federatedTrainingBackend: String,

    val localInferenceBackend: String?,

    val localInferenceArtifact: String?,

    val parameterContract:
        DeviceParameterContract,

    val dataContract:
        DeviceDataContract,

    val trainingContract:
        DeviceTrainingContract

) {

    fun requireCurrentEcgCompatibility(expectedRuntimeKey: String) {
        require(expectedRuntimeKey.isNotBlank()) { "Selected Task runtimeKey is missing" }
        require(runtimeKey == expectedRuntimeKey) {
            "Device Release belongs to another Task: " +
                "expected=$expectedRuntimeKey, actual=$runtimeKey"
        }


        require(
            parameterContract
                .taskRuntimeKey ==
                runtimeKey
        ) {
            "Parameter Contract runtimeKey does not match DeviceTaskManifest"
        }


        require(
            parameterContract.tensorCount ==
                14
        ) {
            "Current ECG compatibility backend requires 14 tensors"
        }


        require(
            dataContract
                .inputDtype
                .equals(
                    "float32",
                    ignoreCase = true
                )
        ) {
            "Current ECG runtime requires float32 input"
        }


        require(
            dataContract
                .inputShape ==
                listOf(
                    "batch",
                    "1",
                    "256"
                )
        ) {
            "Current ECG runtime requires input shape [batch, 1, 256], " +
                "actual=${dataContract.inputShape}"
        }


        require(
            dataContract
                .targetDtype
                .equals(
                    "int64",
                    ignoreCase = true
                )
        ) {
            "Current ECG runtime requires int64 labels"
        }


        require(
            dataContract
                .classes
                .size ==
                5
        ) {
            "Current ECG runtime requires 5 classes"
        }
    }


    companion object {

        private const val TAG =
            "DeviceReleaseBundle"

        const val DEFAULT_ECG_ASSET_ROOT =
            "device_releases/ecgtoolai/release-v4"

        private const val MANIFEST_PATH =
            "metadata/DeviceTaskManifest.json"

        private const val DEFAULT_PARAMETER_CONTRACT =
            "contracts/parameter_contract.json"

        private const val DEFAULT_DATA_CONTRACT =
            "contracts/data_contract.json"

        private const val DEFAULT_TRAINING_CONTRACT =
            "contracts/training_contract.json"


        fun load(
            source:
                DeviceReleaseSource
        ): DeviceReleaseBundle {

            val manifest =
                JSONObject(
                    source.readText(
                        MANIFEST_PATH
                    )
                )


            val task =
                manifest.getJSONObject(
                    "task"
                )


            val contractsParameter =
                manifest
                    .getJSONObject(
                        "parameterContract"
                    )


            val contractsData =
                manifest
                    .getJSONObject(
                        "dataContract"
                    )


            val contractsTraining =
                manifest
                    .getJSONObject(
                        "trainingContract"
                    )


            val parameterPath =
                contractsParameter.optString(
                    "path",
                    DEFAULT_PARAMETER_CONTRACT
                )


            val dataPath =
                contractsData.optString(
                    "path",
                    DEFAULT_DATA_CONTRACT
                )


            val trainingPath =
                contractsTraining.optString(
                    "path",
                    DEFAULT_TRAINING_CONTRACT
                )


            require(
                source.exists(
                    parameterPath
                )
            ) {
                "Converted Device Release is missing $parameterPath"
            }


            require(
                source.exists(
                    dataPath
                )
            ) {
                "Converted Device Release is missing $dataPath"
            }


            require(
                source.exists(
                    trainingPath
                )
            ) {
                "Converted Device Release is missing $trainingPath"
            }


            val parameterContract =
                DeviceParameterContract.parse(
                    source.readText(
                        parameterPath
                    )
                )


            val expectedFingerprint =
                contractsParameter
                    .optString(
                        "fingerprint"
                    )
                    .takeIf {
                        it.isNotBlank()
                    }


            if (
                expectedFingerprint !=
                null
            ) {

                require(
                    expectedFingerprint.equals(
                        parameterContract.fingerprint,
                        ignoreCase = true
                    )
                ) {
                    "DeviceTaskManifest Parameter Contract fingerprint mismatch"
                }
            }


            val dataContract =
                parseDataContract(
                    source.readText(
                        dataPath
                    )
                )


            val trainingContract =
                parseTrainingContract(
                    source.readText(
                        trainingPath
                    )
                )


            val runtimes =
                manifest.getJSONObject(
                    "runtimes"
                )


            val federatedTraining =
                runtimes.getJSONObject(
                    "federatedTraining"
                )


            val localInference =
                runtimes.optJSONObject(
                    "localInference"
                )


            val localArtifact =
                localInference
                    ?.optString(
                        "artifact"
                    )
                    ?.takeIf {
                        it.isNotBlank()
                    }


            if (
                localArtifact !=
                null
            ) {

                require(
                    source.exists(
                        localArtifact
                    )
                ) {
                    "Converted Device Release local artifact is missing: " +
                        localArtifact
                }
            }


            val bundle =
                DeviceReleaseBundle(
                    sourceDescription =
                        source.description,

                    schemaVersion =
                        manifest.getInt(
                            "schemaVersion"
                        ),

                    releaseRevision =
                        manifest.getInt(
                            "releaseRevision"
                        ),

                    runtimeKey =
                        task.getString(
                            "runtimeKey"
                        ),

                    displayName =
                        task.optString(
                            "displayName"
                        )
                            .takeIf {
                                it.isNotBlank()
                            },

                    federatedTrainingBackend =
                        federatedTraining
                            .getString(
                                "backend"
                            ),

                    localInferenceBackend =
                        localInference
                            ?.optString(
                                "backend"
                            )
                            ?.takeIf {
                                it.isNotBlank()
                            },

                    localInferenceArtifact =
                        localArtifact,

                    parameterContract =
                        parameterContract,

                    dataContract =
                        dataContract,

                    trainingContract =
                        trainingContract
                )


            Log.i(
                TAG,
                "Loaded Device Release: " +
                    "source=${bundle.sourceDescription}, " +
                    "release=${bundle.releaseRevision}, " +
                    "runtimeKey=${bundle.runtimeKey}, " +
                    "backend=${bundle.federatedTrainingBackend}, " +
                    "tensors=${bundle.parameterContract.tensorCount}"
            )


            return bundle
        }


        private fun parseDataContract(
            rawJson: String
        ): DeviceDataContract {

            val root =
                JSONObject(
                    rawJson
                )


            val input =
                root.getJSONObject(
                    "input"
                )


            val target =
                root.getJSONObject(
                    "target"
                )


            val shapeJson =
                input.getJSONArray(
                    "shape"
                )


            val shape =
                buildList {

                    for (
                        index in
                        0 until
                        shapeJson.length()
                    ) {

                        add(
                            shapeJson
                                .get(
                                    index
                                )
                                .toString()
                        )
                    }
                }


            val classesJson =
                target.getJSONArray(
                    "classes"
                )


            val classes =
                buildList {

                    for (
                        index in
                        0 until
                        classesJson.length()
                    ) {

                        add(
                            classesJson.getString(
                                index
                            )
                        )
                    }
                }


            return DeviceDataContract(
                inputName =
                    input.getString(
                        "name"
                    ),

                inputShape =
                    shape,

                inputDtype =
                    input.getString(
                        "dtype"
                    ),

                targetName =
                    target.getString(
                        "name"
                    ),

                targetDtype =
                    target.getString(
                        "dtype"
                    ),

                classes =
                    classes,

                preprocessing =
                    root.optString(
                        "preprocessing"
                    )
            )
        }


        private fun parseTrainingContract(
            rawJson: String
        ): DeviceTrainingContract {

            val root =
                JSONObject(
                    rawJson
                )


            return DeviceTrainingContract(
                epochs =
                    root.optInt(
                        "epochs",
                        -1
                    )
                        .takeIf {
                            it >
                                0
                        },

                batchSize =
                    root.optInt(
                        "batchSize",
                        -1
                    )
                        .takeIf {
                            it >
                                0
                        },

                learningRate =
                    root.optDouble(
                        "learningRate",
                        Double.NaN
                    )
                        .takeIf {
                            it.isFinite() &&
                                it >
                                0.0
                        }
                        ?.toFloat(),

                optimizer =
                    root.optString(
                        "optimizer"
                    )
                        .takeIf {
                            it.isNotBlank() &&
                                !it.startsWith(
                                    "UNRESOLVED_"
                                )
                        },

                loss =
                    root.optString(
                        "loss"
                    )
                        .takeIf {
                            it.isNotBlank() &&
                                !it.startsWith(
                                    "UNRESOLVED_"
                                )
                        }
            )
        }
    }
}
