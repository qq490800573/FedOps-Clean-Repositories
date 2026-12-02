package com.example.llamacppondevice.federated.web

import com.example.llamacppondevice.federated.fedops.FedOpsHttpClient
import com.example.llamacppondevice.federated.fedops.runtimeFlowerAddress
import com.example.llamacppondevice.federated.fedops.mainRuntimeFlowerAddress
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors

class RuntimeStatusTransportTest {
    @Test fun mainDiscoveryAllowsExplicitDebugRoutingButNeverChangesProductionHost() {
        val profile=FedOpsServerProfile("lan","Local test","http://192.168.1.20:39090/fedops",ServerEnvironment.CUSTOM,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
        assertEquals("192.168.1.20:31234",mainRuntimeFlowerAddress(profile,"172.20.0.8:31234",true))
        assertEquals("172.20.0.8:31234",mainRuntimeFlowerAddress(profile,"172.20.0.8:31234",false))
        assertEquals("runtime.example:31234",mainRuntimeFlowerAddress(FedOpsServerProfile.MAIN,"runtime.example:31234",true))
        assertNull(mainRuntimeFlowerAddress(profile,null,true))
        for(value in listOf("user@runtime:31234","runtime:31234/path","runtime:0","runtime:31234?x=1")) {
            try {mainRuntimeFlowerAddress(profile,value,true);fail("Invalid endpoint accepted")}
            catch(_:IllegalArgumentException){}
        }
    }
    private fun exercise(code: Int = 200, runtimeKey: String = "runtime-current", release: String = "r6", campaignStatus: String = "running",
        test: suspend (FedOpsWebApiClient, FedOpsHttpClient, MutableList<String>, MutableList<String>) -> Unit) = runBlocking {
        val server = TestHttpEndpoint.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = Executors.newCachedThreadPool()
        val paths = mutableListOf<String>(); val cookies = mutableListOf<String>()
        server.executor = pool
        server.createContext("/fedops/api/") { x ->
            val path=x.requestURI.path; paths.add(path);cookies.add(x.requestHeaders.getFirst("Cookie").orEmpty())
            val bootstrap=path.endsWith("/auth/check")
            if(bootstrap) x.responseHeaders.add("Set-Cookie","session=test; Path=/fedops; HttpOnly")
            val body=if(bootstrap) "{}" else if(code!=200) "{\"message\":\"test rejection\"}" else """
              {"schemaVersion":1,"task":{"taskId":"registry-current","runtimeKey":"$runtimeKey"},
               "participation":{"role":"owner","status":"approved"},"release":{"releaseId":"$release","revision":6},
               "globalModel":{"version":0},"campaignRun":{"runId":"new-run","status":"$campaignStatus"},
               "server":{"ready":true,"port":30081,"aggregationServer":"old-lan:30081","campaignRun":{"model_version":0}}}
            """.trimIndent()
            val bytes=body.toByteArray();x.sendResponseHeaders(if(bootstrap)200 else code,bytes.size.toLong());x.responseBody.write(bytes);x.close()
        }
        server.start()
        try {
            val profile=FedOpsServerProfile("test","USB test","http://127.0.0.1:${server.address.port}/fedops",
                ServerEnvironment.CUSTOM,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
            val api=FedOpsWebApiClient(profile,debug=true)
            val runtime=FedOpsHttpClient({"registry-current"},{"r6"},api)
            api.get("/fedops/api/auth/check")
            test(api,runtime,paths,cookies)
        } finally { server.stop(0);pool.shutdownNow() }
    }
    @Test fun usesSelectedOriginSessionAndRegistryIdentity() = exercise { _, runtime, paths, cookies ->
        val status=runtime.getRuntimeStatus("runtime-current","device")
        assertEquals("new-run",status.campaignRunId);assertEquals("running",status.campaignRunStatus)
        assertTrue(status.ready);assertEquals("127.0.0.1:30081",status.flowerAddress)
        assertEquals(0,status.globalModelVersion)
        assertEquals("/fedops/api/task-releases/tasks/registry-current/participation-manifest",paths.last())
        assertTrue(cookies.last().contains("session=test"));assertEquals(2,paths.size)
    }
    @Test fun errorsKeepHttpStatus() {
        for(code in listOf(401,404,500)) exercise(code) { _,runtime,_,_ ->
            try {runtime.getRuntimeStatus("runtime-current","device");fail("HTTP $code accepted")}
            catch(e:FedOpsApiException){assertEquals(code,e.statusCode);assertTrue(e.message!!.contains("HTTP $code"))}
        }
    }
    @Test fun changedRuntimeCannotReuseScope() = exercise(runtimeKey="other-runtime") { _,runtime,_,_ ->
        try {runtime.getRuntimeStatus("runtime-current","device");fail("wrong runtime accepted")}
        catch(e:IllegalStateException){assertTrue(e.message!!.contains("scope changed"))}
    }
    @Test fun changedReleaseCannotReuseScope() = exercise(release="r7") { _,runtime,_,_ ->
        try {runtime.getRuntimeStatus("runtime-current","device");fail("wrong release accepted")}
        catch(e:IllegalStateException){assertTrue(e.message!!.contains("scope changed"))}
    }
    @Test fun historicalReadyPodIsNotJoinableAndDoesNotResolveEndpoint() {
        for(status in listOf("stopped","completed","failed")) exercise(campaignStatus=status) { _,runtime,paths,_ ->
            val r=runtime.getRuntimeStatus("runtime-current","device")
            assertFalse(r.ready);assertNull(r.flowerAddress);assertEquals(2,paths.size)
        }
    }
    @Test fun endpointUsesSelectedServerAndDiscoveredPort() {
        assertEquals("selected.example:31001",runtimeFlowerAddress("https://selected.example/fedops",JSONObject("{\"port\":31001}")))
        assertNull(runtimeFlowerAddress("https://selected.example/fedops",JSONObject("{\"port\":0}")))
    }
    @Test fun onlyCurrentRunningCampaignEnablesJoin() {
        val ready = com.example.llamacppondevice.viewmodel.FederatedLearningUiState(
            taskBoundFromAccount=true, participationApproved=true, runtimeCompatible=true,
            serverReady=true, managerRunning=false, datasetUri="content://real-dataset",
            campaignRunId="new-run", campaignRunStatus="running")
        assertTrue(ready.canStartFl)
        for(status in listOf("stopped","completed","failed","starting"))assertFalse(ready.copy(campaignRunStatus=status).canStartFl)
        assertFalse(ready.copy(campaignRunId=null).canStartFl)
        assertFalse(ready.copy(datasetUri=null).canStartFl)
        assertFalse(ready.copy(serverReady=false).canStartFl)
        assertFalse(ready.copy(managerRunning=true).canStartFl)
        assertFalse(ready.copy(participationApproved=false).canStartFl)
        assertFalse(ready.copy(runtimeCompatible=false).canStartFl)
    }
}
