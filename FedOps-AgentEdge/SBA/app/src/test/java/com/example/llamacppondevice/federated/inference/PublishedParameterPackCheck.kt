package com.example.llamacppondevice.federated.inference

import com.example.llamacppondevice.federated.device.PublishedDeviceReleaseRepository
import com.google.gson.JsonParser
import java.io.File

/** Host-only integration diagnostic using a real formally downloaded pack, without a native session. */
object PublishedParameterPackCheck {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 1)
        val root = File(args.single())
        val manifest = JsonParser.parseString(File(root,"installed-manifest.json").readText()).asJsonObject
        PublishedDeviceReleaseRepository.verifyInstalled(root,manifest)
        val files = manifest.getAsJsonArray("downloads").map { it.asJsonObject }
        val mapping = files.filter { it.get("path").asString.endsWith(".json") }.map {
            JsonParser.parseString(File(root,it.get("path").asString).readText()).asJsonObject
        }.single { it.get("mode")?.asString == "explicit-parameter-inputs" }
        val contract = manifest.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract")
        val bridge = ExplicitParameterInputs(mapping,contract.get("parameterSignatureFingerprint").asString)
        bridge.validateModelContract(contract)
        val archive = files.single { it.get("role").asString == "parameters" && it.get("path").asString.endsWith(".npz") }
        val parameters = bridge.fromArchive(File(root,archive.get("path").asString))
        check(parameters.size == contract.getAsJsonArray("parameters").size())
        println("HOST_PARAMETER_PACK_PASS tensors=${parameters.size} elements=${parameters.values.sumOf { it.values.size.toLong() }}; Android native inference NOT EXECUTED")
    }
}
