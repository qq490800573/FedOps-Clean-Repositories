package com.example.llamacppondevice.federated.device.status

import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class DeviceInstallationIdentityTest {
    @Test fun identitySurvivesRecreationAndConcurrentReads() {
        val directory = Files.createTempDirectory("fedops-device-id-").toFile()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val ids = pool.invokeAll((1..12).map { Callable { DeviceInstallationIdentity(directory).getOrCreate() } }).map { it.get() }
            assertEquals(1, ids.toSet().size)
            assertEquals(ids.singleOrNull() ?: ids.first(), UUID.fromString(ids.first()).toString())
            assertEquals(ids.first(), DeviceInstallationIdentity(directory).getOrCreate())
        } finally { pool.shutdownNow(); directory.deleteRecursively() }
    }
    @Test fun differentInstallationsHaveDifferentIdentities() {
        val root = Files.createTempDirectory("fedops-device-ids-").toFile()
        try {
            assertNotEquals(DeviceInstallationIdentity(File(root, "one")).getOrCreate(), DeviceInstallationIdentity(File(root, "two")).getOrCreate())
        } finally { root.deleteRecursively() }
    }
    @Test fun corruptIdentityIsNotSilentlyRegenerated() {
        val root = Files.createTempDirectory("fedops-device-corrupt-").toFile()
        try {
            val file = File(root, "installation-id").apply { writeText("invalid") }
            assertThrows(IllegalStateException::class.java) { DeviceInstallationIdentity(root).getOrCreate() }
            assertEquals("invalid", file.readText())
        } finally { root.deleteRecursively() }
    }
    @Test fun globalIdentityIsTaskIndependentButAccountAndServerBound() {
        val installation="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val id=DeviceInstallationIdentity.globalDeviceId("canonical","account",installation)
        val authority=com.google.gson.JsonObject().apply {addProperty("serverId","canonical");addProperty("registrationIdentityVersion","global-v1")}
        for(task in listOf("classification-task","regression-task","another-task")) assertEquals(id,DeviceInstallationIdentity.forAuthority(authority,task,"account",installation))
        assertNotEquals(id,DeviceInstallationIdentity.globalDeviceId("foreign","account",installation))
        assertNotEquals(id,DeviceInstallationIdentity.globalDeviceId("canonical","other",installation))
        authority.remove("registrationIdentityVersion")
        assertEquals(DeviceInstallationIdentity.deviceId("canonical","old-task","account",installation),DeviceInstallationIdentity.forAuthority(authority,"old-task","account",installation))
    }
}
