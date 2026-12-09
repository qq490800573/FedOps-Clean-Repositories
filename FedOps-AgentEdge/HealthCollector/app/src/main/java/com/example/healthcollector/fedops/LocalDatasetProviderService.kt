package com.example.healthcollector.fedops

import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.content.FileProvider
import com.example.healthcollector.database.AppDatabase
import com.fedops.contract.ILocalDatasetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

class LocalDatasetProviderService : Service() {

    private lateinit var db: AppDatabase

    override fun onCreate() {
        super.onCreate()

        db =
            AppDatabase.getInstance(
                applicationContext
            )
    }

    private val binder =
        object :
            ILocalDatasetProvider.Stub() {

            override fun getCapabilitiesJson():
                    String {

                trustedCaller()
                return buildCapabilitiesJson()
            }

            override fun prepareDataset(
                requestJson: String?
            ): String {

                if (
                    requestJson.isNullOrBlank()
                ) {
                    throw IllegalArgumentException(
                        "requestJson is empty"
                    )
                }

                val caller=trustedCaller()
                val request =
                    JSONObject(
                        requestJson
                    )

                val protocol = request.getString("dataType")
                val file = providers().export(protocol, request)
                val uri = FileProvider.getUriForFile(applicationContext, "${packageName}.fedops.fileprovider", file)
                grantUriPermission(caller, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                return uri.toString()
            }
        }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun providers() = DatasetProviderRegistry(listOf(
        ImportedCsvProvider(ImportedDatasetStore(applicationContext)),
        EcgRoomProvider(applicationContext, db)
    ))
    private fun healthAccess():JSONObject = try {
        val status=androidx.health.connect.client.HealthConnectClient.getSdkStatus(applicationContext)
        if(status!=androidx.health.connect.client.HealthConnectClient.SDK_AVAILABLE)JSONObject().put("status","SDK_UNAVAILABLE")
        else {
            val permissions=runBlocking(Dispatchers.IO){androidx.health.connect.client.HealthConnectClient.getOrCreate(applicationContext).permissionController.getGrantedPermissions()}
            JSONObject().put("status",if(permissions.isEmpty())"PERMISSION_REQUIRED" else "PERMISSIONS_GRANTED").put("grantedPermissionCount",permissions.size).put("sourceId","healthcollector.health-connect")
        }
    }catch(e:Exception){JSONObject().put("status","UNAVAILABLE").put("errorType",e.javaClass.simpleName)}
    private fun trustedCaller(): String {
        val uid = android.os.Binder.getCallingUid()
        val caller = packageManager.getPackagesForUid(uid)?.firstOrNull { candidate ->
            val same = packageManager.checkSignatures(packageName, candidate) == android.content.pm.PackageManager.SIGNATURE_MATCH
            com.fedops.data.DataCallerPolicy.allows(candidate, packageName, same) ||
                (com.fedops.data.DataCallerPolicy.allows(candidate, packageName, true) &&
                 PinnedCallerPolicy.allows(candidate, com.example.healthcollector.BuildConfig.DEBUG,
                    com.example.healthcollector.BuildConfig.FEDOPS_TRUSTED_SBA_CERT_SHA256,
                    currentSignerDigests(candidate)))
        }
        return caller ?: throw SecurityException("DATA_PROVIDER_CALLER_NOT_AUTHORIZED")
    }

    @Suppress("DEPRECATION")
    private fun currentSignerDigests(candidate: String): List<String> = try {
        val info = if (android.os.Build.VERSION.SDK_INT >= 28) {
            packageManager.getPackageInfo(candidate, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        } else packageManager.getPackageInfo(candidate, android.content.pm.PackageManager.GET_SIGNATURES)
        val signatures = if (android.os.Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        signatures.orEmpty().map { signature ->
            java.security.MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { emptyList() }

    private fun buildCapabilitiesJson(): String {
        val registry = providers()
        return JSONObject()
            .put("datasets", registry.descriptors())
            .put("samsungHealth", healthAccess().put("tensorContract", "explicit-source-mapping-required"))
            .put("providerId", "healthcollector")
            .put("packageName", packageName)
            .put("capabilities", registry.legacyCapabilities())
            .toString()
    }
}
