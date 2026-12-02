package com.example.llamacppondevice.federated.web
import com.example.llamacppondevice.federated.device.status.DevicePresenceClient
import org.junit.Assert.*
import org.junit.Test
class DevicePresenceReportTest {
    @Test fun unavailableRuntimeNeverReportsALoadedLibrary() {
        for(message in listOf("Not checked","ORT native runtime unavailable on this device","ORT native runtime unavailable; training capability is not verified.")) assertTrue(DevicePresenceClient.capabilityReports(message).isEmpty())
        assertEquals(listOf("ort-library-loaded"),DevicePresenceClient.capabilityReports("ORT 1.19.2 loaded; execution unverified"))
    }
}
