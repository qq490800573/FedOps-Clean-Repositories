package com.example.llamacppondevice.federated.device

/** Validates device-side timing and measurements only. Never grants certification. */
data class NativeWitnessChallenge(val id:String,val nonce:String,val createdAt:Long,val expiresAt:Long) {
    fun requireLive(now:Long) {
        require(id.matches(Regex("[a-f0-9]{64}")) && nonce.matches(Regex("[a-f0-9]{64}"))) { "NATIVE_CHALLENGE_INVALID" }
        require(createdAt>=0 && expiresAt>=createdAt && expiresAt-createdAt==300_000L && now>=createdAt && now<expiresAt) { "NATIVE_CHALLENGE_EXPIRED_OR_CLOCK_SKEW" }
    }
}
data class NativeWitnessMeasurement(val tensorCount:Int,val sampleCount:Int,val loss:Double,val initialHash:String,val updatedHash:String) {
    fun requireValid(expected:Int) {
        require(expected>0 && tensorCount==expected && sampleCount in 1..1_000_000 && loss.isFinite() && loss>=0) { "NATIVE_MEASUREMENT_INVALID" }
        require(initialHash.matches(Regex("[a-f0-9]{64}")) && updatedHash.matches(Regex("[a-f0-9]{64}")) && initialHash!=updatedHash) { "NATIVE_MEASUREMENT_INVALID" }
    }
}
