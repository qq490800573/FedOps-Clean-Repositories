package com.example.llamacppondevice.federated.device

import com.example.llamacppondevice.federated.web.*
import com.example.llamacppondevice.federated.device.status.*
import com.google.gson.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.Executors

/** Actual App HTTP clients/installer against isolated server responses, never real approval or ORT evidence. */
class DeviceLifecycleHttpTest {
 private class Fixture:java.io.Closeable {
  val worker=Executors.newCachedThreadPool()
  val server=TestHttpEndpoint.create(InetSocketAddress("127.0.0.1",0),0)
  val root=Files.createTempDirectory("d7-lifecycle-http").toFile()
  val m=JsonParser.parseString(javaClass.getResource("/device-download-request.json")!!.readText()).asJsonObject
  val calls=mutableListOf<String>();var mode="reported";var failReceipt=false;var wrongReceipt=false;var wrongCheck=false;var expired=false;var failReport=false
  var downloads=0;val task=m.get("taskId").asString;val account=m.get("recipientAccountId").asString
  val installation=DeviceInstallationIdentity(java.io.File(root,"identity")).getOrCreate()
  val device=DeviceInstallationIdentity.deviceId("local",task,account,installation)
  val request=m.get("requestId").asString;val scope=SourceDeliveryScope(m.get("serverId").asString,account,task,device)
  val api:FedOpsWebApiClient;val client:DeviceDownloadRequestClient
  fun hash(o:JsonObject)=MessageDigest.getInstance("SHA-256").digest(SourceDeliveryManifest.canonical(o).toByteArray()).joinToString(""){"%02x".format(it)}
  fun presenceRow()=JsonObject().apply {
   addProperty("deviceId",device);addProperty("serverId","local");addProperty("taskId",task);addProperty("accountId",account)
   addProperty("registrationStatus","registered");addProperty("deviceCertification","not-certified");addProperty("executionAuthorized",false)
  }
  init {
   val old=m.get("deliveryReleaseId").asString;m.addProperty("deviceId",device)
   val binding=JsonObject();for(k in listOf("artifactSetId","artifactSetManifestSha256","releaseId","snapshotDigest","sourceIdentityDigest","runtimeProfile","serverId","taskId","sourceAccountKey","revision","requestId","requestAttempt","recipientAccountId","deviceId","grantExpiresAt","runtimeCompatibility"))binding.add(k,m.get(k))
   m.addProperty("bindingSha256",hash(binding));m.addProperty("deliveryReleaseId","device-"+hash(binding))
   m.getAsJsonArray("downloads").forEach{val f=it.asJsonObject;f.addProperty("url",f.get("url").asString.replace(old,m.get("deliveryReleaseId").asString))}
   m.remove("manifestSha256");m.addProperty("manifestSha256",hash(m))
   server.executor=worker
   server.createContext("/fedops/api/"){e->
    val path=e.requestURI.path;calls.add(path.substringAfterLast('/'))
    var code=200
    val body=when {
     path.endsWith("/login")->{e.responseHeaders.add("Set-Cookie","session=fixture; Path=/fedops");"{}"}
     !e.requestHeaders.getFirst("Cookie").orEmpty().contains("session=fixture")->{code=401;"{}"}
     path.endsWith("/auth/check")->"""{"user":{"_id":"$account","username":"fixture"}}"""
     path.endsWith("/devices") && e.requestMethod=="POST"->presenceRow().toString()
     path.endsWith("/devices")->JsonObject().apply{addProperty("serverId","local");addProperty("taskId",task);add("items",JsonArray().apply{add(presenceRow())})}.toString()
     path.endsWith("/presence")->presenceRow().toString()
     path.endsWith("/manifest")->m.toString()
     path.contains("/files/")->{e.responseHeaders.add("Content-Type","application/octet-stream");"source-bound artifact test"}
     path.endsWith("/model-access")->JsonObject().apply{addProperty("taskId",task);addProperty("recipientAccountId",account);addProperty("releaseId",m.get("releaseId").asString);add("items",JsonArray().apply{add(receipt())})}.toString()
     path.endsWith("/installed")->{if(failReceipt){code=503;"{}"}else receipt().toString()}
     path.endsWith("/execution-authorizations") && e.requestMethod=="POST"->{if(failReport){code=503;"{}"}else grant().toString()}
     path.endsWith("/execution-authorizations")->JsonObject().apply{add("items",JsonArray().apply{add(grant())})}.toString()
     path.endsWith("/check")->grant().apply{if(wrongCheck)getAsJsonObject("binding").addProperty("serverId","other-server")}.toString()
     else->{code=404;"{}"}
    }
    val bytes=body.toByteArray();e.sendResponseHeaders(code,bytes.size.toLong());e.responseBody.write(bytes);e.close()
   };server.start()
   api=FedOpsWebApiClient(FedOpsServerProfile("fixture","Fixture","http://127.0.0.1:${server.address.port}/fedops",ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP),true)
   client=DeviceDownloadRequestClient(api,{"1.19.2"},{false})
  }
  fun receipt()=JsonObject().apply {
   addProperty("requestId",request);addProperty("taskId",task);addProperty("accountId",if(wrongReceipt)"foreign" else account);addProperty("deviceId",device)
   add("binding",m.deepCopy());addProperty("status","INSTALLED");addProperty("executionAuthorized",false)
  }
  fun grant()=JsonObject().apply {
   addProperty("executionId","execution-fixture");addProperty("bindingSha256","binding-fixture");addProperty("revision",1)
   addProperty("status",mode);addProperty("scopeValid",true);addProperty("executionAuthorized",mode=="authorized")
   addProperty("deviceCertification",if(mode in listOf("authorized","certified"))"owner-certified" else "not-certified")
   addProperty("expiresAt",Instant.now().plusSeconds(if(expired)-60 else 120).toString())
   add("binding",m.deepCopy().apply{addProperty("deviceId",device);addProperty("participantId",account);add("deliveryBindingSha256",m.get("bindingSha256"))})
  }
  suspend fun login(){
   api.postJson("/fedops/api/auth/login","{}")
   val presence=DevicePresenceClient(java.io.File(root,"identity"),api)
   val caps=com.example.llamacppondevice.viewmodel.DeviceLocalCapabilities(androidApi=37,abis=listOf("arm64-v8a"))
   assertFalse(presence.report(task,account,caps,null,null).get("executionAuthorized").asBoolean)
   assertEquals(device,presence.lookup(task,account,"local")!!.get("deviceId").asString)
   client.list(task,account,device)
   assertEquals(m.get("manifestSha256"),client.manifest(task,account,device,request,"local").get("manifestSha256"))
  }
  suspend fun install()=SourceDeliveryInstaller.install(root,m,scope,{}, {},{file,target->downloads++;api.downloadDeviceArtifact(file.get("url").asString,target,file.get("size").asLong,file.get("sha256").asString,m.get("manifestSha256").asString,device)})
  suspend fun confirm(directory:java.io.File,afterPresence:()->Unit={})=client.confirmInstallation(task,account,device,request,m,
   verifyLocal={SourceDeliveryInstaller.verify(directory,m)},reportPresence={
    val caps=com.example.llamacppondevice.viewmodel.DeviceLocalCapabilities(androidApi=37,abis=listOf("arm64-v8a"))
    DevicePresenceClient(java.io.File(root,"identity"),api).report(task,account,caps,m,device);afterPresence()
   })
  override fun close(){server.stop(0);worker.shutdownNow();root.deleteRecursively()}
 }
 @Test fun realHttpInstallationCannotSkipCertificationOrLiveExecutionCheck()=runBlocking {
  Fixture().use{f->f.login();val dir=f.install();val receipt=f.confirm(dir)
   assertFalse(receipt.get("executionAuthorized").asBoolean)
   val reported=submitExecutionEvidence(f.api,f.m,f.device,JsonObject(),{})
   assertEquals("reported",reported.get("status").asString);assertFalse(reported.get("executionAuthorized").asBoolean)
   assertTrue(f.calls.indexOf("presence")<f.calls.indexOf("installed"))
   for(state in listOf("reported","certified","revoked")) {
    f.mode=state;var rejected=false
    try{checkInstalledExecution(f.api,f.m,f.device,{})}catch(expected:IllegalStateException){rejected=true}
    assertTrue(state,rejected)
   }
   f.mode="authorized";assertTrue(checkInstalledExecution(f.api,f.m,f.device,{}).get("executionAuthorized").asBoolean)
   f.wrongCheck=true;var rejected=false
   try{checkInstalledExecution(f.api,f.m,f.device,{})}catch(expected:IllegalStateException){rejected=true};assertTrue(rejected)
   f.wrongCheck=false;f.expired=true;rejected=false
   try{checkInstalledExecution(f.api,f.m,f.device,{})}catch(expected:IllegalStateException){rejected=true};assertTrue(rejected)
  }
 }
 @Test fun receiptRetryPreservesFilesAndCannotCrossScope()=runBlocking {
  Fixture().use{f->f.login();val dir=f.install();val count=f.downloads;f.failReceipt=true
   var rejected=false;try{f.confirm(dir)}catch(expected:FedOpsApiException){rejected=true};assertTrue(rejected)
   SourceDeliveryInstaller.verify(dir,f.m);f.failReceipt=false;f.confirm(dir);assertEquals(count,f.downloads)
   f.failReport=true;rejected=false
   try{submitExecutionEvidence(f.api,f.m,f.device,JsonObject(),{})}catch(expected:IllegalStateException){rejected=true};assertTrue(rejected)
   f.failReport=false;assertFalse(submitExecutionEvidence(f.api,f.m,f.device,JsonObject(),{}).get("executionAuthorized").asBoolean)
   assertEquals(count,f.downloads)
   f.wrongReceipt=true;rejected=false
   try{f.confirm(dir)}catch(expected:IllegalStateException){rejected=true};assertTrue(rejected)
  }
 }
 @Test fun cancellationProfileSwitchAndCorruptBytesStopBeforeReceipt()=runBlocking {
  for(mode in listOf("profile","cancel","corrupt")) Fixture().use{f->
   f.login();val dir=f.install();if(mode=="corrupt")java.io.File(dir,f.m.getAsJsonArray("downloads")[0].asJsonObject.get("path").asString).writeText("corrupt")
   var rejected=false
   try{f.confirm(dir){if(mode=="profile")f.api.selectProfile(FedOpsServerProfile.MAIN) else if(mode=="cancel")throw CancellationException("fixture cancel")}}
   catch(expected:Exception){rejected=true}
   assertTrue(mode,rejected);assertFalse(f.calls.contains("installed"))
  }
 }
}
