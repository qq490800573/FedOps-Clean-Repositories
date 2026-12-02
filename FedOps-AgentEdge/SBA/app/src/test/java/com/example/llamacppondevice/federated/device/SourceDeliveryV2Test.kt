package com.example.llamacppondevice.federated.device

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

/** Synthetic manifest emitted by the production Platform v2 service, no real artifact or account. */
class SourceDeliveryV2Test {
    private fun manifest():JsonObject=JsonParser.parseString(javaClass.getResource("/participant-delivery-v2.json")!!.readText()).asJsonObject
    private fun scope(m:JsonObject)=SourceDeliveryScope(m.get("serverId").asString,m.get("recipientAccountId").asString,m.get("taskId").asString)
    private fun rejects(block:()->Unit){try{block();fail("Expected rejection")}catch(e:AssertionError){throw e}catch(_:Exception){}}
    @Test fun backendManifestIsAccepted(){val m=manifest();SourceDeliveryManifest.validate(m,scope(m))}
    @Test fun exactSourceAccountServerAndTaskAreRequired(){val m=manifest();val s=scope(m)
        for(bad in listOf(s.copy(serverId="other"),s.copy(recipientAccountId="0".repeat(24)),s.copy(taskId="0".repeat(24))))rejects{SourceDeliveryManifest.validate(m,bad)}
    }
    @Test fun sourceSnapshotAndArtifactMismatchReject(){for(key in listOf("releaseId","revision","modelVersionId","sourceIdentityDigest","snapshotDigest","artifactSetManifestSha256","manifestSha256")){
        val m=manifest();m.addProperty(key,"changed");rejects{SourceDeliveryManifest.validate(m,scope(m))}
    }}
    @Test fun ownerUrlsAndImplicitExecutionAreRejected(){val m=manifest();val bad=m.deepCopy();bad.getAsJsonArray("downloads")[0].asJsonObject.addProperty("url","/fedops/api/task-releases/tasks/${scope(m).taskId}/platform-artifacts/private/files/x");rejects{SourceDeliveryManifest.validate(bad,scope(m))}
        m.addProperty("executionAuthorized",true);rejects{SourceDeliveryManifest.validate(m,scope(m))}
    }
    @Test fun successfulInstallIsCompleteAtomicAndNeverActivates()=runBlocking {
        val root=Files.createTempDirectory("v2-install").toFile();try{
            val m=manifest();var checks=0;var downloads=0
            suspend fun install()=SourceDeliveryInstaller.install(root,m,scope(m),{checks++},{checks++},{_,file->downloads++;file.writeText("source-bound artifact test")})
            val version=install();assertTrue(File(version,"installed-manifest.json").isFile)
            assertEquals(m.getAsJsonArray("downloads").size(),downloads);assertTrue(checks>downloads)
            assertEquals(version,install());assertEquals(m.getAsJsonArray("downloads").size(),downloads)
            assertFalse(root.walkTopDown().any{it.name=="active"||it.name.startsWith(".staging-")})
        }finally{root.deleteRecursively()}
    }
    @Test fun corruptTruncatedOrInterruptedDownloadCannotCommit()=runBlocking {
        for(mode in listOf("corrupt","truncated","interrupted","session","authorization")){
            val root=Files.createTempDirectory("v2-failure").toFile();val m=manifest();var downloaded=false
            try{
                var rejected=false
                try{SourceDeliveryInstaller.install(root,m,scope(m),{if(mode=="session"&&downloaded)error("Session changed")},
                    {if(mode=="authorization"&&downloaded)error("Grant revoked")},{_,file->downloaded=true
                        if(mode=="interrupted")error("Disconnected")
                        file.writeText(when(mode){"corrupt"->"corrupt";"truncated"->"source";else->"source-bound artifact test"})})
                }catch(_:Exception){rejected=true}
                assertTrue(mode,rejected);assertFalse(root.walkTopDown().any{it.name=="installed-manifest.json"||it.name=="active"||it.name.startsWith(".staging-")})
            }finally{root.deleteRecursively()}
        }
    }
    @Test fun cachedInstallationRechecksAuthorizationAfterHashing()=runBlocking {
        val root=Files.createTempDirectory("v2-cache-auth").toFile();val m=manifest()
        try {
            SourceDeliveryInstaller.install(root,m,scope(m),{},{},{_,file->file.writeText("source-bound artifact test")})
            var checks=0;var rejected=false
            try{SourceDeliveryInstaller.install(root,m,scope(m),{},{checks++;if(checks==2)error("Grant changed")},{_,_->error("Must reuse cache")})}catch(_:Exception){rejected=true}
            assertTrue(rejected);assertEquals(2,checks);assertNotNull(SourceDeliveryInstaller.installed(root,m,scope(m)))
        }finally{root.deleteRecursively()}
    }
    @Test fun legacyValidatorNeverAcceptsV2(){val m=manifest();rejects{PublishedDeviceReleaseRepository.validate(m,scope(m).taskId)}}
}
