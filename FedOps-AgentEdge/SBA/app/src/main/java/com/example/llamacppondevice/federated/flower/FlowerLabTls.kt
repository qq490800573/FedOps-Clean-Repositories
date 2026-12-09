package com.example.llamacppondevice.federated.flower

import android.content.Context
import com.example.llamacppondevice.BuildConfig
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

internal fun flowerLabTlsSockets(context: Context, host: String): SSLSocketFactory? {
    val suffix = BuildConfig.FEDOPS_FLOWER_LAB_SUFFIX
    if (suffix.isEmpty()) return null
    val dynamic = Regex("rt-[a-f0-9]{12}-[a-f0-9]{12}\\.${Regex.escape(suffix)}").matches(host)
    val fixed = BuildConfig.FEDOPS_FLOWER_LAB_FIXED_HOST.let { it.isNotEmpty() && host == it }
    if (!dynamic && !fixed) return null

    val resource = context.resources.getIdentifier("fedops_lab_ca", "raw", context.packageName)
    check(resource != 0) { "Flower lab CA resource missing" }
    val ca = context.resources.openRawResource(resource).use {
        CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
    }
    ca.checkValidity()
    check(ca.basicConstraints >= 0) { "Flower lab trust anchor is not a CA" }
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null)
        setCertificateEntry("flower-lab-ca", ca)
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
        init(store)
    }
    return SSLContext.getInstance("TLS").apply {
        init(null, trust.trustManagers, null)
    }.socketFactory
}
