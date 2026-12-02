package com.example.llamacppondevice.federated.web

import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.*
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class FedOpsProfileSwitchRegressionTest {
    @Test fun editingLocalUrlRetiresCookiesBeforeAnyRequestToTheNewEndpoint(): Unit = runBlocking {
        val first = TestHttpEndpoint.create(InetSocketAddress("127.0.0.1", 0), 0)
        val second = TestHttpEndpoint.create(InetSocketAddress("127.0.0.1", 0), 0)
        val worker = Executors.newCachedThreadPool()
        first.executor = worker; second.executor = worker
        val seen = mutableListOf<String>()
        first.createContext("/fedops/api/") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "test-session=isolated-test; Path=/fedops; HttpOnly")
            exchange.sendResponseHeaders(200, 2); exchange.responseBody.write("{}".toByteArray()); exchange.close()
        }
        second.createContext("/fedops/api/") { exchange ->
            seen.add(exchange.requestHeaders.getFirst("Cookie").orEmpty())
            exchange.sendResponseHeaders(200, 2); exchange.responseBody.write("{}".toByteArray()); exchange.close()
        }
        first.start(); second.start()
        try {
            fun profile(port: Int) = FedOpsServerProfile("local", "local", "http://127.0.0.1:$port/fedops",
                ServerEnvironment.LOCAL, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
            val client = FedOpsWebApiClient(profile(first.address.port), true)
            client.get("/fedops/api/auth/check")
            assertTrue(client.hasSessionCookies())
            val old = client.sessionMarker()
            client.selectProfile(profile(second.address.port))
            assertFalse(client.hasSessionCookies())
            try {client.requireSession(old); fail("Old URL session survived profile edit")} catch (_: CancellationException) { }
            client.get("/fedops/api/auth/check")
            assertEquals(listOf(""), seen)
        } finally {first.stop(0); second.stop(0); worker.shutdownNow()}
    }
    private class Cleanup : Executor {
        val tasks = LinkedBlockingQueue<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun drain() {
            val worker = Executors.newSingleThreadExecutor()
            try { while (true) { val task = tasks.poll() ?: break; worker.submit(task).get(5, TimeUnit.SECONDS) } }
            finally { worker.shutdownNow() }
        }
    }
    private val local = FedOpsServerProfile("local", "local", "http://192.168.1.2:30081/fedops",
        ServerEnvironment.LOCAL, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)

    @Test fun bothRoundTripsAndTwentyRapidSwitchesKeepSynchronousIdentity() {
        val cleanup = Cleanup()
        val api = FedOpsWebApiClient(local, true, cleanup)
        val markers = mutableListOf(api.sessionMarker())
        val sequence = listOf(FedOpsServerProfile.MAIN, local, FedOpsServerProfile.MAIN, local, FedOpsServerProfile.MAIN) +
            List(20) { if (it % 2 == 0) local else FedOpsServerProfile.MAIN }
        for (profile in sequence) {
            api.selectProfile(profile)
            assertEquals(profile, api.selectedProfile)
            assertFalse(api.hasSessionCookies())
            markers.forEach { marker ->
                try { api.requireSession(marker); fail("Retired session accepted") } catch (_: CancellationException) { }
            }
            markers.add(api.sessionMarker())
        }
        assertEquals(sequence.size, cleanup.tasks.size)
        val selected = api.sessionMarker()
        cleanup.drain()
        api.requireSession(selected)
    }

    @Test fun defaultCleanupCancelsOffCallerThreadAndInvalidatesImmediately() {
        for (switchProfile in listOf(false, true)) {
            val api = FedOpsWebApiClient(local, true)
            val caller = Thread.currentThread()
            val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            val closed = CountDownLatch(1)
            val closeThread = java.util.concurrent.atomic.AtomicReference<Thread>()
            val call = java.lang.reflect.Proxy.newProxyInstance(okhttp3.Call::class.java.classLoader,
                arrayOf(okhttp3.Call::class.java)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.get(0)
                    "cancel" -> { closeThread.set(Thread.currentThread()); closed.countDown(); null }
                    else -> error("Unexpected call: ${method.name}")
                }
            } as okhttp3.Call
            val field = FedOpsWebApiClient::class.java.getDeclaredField("activeCalls").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val calls = field.get(api) as MutableMap<okhttp3.Call, java.util.concurrent.atomic.AtomicBoolean>
            calls[call] = cancelled
            if (switchProfile) api.selectProfile(FedOpsServerProfile.MAIN) else api.cancelRequests()
            assertTrue(cancelled.get())
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            assertNotSame(caller, closeThread.get())
            assertEquals("fedops-network-cleanup", closeThread.get().name)
        }
    }

    @Test fun lateLoginCannotRepopulateRetiredCookiesOrCrossAccountScope() = runBlocking {
        val address = Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { Collections.list(it.inetAddresses) }
            .first { isPrivateLanIpv4(it.hostAddress.orEmpty()) }.hostAddress
        val server = TestHttpEndpoint.create(InetSocketAddress("0.0.0.0", 0), 0)
        val worker = Executors.newCachedThreadPool()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requestCount = java.util.concurrent.atomic.AtomicInteger()
        val seen = Collections.synchronizedList(mutableListOf<String>())
        server.executor = worker
        server.createContext("/fedops/api/") { exchange ->
            val index = requestCount.incrementAndGet()
            seen.add(exchange.requestHeaders.getFirst("Cookie").orEmpty())
            if (index == 1) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
            exchange.responseHeaders.add("Set-Cookie", "session=account-$index; Path=/fedops; HttpOnly")
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.write("{}".toByteArray())
            exchange.close()
        }
        server.start()
        val profile = local.copy(canonicalBaseUrl = "http://$address:${server.address.port}/fedops")
        val cleanup = Cleanup()
        val api = FedOpsWebApiClient(profile, true, cleanup)
        try {
            val old = async(Dispatchers.IO) { api.postJson("/fedops/api/auth/login", "{}") }
            assertTrue(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) })
            api.selectProfile(FedOpsServerProfile.MAIN)
            api.selectProfile(profile)
            api.postJson("/fedops/api/auth/login", "{}")
            release.countDown()
            try { old.await(); fail("Late response accepted") } catch (_: CancellationException) { }
            api.get("/fedops/api/auth/check")
            assertEquals("", seen[1])
            assertEquals("session=account-2", seen[2])
            cleanup.drain()
            assertTrue(api.hasSessionCookies())
        } finally { release.countDown(); cleanup.drain(); server.stop(0); worker.shutdownNow() }
    }
    @Test fun logoutRetiresImmediatelyAndLateCookiesCannotRestoreAuthority() = runBlocking {
        val server=TestHttpEndpoint.create(InetSocketAddress("127.0.0.1",0),0)
        val workers=Executors.newCachedThreadPool();server.executor=workers
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val cookies=java.util.concurrent.atomic.AtomicReference<String>()
        server.createContext("/fedops/api/"){e->
            if(e.requestURI.path.endsWith("logout")) {
                cookies.set(e.requestHeaders.getFirst("Cookie"));entered.countDown();release.await(5,TimeUnit.SECONDS)
            }
            e.responseHeaders.add("Set-Cookie","session=late; Path=/fedops")
            e.sendResponseHeaders(200,2);e.responseBody.write("{}".toByteArray());e.close()
        };server.start()
        val api=FedOpsWebApiClient(local.copy(canonicalBaseUrl="http://127.0.0.1:${server.address.port}/fedops"),true)
        try {
            api.get("/fedops/api/auth/check");val old=api.sessionMarker()
            val logout=async(Dispatchers.IO){FedOpsWebAuthClient(api).logout()}
            assertTrue(withContext(Dispatchers.IO){entered.await(3,TimeUnit.SECONDS)})
            assertFalse(api.hasSessionCookies())
            assertThrows(CancellationException::class.java){api.requireSession(old)}
            api.selectProfile(FedOpsServerProfile.MAIN);val new=api.sessionMarker()
            release.countDown();logout.await()
            api.requireSession(new);assertFalse(api.hasSessionCookies())
            assertEquals("session=late",cookies.get())
        } finally {release.countDown();server.stop(0);workers.shutdownNow()}
    }
    @Test fun sameProfileAccountChangeAndStaleFailureCannotClearNewSession() {
        val api=FedOpsWebApiClient(local,true)
        val old=api.sessionMarker();val login=api.beginAuthentication()
        assertThrows(CancellationException::class.java){api.requireSession(old)}
        api.clearSessionCookies(old);api.requireSession(login)
        api.clearSessionCookies();assertThrows(CancellationException::class.java){api.requireSession(login)}
    }

    @Test fun staleDeviceClientCannotSendReadsOrWritesToNewProfile() = runBlocking {
        val api=FedOpsWebApiClient(local,true)
        val stale=com.example.llamacppondevice.federated.device.DeviceDownloadRequestClient(api)
        api.selectProfile(FedOpsServerProfile.MAIN)
        val task="a".repeat(24);val device="device-"+"b".repeat(64);val request="download-"+"c".repeat(64)
        val manifest=com.google.gson.JsonObject().apply {add("downloads",com.google.gson.JsonArray());addProperty("manifestSha256","d".repeat(64))}
        suspend fun rejected(block:suspend ()->Unit) {
            try {block();fail("Retired client reached a different server")}
            catch(expected:CancellationException) { }
        }
        rejected{stale.list(task,"account",device)}
        rejected{stale.manifest(task,"account",device,request,"server")}
        rejected{stale.progress(task,device,request,manifest,"DOWNLOADING",0)}
        rejected{stale.installed(task,device,request,manifest)}
    }

}
