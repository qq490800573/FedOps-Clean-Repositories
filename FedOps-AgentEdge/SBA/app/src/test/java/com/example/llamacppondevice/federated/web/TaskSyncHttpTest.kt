package com.example.llamacppondevice.federated.web
import com.example.llamacppondevice.federated.task.FedOpsTaskRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
class TaskSyncHttpTest {
 @Test fun ownedApprovedPaginationAndErrorsStayDistinct()=runBlocking {
  val address=Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap{Collections.list(it.inetAddresses)}.first{isPrivateLanIpv4(it.hostAddress.orEmpty())}.hostAddress
  val server=TestHttpEndpoint.create(InetSocketAddress(address,0),0);val executor=java.util.concurrent.Executors.newCachedThreadPool();server.executor=executor;var mode="ok";val pages=mutableListOf<Int>()
  server.createContext("/fedops/api/tasks"){x->
   assertEquals("GET",x.requestMethod);assertTrue(x.requestURI.query.contains("scope=all"));val page=x.requestURI.query.substringAfter("page=").toInt();pages.add(page)
   val status=when(mode){"401"->401;"403"->403;else->200}
   val body=when(mode){"schema"->"{\"unexpected\":true}";"401","403"->"{\"message\":\"Denied\"}";"empty"->"[]";else->if(page==1)"""[{"_id":"aaaaaaaaaaaaaaaaaaaaaaaa","displayName":"Owned","membership":{"role":"owner","status":"owner"}}]""" else """[{"_id":"bbbbbbbbbbbbbbbbbbbbbbbb","displayName":"Joined","membership":{"role":"participant","status":"approved"}}]"""}
   val bytes=body.toByteArray();x.responseHeaders.add("Last-Page",if(mode=="ok")"2" else "1");x.sendResponseHeaders(status,bytes.size.toLong());x.responseBody.use{it.write(bytes)}
  };server.start()
  try{val api=FedOpsWebApiClient(FedOpsServerProfile("local","local","http://$address:${server.address.port}/fedops",ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP),true);val repo=FedOpsTaskRepository(api)
   val rows=repo.getAccessibleTasks();assertEquals(listOf(1,2),pages);assertEquals(listOf("owner","participant"),rows.map{it.membershipRole});assertEquals("approved",rows[1].membershipStatus)
   mode="empty";assertTrue(repo.getAccessibleTasks().isEmpty())
   for(code in listOf("401","403")){mode=code;try{repo.getAccessibleTasks();fail()}catch(e:FedOpsApiException){assertEquals(code.toInt(),e.statusCode)}}
   mode="schema";try{repo.getAccessibleTasks();fail()}catch(_:IllegalStateException){}
  }finally{server.stop(0);executor.shutdownNow()}
 }
}
