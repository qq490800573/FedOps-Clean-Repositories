package com.example.llamacppondevice.federated.web

import com.example.llamacppondevice.federated.fedops.FedOpsHttpClient
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RuntimeStatusReadOnlyTest {
 @Test fun statusDoesNotCreateSessionOrHeartbeatEvenForReadyVerifiedCampaign()=runBlocking {
  val address=Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap{Collections.list(it.inetAddresses)}.first{isPrivateLanIpv4(it.hostAddress.orEmpty())}.hostAddress
  val server=TestHttpEndpoint.create(InetSocketAddress(address,0),0)
  val calls=java.util.concurrent.CopyOnWriteArrayList<String>()
  val executor=java.util.concurrent.Executors.newCachedThreadPool();server.executor=executor
  server.createContext("/fedops/api/"){exchange->
   assertEquals("observationOnly=true",exchange.requestURI.query)
   calls.add(exchange.requestMethod+" "+exchange.requestURI.path)
   val bytes="""{"schemaVersion":1,"task":{"taskId":"aaaaaaaaaaaaaaaaaaaaaaaa","runtimeKey":"independent-runtime","title":"Synthetic"},"participation":{"status":"approved"},"release":{"releaseId":"release-fixture"},"globalModel":{"version":1},"campaignRun":{"runId":"run-fixture","status":"running"},"server":{"ready":true,"port":31786},"execution":{"protocol":"verified-campaign-v2"}}""".toByteArray()
   exchange.responseHeaders.add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.size.toLong());exchange.responseBody.use{it.write(bytes)}
  }
  server.start()
  try {
   val profile=FedOpsServerProfile("local","Local","http://$address:${server.address.port}/fedops",ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
   val api=FedOpsWebApiClient(profile,true)
   val client=FedOpsHttpClient({"a".repeat(24)},{"release-fixture"},api)
   assertTrue(client.getRuntimeStatus("independent-runtime","synthetic-device").ready)
   assertEquals(listOf("GET /fedops/api/task-releases/tasks/${"a".repeat(24)}/participation-manifest"),calls.toList())
   assertNull(client.currentProtocol())
  } finally {server.stop(0);executor.shutdownNow()}
 }
}
