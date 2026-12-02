package com.example.llamacppondevice.federated.web

import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceDeliveryTransportTest {
    @Test fun v2UsesCurrentCookieAndAccountBoundHeaderAndDeletesFailedDownload()=runBlocking {
        val address=Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap{Collections.list(it.inetAddresses)}.first{isPrivateLanIpv4(it.hostAddress.orEmpty())}.hostAddress
        val server=TestHttpEndpoint.create(InetSocketAddress("0.0.0.0",0),0)
        val executor=java.util.concurrent.Executors.newCachedThreadPool();server.executor=executor
        val bytes="isolated v2 bytes".toByteArray();val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        var responseCode=200;var sawHeader=false;var sawCookie=false;var sawDevice=false
        server.createContext("/fedops/api/"){exchange->
            if(exchange.requestURI.path.endsWith("/login")){
                exchange.responseHeaders.add("Set-Cookie","session=isolated; Path=/fedops; HttpOnly");exchange.sendResponseHeaders(200,2);exchange.responseBody.use{it.write("{}".toByteArray())}
            }else{
                sawDevice=exchange.requestHeaders.getFirst("X-FedOps-Device-ID")=="device-"+"d".repeat(64)
                sawHeader=exchange.requestHeaders.getFirst("X-FedOps-Delivery-Manifest-SHA256")=="a".repeat(64)
                sawCookie=exchange.requestHeaders.getFirst("Cookie").orEmpty().contains("session=isolated")
                exchange.responseHeaders.add("Content-Type","application/octet-stream");exchange.sendResponseHeaders(responseCode,bytes.size.toLong());exchange.responseBody.use{it.write(bytes)}
            }
        };server.start()
        val root=Files.createTempDirectory("delivery-http").toFile()
        try{
            val profile=FedOpsServerProfile("local","Local","http://$address:${server.address.port}/fedops",ServerEnvironment.LOCAL,TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
            val api=FedOpsWebApiClient(profile,true);api.postJson("/fedops/api/auth/login","{}")
            val path="/fedops/api/task-releases/tasks/${"b".repeat(24)}/device-delivery/v2/releases/device-${"c".repeat(64)}/files/ZmlsZQ"
            val file=java.io.File(root,"artifact")
            api.downloadDeviceArtifact(path,file,bytes.size.toLong(),digest,"a".repeat(64));assertTrue(sawHeader);assertTrue(sawCookie);assertArrayEquals(bytes,file.readBytes())
            api.downloadDeviceArtifact(path,file,bytes.size.toLong(),digest,"a".repeat(64),"device-"+"d".repeat(64));assertTrue(sawDevice);assertTrue(sawCookie);assertTrue(sawHeader)
            responseCode=401
            var rejected=false;try{api.downloadDeviceArtifact(path,file,bytes.size.toLong(),digest,"a".repeat(64))}catch(e:FedOpsApiException){rejected=e.statusCode==401}
            assertTrue(rejected);assertFalse(file.exists())
            responseCode=200;rejected=false;try{api.downloadDeviceArtifact(path,file,bytes.size.toLong(),"0".repeat(64),"a".repeat(64))}catch(_:Exception){rejected=true}
            assertTrue(rejected);assertFalse(file.exists())
        }finally{server.stop(0);executor.shutdownNow();root.deleteRecursively()}
    }
}
