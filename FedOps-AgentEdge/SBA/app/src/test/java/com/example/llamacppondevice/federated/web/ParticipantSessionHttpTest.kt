package com.example.llamacppondevice.federated.web

import com.example.llamacppondevice.federated.fedops.*
import com.example.llamacppondevice.federated.task.FedOpsTaskRepository
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ParticipantSessionHttpTest {
 @Test fun authenticatedParticipantContractPinsRunAndRetriesSameInstanceAfterLostResponse()=runBlocking {
  val address=Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap{Collections.list(it.inetAddresses)}.first{isPrivateLanIpv4(it.hostAddress.orEmpty())}.hostAddress
  val endpoint=TestHttpEndpoint.create(InetSocketAddress(address,0),0)
  val executor=java.util.concurrent.Executors.newCachedThreadPool();endpoint.executor=executor
  val account="1".repeat(24);val task="a".repeat(24)
  val run=JSONObject().put("runId","run-isolated").put("releaseId","historical-release").put("status","running").put("contractVersion","maincompat-python/1")
   .put("modelVersionId","b".repeat(24)).put("allocationId","allocation-isolated").put("checkpointSha256","c".repeat(64)).put("bundleSha256","d".repeat(64)).put("parameterSignatureFingerprint","e".repeat(64)).put("targetGlobalModelVersion",2)
  val participation=JSONObject().put("schemaVersion",1).put("task",JSONObject().put("taskId",task).put("runtimeKey","independent-runtime"))
   .put("participation",JSONObject().put("status","approved")).put("release",JSONObject().put("releaseId","historical-release"))
   .put("campaignRun",run).put("participantSessionRequired",true).put("server",JSONObject().put("ready",true).put("port",31786))
  val instances=mutableListOf<String>();var loseResponse=true;var wrongScope=false;var wrongPurpose=false
  endpoint.createContext("/fedops/api/"){x->
   var status=200
   val path=x.requestURI.path
   val text=when {
    path.endsWith("/login")-> {x.responseHeaders.add("Set-Cookie","session=isolated; Path=/fedops; HttpOnly");"{}"}
    !x.requestHeaders.getFirst("Cookie").orEmpty().contains("session=isolated")-> {status=401;"Unauthorized"}
    path.endsWith("/auth/check")-> JSONObject().put("_id",account).toString()
    path.endsWith("/participation-manifest")->participation.toString()
    path.endsWith("/participant-sessions")->{
     assertEquals("POST",x.requestMethod)
     val request=JSONObject(x.requestBody.bufferedReader().readText());val instance=request.getString("runtimeInstanceId");instances.add(instance)
     val scope=JSONObject(request.toString());scope.remove("runtimeInstanceId")
     if(wrongScope)scope.put("releaseId","other-release")
     val expiry=Instant.now().plusSeconds(300)
     val claims=JSONObject(scope.toString()).put("purpose","python-participant-telemetry").put("version",1).put("sessionId","session-isolated").put("clientId","client-isolated").put("runtimeInstanceId",instance).put("expiresAt",expiry.toEpochMilli()/1000.0)
     val encoder=Base64.getUrlEncoder().withoutPadding();val body=encoder.encodeToString(claims.toString().toByteArray())
     val mac=Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec("isolated-only-session-key".toByteArray(),"HmacSHA256"))}
     val token=body+"."+encoder.encodeToString(mac.doFinal(body.toByteArray()))
     if(loseResponse){loseResponse=false;status=503;"PARTICIPANT_RESPONSE_LOST"}else JSONObject().put("schemaVersion","1.0.0").put("purpose",if(wrongPurpose)"execution" else "python-participant-telemetry").put("executionAuthorized",false)
      .put("scope",scope).put("runtimeInstanceId",instance).put("sessionId","session-isolated").put("clientId","client-isolated").put("expiresAt",expiry.toString()).put("capability",token).toString()
    }
    else->{status=404;"NOT_FOUND"}
   }
   val bytes=text.toByteArray();x.responseHeaders.add("Content-Type","application/json");x.sendResponseHeaders(status,bytes.size.toLong());x.responseBody.use{it.write(bytes)}
  }
  endpoint.start()
  try {
   val profile=FedOpsServerProfile("local","Local","http://$address:${endpoint.address.port}/fedops",ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
   val api=FedOpsWebApiClient(profile,true);api.postJson("/fedops/api/auth/login","{}")
   val manifest=FedOpsTaskRepository(api).getParticipationManifest(task)
   val identity=ParticipantDeviceIdentity("fixture-authority","device-"+"f".repeat(64))
   val client=ParticipantSessionClient(api)
   try{client.join(manifest,identity);fail("Expected lost response")}catch(e:FedOpsApiException){assertEquals(503,e.statusCode)}
   val receipt=client.join(manifest,identity)
   assertEquals("historical-release",receipt.scope.getString("releaseId"));assertEquals(instances[0],instances[1])
   assertSame(receipt,client.join(manifest,identity));assertEquals(2,instances.size)
   assertFalse(receipt.toString().contains(receipt.telemetryBearer()))
   wrongScope=true
   try{ParticipantSessionClient(api).join(manifest,identity);fail("Wrong Release accepted")}catch(_:IllegalArgumentException){}
   wrongScope=false;wrongPurpose=true
   try{ParticipantSessionClient(api).join(manifest,identity);fail("Wrong purpose accepted")}catch(_:IllegalArgumentException){}
  } finally {endpoint.stop(0);executor.shutdownNow()}
 }
}
