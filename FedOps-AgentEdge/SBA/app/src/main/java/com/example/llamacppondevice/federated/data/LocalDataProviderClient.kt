package com.example.llamacppondevice.federated.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import com.fedops.contract.ILocalDatasetProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LocalDataProviderClient(
    context: Context
) {

    private val appContext =
        context.applicationContext

    private var connection:
            ServiceConnection? = null

    private val calls = Mutex()

    suspend fun getCapabilitiesJson(): String = callProvider { it.getCapabilitiesJson() }

    suspend fun prepareDataset(requestJson: String): String =
        callProvider { it.prepareDataset(requestJson) }

    private class ProviderUnavailable(message: String) : IllegalStateException(message)

    private suspend fun <T> callProvider(operation: (ILocalDatasetProvider) -> T): T =
        calls.withLock {
            withContext(Dispatchers.IO) {
                try {
                    callOnce(operation)
                } catch (error: ProviderUnavailable) {
                    delay(350)
                    callOnce(operation)
                } catch (error: DeadObjectException) {
                    delay(350)
                    callOnce(operation)
                }
            }
        }

    private suspend fun <T> callOnce(operation: (ILocalDatasetProvider) -> T): T {
        try {
            val provider = withTimeoutOrNull(4_500) { bindProvider() }
                ?: throw ProviderUnavailable("DATA_PROVIDER_BIND_TIMEOUT")
            return operation(provider)
        } finally {
            unbind()
        }
    }

    private suspend fun bindProvider(): ILocalDatasetProvider {
        val provider = CompletableDeferred<ILocalDatasetProvider>()
        val intent = Intent(LocalDataContract.SERVICE_ACTION).setComponent(
            ComponentName(LocalDataContract.HEALTH_COLLECTOR_PACKAGE, LocalDataContract.HEALTH_COLLECTOR_SERVICE)
        )
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                provider.complete(ILocalDatasetProvider.Stub.asInterface(service))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                provider.completeExceptionally(ProviderUnavailable("DATA_PROVIDER_DISCONNECTED"))
            }

            override fun onNullBinding(name: ComponentName) {
                provider.completeExceptionally(IllegalStateException("DATA_PROVIDER_NULL_BINDING"))
            }

            override fun onBindingDied(name: ComponentName) {
                provider.completeExceptionally(ProviderUnavailable("DATA_PROVIDER_BINDING_DIED"))
            }
        }
        val bound = appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        if (!bound) {
            runCatching { appContext.unbindService(serviceConnection) }
            throw ProviderUnavailable("DATA_PROVIDER_BIND_REJECTED")
        }
        connection = serviceConnection
        return provider.await()
    }

    private fun unbind() {

        val current =
            connection
                ?: return

        runCatching {

            appContext.unbindService(
                current
            )
        }

        connection = null
    }
}
