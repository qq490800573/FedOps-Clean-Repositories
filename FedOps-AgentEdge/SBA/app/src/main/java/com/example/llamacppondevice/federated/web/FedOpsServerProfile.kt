package com.example.llamacppondevice.federated.web

import java.net.URI
import java.util.Locale

enum class ServerEnvironment { MAIN, LOCAL, CUSTOM, DEBUG_USB }
enum class TransportSecurityPolicy { HTTPS_ONLY, TRUSTED_DEBUG_HTTP, DEBUG_USB }

/** Non-secret identity shared by auth, tasks and future device downloads. */
data class FedOpsServerProfile(
    val serverId: String,
    val displayName: String,
    val canonicalBaseUrl: String,
    val environment: ServerEnvironment,
    val transportSecurityPolicy: TransportSecurityPolicy
) {
    fun validated(debug: Boolean): FedOpsServerProfile {
        require(displayName.isNotBlank() && displayName.length <= 100)
        val url = normalizeServerUrl(canonicalBaseUrl, debug)
        val uri = URI(url)
        if (environment == ServerEnvironment.DEBUG_USB) {
            require(debug && url == "http://127.0.0.1:30080/fedops" &&
                transportSecurityPolicy == TransportSecurityPolicy.DEBUG_USB)
        } else {
            if (isLoopback(uri.host)) {
                require(debug && environment in setOf(ServerEnvironment.LOCAL, ServerEnvironment.CUSTOM) &&
                    transportSecurityPolicy == TransportSecurityPolicy.TRUSTED_DEBUG_HTTP) {
                    "Invalid server URL: loopback requires an explicit trusted debug test profile."
                }
            }
            require(transportSecurityPolicy != TransportSecurityPolicy.DEBUG_USB)
            require(uri.scheme == "https" || transportSecurityPolicy == TransportSecurityPolicy.TRUSTED_DEBUG_HTTP)
        }
        if (environment == ServerEnvironment.MAIN) require(this == MAIN)
        return copy(canonicalBaseUrl = url)
    }

    companion object {
        val MAIN = FedOpsServerProfile("main", "Main FedOps", "https://ccl.gachon.ac.kr/fedops",
            ServerEnvironment.MAIN, TransportSecurityPolicy.HTTPS_ONLY)
        val LOCAL = FedOpsServerProfile("local", "local", "", ServerEnvironment.LOCAL,
            TransportSecurityPolicy.HTTPS_ONLY)
        fun debugUsb(debug: Boolean): FedOpsServerProfile {
            require(debug)
            return FedOpsServerProfile("debug-usb", "Developer endpoint", "http://127.0.0.1:30080/fedops",
                ServerEnvironment.DEBUG_USB, TransportSecurityPolicy.DEBUG_USB)
        }
    }
}

internal fun isLoopback(host: String): Boolean {
    if (host.lowercase(Locale.ROOT) in setOf("localhost", "[::1]", "::1")) return true
    val octets = host.split('.').map { it.toIntOrNull() ?: return false }
    return octets.size == 4 && octets[0] == 127 && octets.all { it in 0..255 }
}

/** Accept only the FedOps application root. Never accept an API/redirect URL. */
fun normalizeServerUrl(raw: String, debug: Boolean): String {
    try {
        val input = raw.trim()
        require(input.isNotEmpty() && input.length <= 2048 && input.none { it.isWhitespace() || it == '\\' })
        val uri = URI(if ("://" in input) input else "https://$input")
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT) ?: error("Missing host")
        require(scheme in setOf("https", "http") && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        require(uri.port == -1 || uri.port in 1..65535)
        require(!uri.rawAuthority.endsWith(':'))
        require(uri.rawPath.orEmpty().trimEnd('/') in setOf("", "/fedops"))
        if (scheme == "http") require(debug && (isPrivateLanIpv4(host) || isLoopback(host)))
        val port = uri.port.takeUnless { it == -1 || it == if (scheme == "https") 443 else 80 }
        return "$scheme://$host${port?.let { ":$it" }.orEmpty()}/fedops"
    } catch (_: Exception) {
        throw IllegalArgumentException("Invalid server URL. Use HTTPS with the /fedops root. Debug HTTP requires a trusted LAN or loopback test profile.")
    }
}

internal fun isPrivateLanIpv4(host: String): Boolean {
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4 || parts.any { it !in 0..255 }) return false
    return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) ||
        (parts[0] == 192 && parts[1] == 168)
}

fun fedOpsConnectionMessage(error: Throwable, login: Boolean = false): String = when (error) {
    is javax.net.ssl.SSLException -> "TLS certificate error"
    is java.net.SocketTimeoutException -> "Connection timeout"
    is java.net.ConnectException -> "Connection refused"
    is java.net.UnknownHostException -> "Server hostname could not be resolved"
    is java.net.UnknownServiceException -> "Server transport unavailable; check cleartext HTTP policy"
    is IllegalArgumentException -> "Invalid server URL"
    is FedOpsApiException -> when (error.statusCode) {
        401 -> if (login && error.authStage == "LOGIN") "Credentials rejected by the selected server (HTTP 401). Check the username and password for this profile."
            else if (login) "Session verification failed (HTTP 401). Login was not established; check server Cookie/session handling."
            else "Unauthorized (HTTP 401)"
        403 -> "Access denied (HTTP 403)"
        400, 422 -> "Authentication/request format rejected (HTTP ${error.statusCode})"
        404 -> "Server unavailable (HTTP 404). Check the server URL and gateway route."
        else -> "Server unavailable (HTTP ${error.statusCode})"
    }
    is java.io.IOException -> "Network request failed; check the selected server connection"
    else -> "Server unavailable"
}
