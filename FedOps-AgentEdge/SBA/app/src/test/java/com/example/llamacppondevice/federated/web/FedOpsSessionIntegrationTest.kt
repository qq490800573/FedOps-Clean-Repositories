package com.example.llamacppondevice.federated.web

import com.example.llamacppondevice.federated.task.FedOpsTaskRepository
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Real HTTP sockets, formal auth/check sequence, no production accounts or endpoints. */
class FedOpsSessionIntegrationTest {
    private lateinit var server: TestHttpEndpoint
    private val executor = Executors.newCachedThreadPool()
    private lateinit var profile: FedOpsServerProfile
    private val paths = Collections.synchronizedList(mutableListOf<String>())
    private val receivedCookies = Collections.synchronizedList(mutableListOf<String>())
    private val loginRequests = Collections.synchronizedList(mutableListOf<Triple<String,String,String>>())
    private var loginCode = 200
    private var checkCode = 200
    private var taskCode = 200
    private var redirect = false
    private var timeout = false
    private var specialCookies = false
    private var slow = false
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    @Before fun start() {
        val address = Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { Collections.list(it.inetAddresses) }
            .first { isPrivateLanIpv4(it.hostAddress.orEmpty()) }.hostAddress
        server = TestHttpEndpoint.create(InetSocketAddress("0.0.0.0", 0), 0)
        server.executor = executor
        server.createContext("/fedops/api/") { exchange ->
            val path = exchange.requestURI.path
            paths.add(path)
            receivedCookies.add(exchange.requestHeaders.getFirst("Cookie").orEmpty())
            if (timeout) Thread.sleep(17_000)
            if (slow) { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
            var code = 200
            var body = "{}"
            when {
                path.endsWith("/login") -> {
                    loginRequests.add(Triple(exchange.requestMethod,exchange.requestHeaders.getFirst("Content-Type").orEmpty(),exchange.requestBody.readBytes().toString(Charsets.UTF_8)))
                    code = loginCode
                    if (code == 200) {
                        exchange.responseHeaders.add("Set-Cookie", "access_token=test-only; Path=/fedops; HttpOnly; SameSite=Lax")
                        if (specialCookies) {
                            exchange.responseHeaders.add("Set-Cookie", "secure-only=test-only; Path=/fedops; Secure")
                            exchange.responseHeaders.add("Set-Cookie", "wrong-domain=test-only; Domain=other.example; Path=/fedops")
                            exchange.responseHeaders.add("Set-Cookie", "wrong-path=test-only; Path=/private")
                        }
                    }
                }
                path.endsWith("/check") -> { code = checkCode; body = """{"user":{"_id":"test-user","username":"tester"}}""" }
                path.endsWith("/participation-manifest") -> { body = """{"schemaVersion":1,"task":{"taskId":"task-a","runtimeKey":"ecg_classification","title":"Task A"}}""" }
                path.endsWith("/tasks") -> { code = taskCode; body = """[{"_id":"task-a","title":"Task A"}]""" }
            }
            if (redirect) { code = 302; exchange.responseHeaders.add("Location", "http://127.0.0.1:1/stolen") }
            val bytes = body.toByteArray()
            try { exchange.sendResponseHeaders(code, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) } }
            finally { exchange.close() }
        }
        server.start()
        profile = FedOpsServerProfile("local", "local", "http://$address:${server.address.port}/fedops",
            ServerEnvironment.LOCAL, TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
    }
    @After fun stop() { release.countDown(); server.stop(0); executor.shutdownNow() }
    @Test fun loginCheckTasksAndLogoutUseSameSession() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        val auth = FedOpsWebAuthClient(api)
        assertEquals("test-user", auth.login("tester", "test-only").userId)
        assertEquals(listOf("/fedops/api/auth/login", "/fedops/api/auth/check"), paths.toList())
        assertTrue(receivedCookies[1].contains("access_token=test-only"))
        assertEquals("task-a", FedOpsTaskRepository(api).getOwnedTasks().single().registryTaskId)
        assertEquals("task-a", FedOpsTaskRepository(api).getParticipationManifest("task-a").registryTaskId)
        assertEquals("/fedops/api/task-releases/tasks/task-a/participation-manifest", paths.last())
        auth.logout()
        assertFalse(api.hasSessionCookies())
        assertEquals("/fedops/api/auth/logout", paths.last())
    }
    @Test fun failedLoginAndPostLoginCheckNeverAuthenticate() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        val auth = FedOpsWebAuthClient(api)
        loginCode = 401
        try { auth.login("tester", "invalid"); fail() } catch (e: FedOpsApiException) { assertEquals(401, e.statusCode) }
        assertEquals(1, paths.size)
        loginCode = 200; checkCode = 401
        try { auth.login("tester", "test-only"); fail() } catch (e: FedOpsApiException) { assertEquals(401, e.statusCode) }
        assertFalse(api.hasSessionCookies())
    }
    @Test fun mainLocalCustomAndUsbSelectionsDiscardCookies() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        FedOpsWebAuthClient(api).login("tester", "test-only")
        assertTrue(api.hasSessionCookies())
        for (next in listOf(FedOpsServerProfile.MAIN, profile.copy(serverId = "custom", environment = ServerEnvironment.CUSTOM),
            FedOpsServerProfile.debugUsb(true), profile)) {
            api.selectProfile(next)
            assertEquals(next, api.selectedProfile)
            assertFalse(api.hasSessionCookies())
        }
        api.get("/fedops/api/auth/check")
        assertEquals("", receivedCookies.last())
    }
    @Test fun statusErrorsAndSessionExpiryPropagate() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        for (code in listOf(401, 403, 404, 500)) {
            taskCode = code
            try { FedOpsTaskRepository(api).getOwnedTasks(); fail() } catch (e: FedOpsApiException) { assertEquals(code, e.statusCode) }
        }
        checkCode = 401
        try { FedOpsWebAuthClient(api).checkSession(); fail() } catch (e: FedOpsApiException) { assertEquals(401, e.statusCode) }
    }
    @Test fun redirectsNeverForwardCookies() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        redirect = true
        assertEquals(302, api.get("/fedops/api/auth/check").code)
        assertEquals(1, paths.size)
    }
    @Test fun serverSwitchCancelsOldRequestAndRejectsItsResponse() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        slow = true
        val pending = async(Dispatchers.IO) { api.get("/fedops/api/auth/check") }
        assertTrue(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) })
        api.selectProfile(FedOpsServerProfile.MAIN)
        release.countDown()
        try { pending.await(); fail("Old response accepted") } catch (_: CancellationException) { }
        assertFalse(api.hasSessionCookies())
    }
    @Test fun coroutineCancellationCancelsTransport() = runBlocking {
        val api = FedOpsWebApiClient(profile, true)
        slow = true
        val pending = launch(Dispatchers.IO) { api.get("/fedops/api/auth/check") }
        assertTrue(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) })
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
    }
    @Test fun secureDomainAndPathCookieRulesAreEnforced() = runBlocking {
        specialCookies = true
        val api = FedOpsWebApiClient(profile, true)
        FedOpsWebAuthClient(api).login("tester", "test-only")
        val cookie = receivedCookies.last()
        assertTrue(cookie.contains("access_token=test-only"))
        assertFalse(cookie.contains("secure-only"))
        assertFalse(cookie.contains("wrong-domain"))
        assertFalse(cookie.contains("wrong-path"))
    }
    @Test fun networkReadTimeoutIsReported() = runBlocking {
        timeout = true
        val api = FedOpsWebApiClient(profile, true)
        try { api.get("/fedops/api/auth/check"); fail() }
        catch (error: java.net.SocketTimeoutException) { assertEquals("Connection timeout", fedOpsConnectionMessage(error)) }
    }
    @Test fun tlsHandshakeFailureIsNeverDowngradedToHttp() = runBlocking {
        // Deliberately untrusted test server certificate. No client trust override.
        val keys = java.security.KeyStore.getInstance("PKCS12")
        val temporary = java.nio.file.Files.createTempDirectory("fedops-test-tls-").toFile()
        val store = java.io.File(temporary, "untrusted.p12")
        val password = java.util.UUID.randomUUID().toString()
        val executable = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
        val keytool = java.io.File(System.getProperty("java.home"), "bin/$executable").absolutePath
        try {
            val process = ProcessBuilder(keytool, "-genkeypair", "-alias", "test-only", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "1", "-dname", "CN=localhost",
                "-storetype", "PKCS12", "-keystore", store.absolutePath,
                "-storepass", password, "-keypass", password, "-noprompt")
                .redirectErrorStream(true).start()
            val diagnostic = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { "Temporary TLS fixture generation failed: $diagnostic" }
            store.inputStream().use { keys.load(it, password.toCharArray()) }
        } finally { temporary.deleteRecursively() }
        val managers = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm())
        managers.init(keys, password.toCharArray())
        val context = javax.net.ssl.SSLContext.getInstance("TLS")
        context.init(managers.keyManagers, null, null)
        val tls = context.serverSocketFactory.createServerSocket(0)
        val peer = executor.submit {
            runCatching { (tls.accept() as javax.net.ssl.SSLSocket).use { it.startHandshake() } }
        }
        try {
            val secure = profile.copy(canonicalBaseUrl = profile.canonicalBaseUrl.replace("http:", "https:")
                .replace(":${server.address.port}/", ":${tls.localPort}/"), transportSecurityPolicy = TransportSecurityPolicy.HTTPS_ONLY)
            val api = FedOpsWebApiClient(secure, true)
            try { api.get("/fedops/api/auth/check"); fail() }
            catch (error: javax.net.ssl.SSLException) { assertEquals("TLS certificate error", fedOpsConnectionMessage(error)) }
            assertTrue(paths.isEmpty())
        } finally { tls.close(); peer.cancel(true) }
    }

    @Test fun loginPreservesPasswordCharactersAndNormalizesOnlyUsername() = runBlocking {
        val api=FedOpsWebApiClient(profile,true)
        val passwords=listOf("  Spaces !  ", "quote\"slash\\中文", "line\nbreak\tend")
        for(password in passwords) {
            FedOpsWebAuthClient(api).login("  tester  ",password)
            val (method,contentType,raw)=loginRequests.last()
            val body=org.json.JSONObject(raw)
            assertEquals("POST",method)
            assertTrue(contentType.startsWith("application/json"))
            assertEquals("tester",body.getString("username"))
            assertEquals(password,body.getString("password"))
            assertEquals(2,body.length())
            assertTrue(api.hasSessionCookies())
            assertEquals("/fedops/api/auth/check",paths.last())
        }
    }

    @Test fun loginStatusAndSessionStatusRemainDistinctAndDiagnosticsAreRedacted() = runBlocking {
        val api=FedOpsWebApiClient(profile,true)
        val logs=mutableListOf<String>()
        val auth=FedOpsWebAuthClient(api){logs.add(it)}
        for(code in listOf(401,403,400,422,500)) {
            loginCode=code
            try { auth.login("tester","test-only");fail() } catch(e:FedOpsApiException) {
                assertEquals(code,e.statusCode);assertEquals("LOGIN",e.authStage)
                val text=fedOpsConnectionMessage(e,true)
                assertTrue(text.contains(code.toString()))
                if(code!=401)assertFalse(text.contains("Credentials rejected"))
            }
            assertFalse(api.hasSessionCookies())
        }
        loginCode=200;checkCode=401
        try {auth.login("tester","test-only");fail()}catch(e:FedOpsApiException){
            assertEquals("SESSION_CHECK",e.authStage)
            assertTrue(fedOpsConnectionMessage(e,true).contains("Session verification failed"))
        }
        assertTrue(logs.any{it.contains("stage=LOGIN")&&it.contains("httpStatus=401")})
        assertTrue(logs.any{it.contains("stage=SESSION_CHECK")&&it.contains("httpStatus=401")})
        assertFalse(logs.any{it.contains("test-only")||it.contains("tester")||it.contains("Cookie")||it.contains("Authorization")})
    }

}
