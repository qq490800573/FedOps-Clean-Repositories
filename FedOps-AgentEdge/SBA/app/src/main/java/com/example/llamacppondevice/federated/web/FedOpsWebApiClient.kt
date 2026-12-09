package com.example.llamacppondevice.federated.web

import com.example.llamacppondevice.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One transport owner for login, auth check, tasks and authenticated downloads.
 * Each selection creates a fresh cookie jar; redirects and implicit USB fallback are forbidden.
 * TLS uses Android's normal trust chain and hostname verification.
 */
class FedOpsWebApiClient(
    initialProfile: FedOpsServerProfile = FedOpsServerProfile.MAIN,
    private val debug: Boolean = BuildConfig.DEBUG,
    private val connectionCleanup: Executor = NETWORK_CLEANUP
) {
    data class Response(val code: Int, val body: String, val headers: Map<String, List<String>>) {
        val isSuccessful get() = code in 200..299
    }
    private class SessionCookies : CookieJar {
        private val cookies = mutableListOf<Cookie>()
        private var retired = false
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (retired) return
            cookies.forEach { incoming ->
                this.cookies.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
                if (incoming.expiresAt > System.currentTimeMillis()) this.cookies.add(incoming)
            }
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
            if (retired) return emptyList()
            cookies.removeAll { it.expiresAt <= System.currentTimeMillis() }
            return cookies.filter { it.matches(url) }
        }
        @Synchronized fun clear() = cookies.clear()
        @Synchronized fun retire() { retired = true; cookies.clear() }
        @Synchronized fun names() = cookies.map { it.name }.distinct()
    }
    private data class Transport(val profile: FedOpsServerProfile, val cookies: SessionCookies, val client: OkHttpClient)
    private fun transport(profile: FedOpsServerProfile): Transport {
        val valid = profile.validated(debug)
        val cookies = SessionCookies()
        val builder = OkHttpClient.Builder().cookieJar(cookies)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false)
        if (valid.environment == ServerEnvironment.DEBUG_USB) {
            // The logical origin preserves Local Clean's Host and cookie Domain semantics.
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname == "fedops.local.test") listOf(InetAddress.getByName("127.0.0.1")) else Dns.SYSTEM.lookup(hostname)
            })
        }
        return Transport(valid, cookies, builder.build())
    }
    private val activeCalls = mutableMapOf<Call, AtomicBoolean>()
    @Volatile private var current = transport(initialProfile)
    val selectedProfile get() = current.profile

    fun selectProfile(profile: FedOpsServerProfile) {
        val old: Transport
        val calls: List<Call>
        synchronized(this) {
            val next = transport(profile) // Validate before invalidating the current profile.
            old = current
            current = next // Synchronous identity boundary; cleanup never changes it later.
            old.cookies.retire() // Late Set-Cookie from this transport is permanently ignored.
            calls = activeCalls.keys.toList()
            activeCalls.values.forEach { it.set(true) }
            activeCalls.clear()
        }
        // cancel() and cancelAll() can also close sockets/TLS. Keep ALL of them off Main.
        connectionCleanup.execute {
            calls.forEach { it.cancel() }
            old.client.dispatcher.cancelAll()
            old.client.connectionPool.evictAll()
        }
    }
    fun cancelRequests() {
        val calls = synchronized(this) {
            activeCalls.values.forEach { it.set(true) }
            activeCalls.keys.toList()
        }
        connectionCleanup.execute { calls.forEach { it.cancel() } }
    }
    internal fun sessionMarker(): Any = current
    internal fun requireSession(marker: Any) {
        if (current !== marker) throw CancellationException("Server selection changed")
    }
    /** Account changes retire the transport as well as cookies, just like a Profile change. */
    @Synchronized internal fun beginAuthentication(): Any {
        selectProfile(current.profile)
        return current
    }
    @Synchronized internal fun clearSessionCookies(marker: Any) {
        if (current === marker) selectProfile(current.profile)
    }
    @Synchronized fun clearSessionCookies() { selectProfile(current.profile) }

    /** Retire local authority immediately; remote logout uses only the captured old cookie/origin. */
    internal suspend fun logoutSession(): Response {
        val pair = synchronized(this) {
            val snapshot = current
            val endpoint = url(snapshot, "/fedops/api/auth/logout")
            val cookie = snapshot.cookies.loadForRequest(endpoint.toHttpUrl())
                .joinToString("; ") { "${it.name}=${it.value}" }
            val request = Request.Builder().url(endpoint).post("{}".toRequestBody("application/json".toMediaType()))
                .apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }.build()
            // Dedicated cleanup-independent dispatcher, no CookieJar: late remote responses
            // cannot reauthenticate either the old account or a newly selected Profile.
            val client = snapshot.client.newBuilder().dispatcher(okhttp3.Dispatcher())
                .connectionPool(okhttp3.ConnectionPool()).cookieJar(CookieJar.NO_COOKIES).build()
            selectProfile(snapshot.profile)
            client to request
        }
        return suspendCancellableCoroutine { continuation ->
            val call = pair.first.newCall(pair.second)
            continuation.invokeOnCancellation { connectionCleanup.execute { call.cancel() } }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
                override fun onResponse(call: Call, response: okhttp3.Response) {
                    try {
                        val result = response.use { Response(it.code, it.body?.string().orEmpty(), it.headers.toMultimap()) }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (error: Throwable) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    } finally { pair.first.connectionPool.evictAll() }
                }
            })
        }
    }
    fun hasSessionCookies() = current.cookies.names().isNotEmpty()
    fun cookieNames() = current.cookies.names()
    private fun checkCurrent(snapshot: Transport, cancelled: AtomicBoolean? = null) {
        if (current !== snapshot || cancelled?.get() == true) throw CancellationException("Server selection changed")
    }
    private fun url(snapshot: Transport, path: String): String {
        require(path.startsWith("/fedops/api/") && !path.contains('\\') &&
            !path.contains('#') && !path.contains("..") && !path.contains(Regex("(?i)%2e|%2f|%5c"))) { "Unexpected API path" }
        val base = if (snapshot.profile.environment == ServerEnvironment.DEBUG_USB)
            "http://${FedOpsWebConfig.LOCAL_GATEWAY_HOST}/fedops" else snapshot.profile.canonicalBaseUrl
        return base + path.removePrefix("/fedops")
    }
    private fun diagnostic(path:String,method:String,status:Int?,started:Long,error:Throwable?=null) {
        if(!BuildConfig.DEBUG)return
        val operation=when(path.substringBefore('?')) {"/fedops/api/tasks"->"TASK_LIST";"/fedops/api/auth/check"->"SESSION_CHECK";else->return}
        runCatching {android.util.Log.i("FedOpsHTTP","operation=$operation method=$method status=${status ?: 0} durationMs=${(System.nanoTime()-started)/1_000_000} error=${error?.javaClass?.simpleName ?: "none"}")}
    }
    private suspend fun <T> execute(path: String, method: String, body: String?, binary: Boolean = false,
        headers: Map<String,String> = emptyMap(), marker: Any? = null, read: (okhttp3.Response) -> T): T {
        // Bind before dispatch: a queued old request must never acquire the new profile.
        val snapshot = synchronized(this) { if (marker != null) requireSession(marker); current }
        val started=System.nanoTime()
        return withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url(snapshot, path))
            .header("Accept", if (binary) "application/octet-stream" else "application/json")
            .method(method, body?.toRequestBody("application/json; charset=utf-8".toMediaType()))
        headers.forEach { (name,value) -> builder.header(name,value) }
        val request=builder.build()
        suspendCancellableCoroutine { continuation ->
            val call: Call
            val cancelled = AtomicBoolean(false)
            synchronized(this@FedOpsWebApiClient) {
                checkCurrent(snapshot)
                val client = if (binary) snapshot.client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build() else snapshot.client
                call = client.newCall(request)
                activeCalls[call] = cancelled
            }
            continuation.invokeOnCancellation {
                cancelled.set(true)
                connectionCleanup.execute { call.cancel() }
            }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: Call, error: IOException) {
                    synchronized(this@FedOpsWebApiClient) { activeCalls.remove(call) }
                    diagnostic(path,method,null,started,error)
                    val failure = if (current !== snapshot || cancelled.get()) CancellationException("Server selection changed") else error
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
                override fun onResponse(call: Call, response: okhttp3.Response) {
                    try {
                        response.use {
                            checkCurrent(snapshot, cancelled)
                            val result = read(it)
                            synchronized(this@FedOpsWebApiClient) {
                                checkCurrent(snapshot, cancelled)
                                if (continuation.isActive) continuation.resume(result)
                            }
                        }
                    } catch (error: Throwable) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    } finally {
                        diagnostic(path,method,response.code,started)
                        synchronized(this@FedOpsWebApiClient) { activeCalls.remove(call) }
                    }
                }
            })
        }
    }
    }
    suspend fun scopedDiscovery(path: String, token: String, heartbeat: Boolean=false): Response {
        require(path.matches(Regex("/fedops/api/task-releases/python-discovery/[a-f0-9]{64}")))
        require(token.matches(Regex("[A-Za-z0-9_-]{32,256}")))
        return execute(path,if(heartbeat) "POST" else "GET",if(heartbeat) "{}" else null,headers=mapOf("Authorization" to "Bearer $token")) {
            Response(it.code,it.body?.string().orEmpty(),it.headers.toMultimap())
        }
    }
    internal suspend fun getSession(path: String, marker: Any): Response = execute(path, "GET", null, marker=marker) {
        Response(it.code, it.body?.string().orEmpty(), it.headers.toMultimap())
    }
    internal suspend fun postSessionJson(path: String, body: String, marker: Any): Response = execute(path, "POST", body, marker=marker) {
        Response(it.code, it.body?.string().orEmpty(), it.headers.toMultimap())
    }
    suspend fun get(path: String) = request("GET", path, null)
    suspend fun get(path: String, headers: Map<String,String>) = request("GET", path, null, headers)
    suspend fun postJson(path: String, jsonBody: String) = request("POST", path, jsonBody)
    suspend fun postJson(path: String, jsonBody: String, headers: Map<String,String>) = request("POST", path, jsonBody, headers)
    suspend fun delete(path: String) = request("DELETE", path, null)
    private suspend fun request(method: String, path: String, body: String?, headers: Map<String,String> = emptyMap()) = execute(path, method, body, headers=headers) {
        Response(it.code, it.body?.string().orEmpty(), it.headers.toMultimap())
    }
    suspend fun downloadRegistryArtifact(
        path: String, destination: File, maxBytes: Long = 512L * 1024L * 1024L,
        onProgress: (Long, Long?) -> Unit = { _, _ -> }, expectedSize: Long? = null, expectedSha256: String? = null, deliveryManifestSha256: String? = null
    ): Long = downloadRegistryArtifact(path,destination,maxBytes,onProgress,expectedSize,expectedSha256,deliveryManifestSha256,null)
    suspend fun downloadRegistryArtifact(
        path: String, destination: File, maxBytes: Long = 512L * 1024L * 1024L,
        onProgress: (Long, Long?) -> Unit = { _, _ -> }, expectedSize: Long? = null, expectedSha256: String? = null, deliveryManifestSha256: String? = null, deviceId: String?
    ): Long {
        val aggregate = Regex("/fedops/api/model/[A-Za-z0-9_-]+/versions/[a-fA-F0-9]{24}/download").matches(path)
        require((path.startsWith("/fedops/api/task-releases/") && !path.contains('?')) ||
            (aggregate && expectedSha256 != null && expectedSize != null && deliveryManifestSha256 == null && deviceId == null)) { "Unexpected artifact path" }
        require(maxBytes > 0 && (expectedSize == null) == (expectedSha256 == null))
        require(expectedSize == null || expectedSize in 0..maxBytes)
        require(expectedSha256 == null || expectedSha256.matches(Regex("[a-f0-9]{64}")))
        require(deliveryManifestSha256 == null || deliveryManifestSha256.matches(Regex("[a-f0-9]{64}")))
        return execute(path, "GET", null, binary = true, headers=(deliveryManifestSha256?.let { mapOf("X-FedOps-Delivery-Manifest-SHA256" to it) } ?: emptyMap()) + (deviceId?.let {mapOf("X-FedOps-Device-ID" to it)} ?: emptyMap())) { response ->
            if (!response.isSuccessful) throw FedOpsApiException(response.code, "Artifact HTTP ${response.code}")
            val body = response.body ?: throw IOException("Missing artifact")
            val contentType = body.contentType()?.toString().orEmpty().lowercase()
            if (contentType.contains("text/html") || (contentType.contains("application/json") && expectedSize == null))
                throw IOException("Unexpected binary content type")
            val announced = body.contentLength()
            if (announced > maxBytes) throw IOException("Artifact exceeds size limit")
            destination.parentFile?.mkdirs()
            var total = 0L
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input -> destination.outputStream().buffered().use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) throw IOException("Artifact exceeds size limit")
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    onProgress(total, announced.takeIf { it >= 0 })
                }
            } }
            if ((total == 0L && expectedSize == null) || (announced >= 0 && total != announced)) throw IOException("Incomplete artifact")
            if (expectedSize != null && (total != expectedSize || digest.digest().joinToString("") { "%02x".format(it) } != expectedSha256))
                throw IOException("Artifact verification failed")
            total
        }
    }
    suspend fun downloadDeviceArtifact(path: String, destination: File, size: Long, sha256: String, deliveryManifestSha256: String? = null): Long = downloadDeviceArtifact(path,destination,size,sha256,deliveryManifestSha256,null)
    suspend fun downloadDeviceArtifact(path: String, destination: File, size: Long, sha256: String, deliveryManifestSha256: String? = null, deviceId: String?): Long {
        require(size in 0..(512L * 1024L * 1024L))
        val v2=path.matches(Regex("/fedops/api/task-releases/tasks/[a-fA-F0-9]{24}/device-delivery/v2/releases/device-[a-f0-9]{64}/files/[A-Za-z0-9_-]+"))
        require(if(v2) deliveryManifestSha256!=null else deliveryManifestSha256==null)
        if(!v2) require(path.matches(Regex("/fedops/api/task-releases/tasks/[a-fA-F0-9]{24}/device-artifacts/[A-Za-z0-9_-]+/files/[A-Za-z0-9_-]+")))
        try { return downloadRegistryArtifact(path, destination, expectedSize = size, expectedSha256 = sha256, deliveryManifestSha256=deliveryManifestSha256, deviceId=deviceId) }
        catch (error: Throwable) { destination.delete(); throw error }
    }
    companion object {
        // Process lifetime, independent of ViewModel/request cancellation. Each queued task
        // captures only the retired transport/calls; it cannot evict a newer profile's pool.
        private val NETWORK_CLEANUP: Executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "fedops-network-cleanup").apply { isDaemon = true }
        }
    }

}

object FedOpsWebConfig {
    const val LOCAL_BASE_URL = "http://127.0.0.1:30080/fedops"
    const val LOCAL_GATEWAY_HOST = "fedops.local.test:30080"
    const val API_PREFIX = "/fedops/api"
    fun apiPath(path: String) = API_PREFIX + "/" + path.trimStart('/')
}
object FedOpsWebClientProvider {
    val apiClient by lazy { FedOpsWebApiClient() }
}
class FedOpsApiException(val statusCode: Int, message: String, val authStage: String? = null) : IllegalStateException(message)
