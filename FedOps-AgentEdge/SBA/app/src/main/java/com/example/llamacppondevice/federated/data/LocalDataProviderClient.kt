package com.example.llamacppondevice.federated.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.fedops.contract.ILocalDatasetProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LocalDataProviderClient(
    context: Context
) {

    private val appContext =
        context.applicationContext

    private var connection:
            ServiceConnection? = null

    private val calls=Mutex()
    suspend fun getCapabilitiesJson():String = calls.withLock {
        withContext(Dispatchers.IO) {
            try { withTimeout(10000){bindProvider()}.getCapabilitiesJson() }
            finally {unbind()}
        }
    }
    suspend fun prepareDataset(requestJson:String):String = calls.withLock {
        withContext(Dispatchers.IO) {
            try { withTimeout(10000){bindProvider()}.prepareDataset(requestJson) }
            finally {unbind()}
        }
    }

    private suspend fun bindProvider():
            ILocalDatasetProvider {

        val deferred =
            CompletableDeferred<
                    ILocalDatasetProvider
                    >()

        val intent =
            Intent().apply {

                action = LocalDataContract.SERVICE_ACTION

                component =
                    ComponentName(
                        LocalDataContract
                            .HEALTH_COLLECTOR_PACKAGE,

                        LocalDataContract
                            .HEALTH_COLLECTOR_SERVICE
                    )
            }

        val serviceConnection =
            object : ServiceConnection {

                override fun onServiceConnected(
                    name: ComponentName?,
                    service: IBinder?
                ) {

                    if (service == null) {

                        if (!deferred.isCompleted) {
                            deferred.completeExceptionally(
                                IllegalStateException(
                                    "HealthCollector returned null Binder"
                                )
                            )
                        }

                        return
                    }

                    val provider =
                        ILocalDatasetProvider
                            .Stub
                            .asInterface(
                                service
                            )

                    if (provider == null) {

                        if (!deferred.isCompleted) {
                            deferred.completeExceptionally(
                                IllegalStateException(
                                    "Unable to create ILocalDatasetProvider interface"
                                )
                            )
                        }

                        return
                    }

                    if (!deferred.isCompleted) {
                        deferred.complete(
                            provider
                        )
                    }
                }

                override fun onServiceDisconnected(
                    name: ComponentName?
                ) {
                    // Short-lived binding: no extra action required.
                }

                override fun onNullBinding(
                    name: ComponentName?
                ) {

                    if (!deferred.isCompleted) {
                        deferred.completeExceptionally(
                            IllegalStateException(
                                "HealthCollector returned null binding"
                            )
                        )
                    }
                }

                override fun onBindingDied(
                    name: ComponentName?
                ) {

                    if (!deferred.isCompleted) {
                        deferred.completeExceptionally(
                            IllegalStateException(
                                "HealthCollector binding died"
                            )
                        )
                    }
                }
            }

        connection =
            serviceConnection

        val bound =
            try {

                appContext.bindService(
                    intent,
                    serviceConnection,
                    Context.BIND_AUTO_CREATE
                )

            } catch (e: SecurityException) {

                connection = null

                throw IllegalStateException(
                    "Permission denied while binding HealthCollector data provider",
                    e
                )

            } catch (e: Exception) {

                connection = null

                throw IllegalStateException(
                    "Failed to bind HealthCollector data provider: " +
                            (e.message
                                ?: e::class.java.simpleName),
                    e
                )
            }

        if (!bound) {

            connection = null

            throw IllegalStateException(
                "HealthCollector data provider service not found"
            )
        }

        return try {

            deferred.await()

        } catch (e: Exception) {

            unbind()

            throw e
        }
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
