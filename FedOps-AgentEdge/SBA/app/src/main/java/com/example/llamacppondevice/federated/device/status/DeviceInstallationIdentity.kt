package com.example.llamacppondevice.federated.device.status

import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Installation identifier, not a credential. Caller supplies an Android no-backup directory.
 * One ID across accounts, tasks and transports; account/server authorization must come from the server.
 * Never silently replace a corrupt existing identity or use Android ID/MAC/IMEI.
 */
class DeviceInstallationIdentity(private val directory: File) {
    fun getOrCreate(): String = synchronized(lock) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot access device identity storage" }
        RandomAccessFile(File(directory, "installation-id"), "rw").use { file ->
            file.channel.lock().use {
                if (file.length() == 0L) {
                    val identity = UUID.randomUUID().toString()
                    file.write(identity.toByteArray(Charsets.US_ASCII))
                    file.channel.force(true)
                    identity
                } else {
                    check(file.length() == 36L) { "Device identity storage is invalid; registration is unavailable" }
                    val bytes = ByteArray(36)
                    file.readFully(bytes)
                    val identity = bytes.toString(Charsets.US_ASCII)
                    check(UUID.fromString(identity).toString() == identity) { "Device identity storage is invalid" }
                    identity
                }
            }
        }
    }
    companion object {
        fun globalDeviceId(serverId:String,accountId:String,installationId:String):String {
            val tuple=com.google.gson.JsonArray().apply {add(serverId);add(accountId);add(installationId)}.toString()
            return "device-"+java.security.MessageDigest.getInstance("SHA-256").digest(tuple.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
        fun forAuthority(authority:com.google.gson.JsonObject,taskId:String,accountId:String,installationId:String):String =
            if(authority.get("registrationIdentityVersion")?.asString=="global-v1") globalDeviceId(authority.get("serverId").asString,accountId,installationId)
            else deviceId(authority.get("serverId").asString,taskId,accountId,installationId)

        private val lock = Any()
        fun deviceId(serverId: String, taskId: String, accountId: String, installationId: String): String {
            val tuple = com.google.gson.JsonArray().apply { add(serverId); add(taskId); add(accountId); add(installationId) }.toString()
            return "device-" + java.security.MessageDigest.getInstance("SHA-256").digest(tuple.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}
