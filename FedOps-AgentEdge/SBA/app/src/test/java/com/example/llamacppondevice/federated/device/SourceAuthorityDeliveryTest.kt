package com.example.llamacppondevice.federated.device

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceAuthorityDeliveryTest {
    private fun manifests() = JsonParser.parseString(
        checkNotNull(javaClass.getResource("/h11-isolated-authority-manifests.json")).readText()
    ).asJsonArray.map { it.asJsonObject }

    private fun scope(m: JsonObject) = SourceDeliveryScope(
        m.get("serverId").asString, m.get("recipientAccountId").asString,
        m.get("taskId").asString, m.get("deviceId").asString
    )

    private fun resignDigest(m: JsonObject) {
        m.remove("manifestSha256")
        val bytes=SourceDeliveryManifest.canonical(m).toByteArray(Charsets.UTF_8)
        m.addProperty("manifestSha256",MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)})
    }

    @Test fun backendContractsValidateAcrossDistinctModels() {
        val models=manifests()
        assertEquals(3,models.map { it.get("taskId") }.distinct().size)
        assertEquals(3,models.map { it.getAsJsonObject("deviceBundle").getAsJsonObject("modelContract").get("parameters") }.distinct().size)
        for(m in models) {
            SourceDeliveryManifest.validate(m,scope(m))
            SourceDeliveryManifest.validateRuntime(m,"2.1.0","1.19.2")
            assertFalse(m.get("executionAuthorized").asBoolean)
        }
    }

    @Test fun missingOrMismatchedProofCannotBeFixedByRehashing() {
        val original=manifests().first()
        val missing=original.deepCopy().also { it.remove("sourceAuthorityBinding");resignDigest(it) }
        assertThrows(IllegalArgumentException::class.java) { SourceDeliveryManifest.validate(missing,scope(original)) }
        for(key in original.getAsJsonObject("sourceAuthorityBinding").keySet()) {
            val bad=original.deepCopy()
            bad.getAsJsonObject("sourceAuthorityBinding").addProperty(key,"changed")
            resignDigest(bad)
            assertThrows(key,IllegalArgumentException::class.java) { SourceDeliveryManifest.validate(bad,scope(original)) }
        }
        val expired=original.deepCopy()
        expired.addProperty("grantExpiresAt","2000-01-01T00:00:00Z")
        assertThrows(IllegalArgumentException::class.java) { SourceDeliveryManifest.validate(expired,scope(original)) }
        val s=scope(original)
        for(wrong in listOf(SourceDeliveryScope("other",s.recipientAccountId,s.taskId,s.deviceId),
            SourceDeliveryScope(s.serverId,"wrong",s.taskId,s.deviceId),
            SourceDeliveryScope(s.serverId,s.recipientAccountId,"wrong",s.deviceId),
            SourceDeliveryScope(s.serverId,s.recipientAccountId,s.taskId,"wrong"))) {
            assertThrows(IllegalArgumentException::class.java) { SourceDeliveryManifest.validate(original,wrong) }
        }
    }

    @Test fun onlineReadbacksGateBytesAndAtomicCommit()=runBlocking {
        val m=manifests().first()
        for(failAt in listOf(1,2,0)) {
            val root=Files.createTempDirectory("authority-install").toFile()
            var reads=0
            var downloads=0
            try {
                val result=runCatching {
                    SourceDeliveryInstaller.install(root,m,scope(m),{},
                        {if(++reads==failAt)error("Authenticated grant readback failed")},
                        {_,file->downloads++;file.writeText("source-bound artifact test")})
                }
                assertEquals(failAt==0,result.isSuccess)
                if(failAt==1)assertEquals(0,downloads)
                assertEquals(failAt==0,root.walkTopDown().any { it.name=="installed-manifest.json" })
                assertFalse(root.walkTopDown().any { it.name=="active" || it.name.startsWith(".staging-") })
            } finally { root.deleteRecursively() }
        }
    }
}
