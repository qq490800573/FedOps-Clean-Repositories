package com.example.llamacppondevice.federated.web
import com.example.llamacppondevice.federated.device.DeviceDownloadRequestClient
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class AssignedReleaseDownloadHttpTest {
 @Test fun discoveryAndGrantKeepAssignedHistoricalReleaseInsteadOfNewPublished()=runBlocking {
  val address=Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap{Collections.list(it.inetAddresses)}.first{isPrivateLanIpv4(it.hostAddress.orEmpty())}.hostAddress
  val server=TestHttpEndpoint.create(InetSocketAddress(address,0),0);val executor=java.util.concurrent.Executors.newCachedThreadPool();server.executor=executor
  val task="a".repeat(24);val account="b".repeat(24);val device="device-"+"c".repeat(64);var wrong=false;var posted=false
  server.createContext("/fedops/api/"){x->
   val body=if(x.requestMethod=="GET"){
    assertTrue(x.requestURI.query.orEmpty().contains("releaseId=historical-release"))
    JSONObject().put("serverId","authority").put("taskId",task).put("recipientAccountId",account).put("releaseId",if(wrong)"new-published-release" else "historical-release").put("currentPublishedReleaseId","new-published-release").put("items",org.json.JSONArray())
   }else{
    val request=JSONObject(x.requestBody.bufferedReader().readText());assertEquals("historical-release",request.getString("releaseId"));posted=true
    JSONObject().put("taskId",task).put("deviceId",device).put("status","AUTHORIZED").put("binding",JSONObject().put("releaseId","historical-release"))
   }
   val bytes=body.toString().toByteArray();x.responseHeaders.add("Content-Type","application/json");x.sendResponseHeaders(200,bytes.size.toLong());x.responseBody.use{it.write(bytes)}
  };server.start()
  try {
   val profile=FedOpsServerProfile("local","Local","http://$address:${server.address.port}/fedops",ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
   val api=FedOpsWebApiClient(profile,true);val client=DeviceDownloadRequestClient(api,{"1.19.2"},{false})
   assertEquals("historical-release",client.list(task,account,device,"historical-release").get("releaseId").asString)
   assertEquals("AUTHORIZED",client.request(task,device,false,"historical-release").get("status").asString);assertTrue(posted)
   wrong=true;try{client.list(task,account,device,"historical-release");fail("Current Published silently substituted")}catch(_:IllegalStateException){}
  }finally{server.stop(0);executor.shutdownNow()}
 }
}
