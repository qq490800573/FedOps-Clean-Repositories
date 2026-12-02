package com.example.healthcollector.fedops

/** Explicit deployment pin; never a package-name-only or release-build exception. */
internal object PinnedCallerPolicy {
    fun allows(packageName: String, debug: Boolean, configuredSha256: String, signers: List<String>): Boolean =
        debug && packageName == "com.example.llamacppondevice" &&
        configuredSha256.matches(Regex("[a-f0-9]{64}")) &&
        signers.size == 1 && signers.single() == configuredSha256
}
