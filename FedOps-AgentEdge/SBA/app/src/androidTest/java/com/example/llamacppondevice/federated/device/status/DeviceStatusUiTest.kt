package com.example.llamacppondevice.federated.device.status

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.example.llamacppondevice.federated.web.FedOpsServerProfile
import com.example.llamacppondevice.ui.screens.federated.DeviceStatusCard
import com.example.llamacppondevice.viewmodel.DeviceLocalCapabilities
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class DeviceStatusUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun authenticatedCardDoesNotImplyRegistrationPresenceOrCertification() {
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DeviceStatusCard(DeviceStatusState(DeviceSessionScope(FedOpsServerProfile.MAIN, "test-account"),
                    DeviceConnectionState.Authenticated, true, 100), DeviceLocalCapabilities(), {})
            }
        }
        compose.onNodeWithText("Connection: Authenticated").assertExists()
        compose.onNodeWithText("Connected Server: Main FedOps").assertExists()
        compose.onNodeWithText("Device Registration: Unavailable: no approved account-bound Device Registration API.").assertExists()
        compose.onNodeWithText("Last Seen: Unavailable: no server Device Presence contract.").assertExists()
        compose.onNodeWithText("Connection: Online").assertDoesNotExist()
        compose.onNodeWithText("Connection: Registered").assertDoesNotExist()
    }
    @Test fun installationIdentityLivesOutsideAndroidBackupAndSurvivesRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.noBackupFilesDir, "fedops-device")
        val first = DeviceInstallationIdentity(root).getOrCreate()
        assertEquals(first, DeviceInstallationIdentity(root).getOrCreate())
        assertTrue(root.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
    }
}
