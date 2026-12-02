package com.example.llamacppondevice.federated.device

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class PublishedDeviceReleaseTest {
    private val task = "1".repeat(24)
    private fun manifest() = JsonParser.parseString("""{
      "available":true,"releaseId":"release-fixture","artifactSetManifestSha256":"${"e".repeat(64)}","artifactSetId":"fixture_bundle","modelVersionId":"fixture_model","targetPlatform":"android",
      "runtimeProviderId":"fixture-runtime","deviceBundle":{"taskId":"$task","artifactSetId":"fixture_bundle",
      "modelVersionId":"fixture_model","targetPlatform":"android","runtime":{"id":"fixture-runtime"},
      "files":[{"path":"contracts/empty.json","size":0,"sha256":"${"0".repeat(64)}"}]},
      "downloads":[{"path":"contracts/empty.json","size":0,"sha256":"${"0".repeat(64)}","fileId":"safeId",
      "url":"/fedops/api/task-releases/tasks/$task/device-artifacts/fixture_bundle/files/safeId"}]
    }""").asJsonObject
    private fun rejected(change: (com.google.gson.JsonObject) -> Unit) {
        val m = manifest(); change(m)
        try { PublishedDeviceReleaseRepository.validate(m, task); fail("Expected rejection") }
        catch (expected: IllegalStateException) { }
    }
    @Test fun emptyDeclaredFileAccepted() { PublishedDeviceReleaseRepository.validate(manifest(), task) }
    @Test fun identityMismatchRejected() = rejected { it.getAsJsonObject("deviceBundle").addProperty("modelVersionId", "other") }
    @Test fun traversalRejected() = rejected { it.getAsJsonArray("downloads")[0].asJsonObject.addProperty("path", "../outside") }
    @Test fun externalRegistryRejected() = rejected { it.getAsJsonArray("downloads")[0].asJsonObject.addProperty("url", "https://registry.invalid/file") }
    @Test fun checksumMismatchRejected() = rejected { it.getAsJsonArray("downloads")[0].asJsonObject.addProperty("sha256", "f".repeat(64)) }
    @Test fun duplicateFilesRejected() = rejected { it.getAsJsonArray("downloads").add(it.getAsJsonArray("downloads")[0].deepCopy()) }
    @Test fun runtimeMismatchRejected() = rejected { it.addProperty("runtimeProviderId", "other") }
    @Test fun trainingNotAdvertised() { assertEquals(0, DeviceCapabilities.declaration().getAsJsonArray("runtimeProviders").size()) }
    @Test fun concreteLocalProviderDeclaration() {
        val p = LocalRuntimeCapability("android-onnx-explicit-parameter-inference", "1.0.0", setOf("local-inference", "explicit-parameter-inputs"),
            setOf("independently-registered-test-architecture"), setOf("a".repeat(64)), setOf("b".repeat(64), "c".repeat(64)), setOf("d".repeat(64)))
        val payload = DeviceCapabilities.declaration(listOf(p))
        assertEquals("1.0.0", payload.getAsJsonArray("runtimeProviders")[0].asJsonObject.get("version").asString)
        assertFalse(payload.toString().contains("full-model-training"))
    }
    @Test fun runtimeRangeCannotMasqueradeAsConcreteVersion() {
        try {
            LocalRuntimeCapability("test-runtime", ">=1.0.0 <2.0.0", setOf("local-inference"), setOf("test"),setOf("a".repeat(64)),setOf("b".repeat(64)),setOf("c".repeat(64)))
            fail("Runtime version range accepted as version")
        } catch (expected: IllegalArgumentException) { }
    }
    @Test fun inferenceProviderCannotDeclareFullTraining() {
        try {
            LocalRuntimeCapability("android-onnx-explicit-parameter-inference", "1.0.0", setOf("local-inference", "full-model-training"), setOf("test"),setOf("a".repeat(64)),setOf("b".repeat(64)),setOf("c".repeat(64)))
            fail("Inference Runtime declared training")
        } catch (expected: IllegalArgumentException) { }
    }
    @Test fun schemaAllowsOnlyOneRegistrationPerProviderId() {
        val p = LocalRuntimeCapability("test-provider", "1.0.0", setOf("local-inference"),setOf("test"),setOf("a".repeat(64)),setOf("b".repeat(64)),setOf("c".repeat(64)))
        try { DeviceCapabilities.declaration(listOf(p,p.copy(version="1.1.0"))); fail("Duplicate provider ID accepted") } catch (expected: IllegalArgumentException) { }
    }
}
