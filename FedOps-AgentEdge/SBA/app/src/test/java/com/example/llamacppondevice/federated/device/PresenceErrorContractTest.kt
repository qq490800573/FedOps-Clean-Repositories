package com.example.llamacppondevice.federated.device

import com.example.llamacppondevice.federated.device.status.*
import com.example.llamacppondevice.federated.web.*
import com.example.llamacppondevice.viewmodel.DeviceLocalCapabilities
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors

class PresenceErrorContractTest {
    @Test fun stableErrorsRetainHttpStatusAndUnsafeBodyIsNotShown() {
        for((status,code) in listOf(401 to "DEVICE_LOGIN_REQUIRED",403 to "DELIVERY_DEVICE_GRANT_REQUIRED",
            409 to "DEVICE_INSTALLATION_SOURCE_MISMATCH",409 to "SOURCE_IDENTITY_MISMATCH",403 to "RUNTIME_CAPABILITY_MISMATCH",503 to "ARTIFACT_SOURCE_AUTHORITY_UNAVAILABLE")) {
            val error=presenceFailure(FedOpsWebApiClient.Response(status,"{\"code\":\"$code\"}",emptyMap()),"Device Presence")
            assertEquals(status,error.statusCode)
            assertEquals("Device Presence HTTP $status · $code",error.message)
        }
        for(body in listOf("<html>upstream secret</html>","{\"code\":\"unsafe/token/value\"}","{}")) {
            val error=presenceFailure(FedOpsWebApiClient.Response(503,body,emptyMap()),"Device Presence")
            assertEquals("Device Presence HTTP 503 · DEVICE_PRESENCE_HTTP_503",error.message)
        }
    }

    @Test fun onlineErrorCannotBecomeAFailedLocalHashCheck() {
        assertEquals("true",com.example.llamacppondevice.ui.screens.federated.localBundleObservation(true,true))
        assertEquals("true",com.example.llamacppondevice.ui.screens.federated.localBundleObservation(true,false))
        assertEquals("Not checked",com.example.llamacppondevice.ui.screens.federated.localBundleObservation(false,false))
        assertEquals("false",com.example.llamacppondevice.ui.screens.federated.localBundleObservation(false,true))
    }

    @Test fun actualHttpPresenceFailureKeepsSessionScopeAndLocalFiles()=runBlocking {
        val endpoint=TestHttpEndpoint.create(InetSocketAddress("127.0.0.1",0),0)
        val executor=Executors.newCachedThreadPool()
        val dir=Files.createTempDirectory("presence-contract").toFile()
        val sentinel=java.io.File(dir,"verified-bundle.bin").apply { writeText("unchanged verified bundle") }
        var status=403
        val account="a".repeat(24);val task="b".repeat(24)
        endpoint.executor=executor
        endpoint.createContext("/fedops/api/") { e ->
            val path=e.requestURI.path
            var http=200
            val text=when {
                path.endsWith("/login") -> {e.responseHeaders.add("Set-Cookie","session=isolated; Path=/fedops");"{}"}
                !e.requestHeaders.getFirst("Cookie").orEmpty().contains("session=isolated") -> {http=401;"{\"code\":\"DEVICE_LOGIN_REQUIRED\"}"}
                path.endsWith("/auth/check") -> """{"user":{"_id":"$account","username":"isolated"}}"""
                path.endsWith("/presence") -> {http=status;"{\"code\":\"DELIVERY_DEVICE_GRANT_REQUIRED\"}"}
                else -> {http=404;"{}"}
            }
            val bytes=text.toByteArray();e.sendResponseHeaders(http,bytes.size.toLong())
            e.responseBody.use { it.write(bytes) };e.close()
        }
        endpoint.start()
        try {
            val api=FedOpsWebApiClient(FedOpsServerProfile("test","Test","http://127.0.0.1:${endpoint.address.port}/fedops",
                ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP),true)
            api.postJson("/fedops/api/auth/login","{}")
            val identityDir=java.io.File(dir,"identity")
            val identity=DeviceInstallationIdentity(identityDir).getOrCreate()
            val device=DeviceInstallationIdentity.deviceId("test",task,account,identity)
            val client=DevicePresenceClient(identityDir,api)
            for(http in listOf(401,403,409,503)) {
                status=http
                val error=runCatching { client.report(task,account,DeviceLocalCapabilities(androidApi=37,abis=listOf("arm64-v8a")),null,device) }.exceptionOrNull()
                assertTrue(error is FedOpsApiException)
                assertEquals(http,(error as FedOpsApiException).statusCode)
                assertTrue(error.message!!.contains("DELIVERY_DEVICE_GRANT_REQUIRED"))
                assertEquals("unchanged verified bundle",sentinel.readText())
            }
            api.selectProfile(FedOpsServerProfile.MAIN)
            assertFalse(api.hasSessionCookies())
        } finally { endpoint.stop(0);executor.shutdownNow();dir.deleteRecursively() }
    }
}
