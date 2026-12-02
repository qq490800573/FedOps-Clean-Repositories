package com.example.llamacppondevice.federated.web

import android.app.Application
import android.os.Bundle
import android.os.StrictMode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.llamacppondevice.viewmodel.FedOpsAccountViewModel
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real Android Main/Conscrypt regression, independent of ActivityScenario availability. */
class FedOpsProfileSwitchTransportDeviceTest {
    @Test fun actualViewModelTwentySwitchesWithHttps(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun progress(message: String) {
            android.util.Log.i("FedOpsP0", message)
            instrumentation.sendStatus(2, Bundle().apply { putString("stream", message + "\n") })
        }
        progress("ENTER Android transport regression")
        val application = instrumentation.targetContext.applicationContext as Application
        val profiles = FedOpsServerProfileStore(application, true)
        val original = profiles.selected()
        val local = profiles.profiles().first { it.serverId == "local" }
        assertTrue("Existing local gateway required", local.canonicalBaseUrl.isNotBlank())
        val store = ViewModelStore()
        lateinit var vm: FedOpsAccountViewModel
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(application))[FedOpsAccountViewModel::class.java]
            vm.selectServer("main")
        }
        try {
            val api = FedOpsWebClientProvider.apiClient
            val response = api.get("/fedops/api/auth/check")
            assertTrue(response.code in 200..499)
            val field = FedOpsWebApiClient::class.java.getDeclaredField("current").apply { isAccessible = true }
            val transport = field.get(api)
            val clientField = transport.javaClass.getDeclaredField("client").apply { isAccessible = true }
            val pooled = (clientField.get(transport) as okhttp3.OkHttpClient).connectionPool.connectionCount()
            assertTrue("HTTPS connection required", pooled > 0)
            progress("HTTPS warmup HTTP ${response.code}; pooled=$pooled")
            repeat(20) { index ->
                instrumentation.runOnMainSync {
                    val previous = StrictMode.getThreadPolicy()
                    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder(previous).detectNetwork().penaltyDeathOnNetwork().build())
                    try {
                        vm.selectServer(if (index % 2 == 0) "local" else "main")
                        assertEquals(if (index % 2 == 0) "local" else "main", vm.selectedServer.value.serverId)
                        assertFalse(api.hasSessionCookies())
                    } finally { StrictMode.setThreadPolicy(previous) }
                }
                progress("PROFILE_SWITCH_OK ${index + 1}")
                delay(25)
            }
            progress("PASS 20 ViewModel switches with Android network detection")
        } finally {
            instrumentation.runOnMainSync { vm.selectServer(original.serverId); store.clear() }
        }
    }
}
