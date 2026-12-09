package com.example.llamacppondevice.security

/** Package identity alone cannot authenticate an exported Binder producer. */
internal fun trustedBinderCaller(callerUid: Int, ownUid: Int, packages: Set<String>,
    signaturesMatch: Boolean): Boolean = callerUid == ownUid ||
    (signaturesMatch && "com.example.healthcollector" in packages)

object BinderCallerPolicy {
    fun requireTrusted(context: android.content.Context) {
        val uid = android.os.Binder.getCallingUid()
        val own = android.os.Process.myUid()
        val packages = context.packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        val signature = context.packageManager.checkSignatures(uid, own) ==
            android.content.pm.PackageManager.SIGNATURE_MATCH
        if (!trustedBinderCaller(uid, own, packages, signature))
            throw SecurityException("BINDER_CALLER_NOT_TRUSTED")
    }
}
