package com.example.llamacppondevice.federated.device
import org.junit.Test
import org.junit.Assert.*
class NativeWitnessChallengeTest {
 private val a="a".repeat(64);private val b="b".repeat(64)
 private fun reject(f:()->Unit){try{f();fail("must reject")}catch(_:IllegalArgumentException){}}
 @Test fun live(){NativeWitnessChallenge(a,b,100,300100).requireLive(100)}
 @Test fun expired(){reject{NativeWitnessChallenge(a,b,100,300100).requireLive(300100)}}
 @Test fun future(){reject{NativeWitnessChallenge(a,b,100,300100).requireLive(99)}}
 @Test fun malformed(){reject{NativeWitnessChallenge("../../",b,100,300100).requireLive(100)}}
 @Test fun wrongTtl(){reject{NativeWitnessChallenge(a,b,100,300101).requireLive(100)}}
 @Test fun differentModels(){for(n in listOf(3,8,14))NativeWitnessMeasurement(n,2,0.3,a,b).requireValid(n)}
 @Test fun wrongLayout(){reject{NativeWitnessMeasurement(8,2,0.3,a,b).requireValid(3)}}
 @Test fun invalidLoss(){reject{NativeWitnessMeasurement(8,2,Double.NaN,a,b).requireValid(8)}}
 @Test fun unchanged(){reject{NativeWitnessMeasurement(8,2,0.3,a,a).requireValid(8)}}
 @Test fun zeroSamples(){reject{NativeWitnessMeasurement(8,0,0.3,a,b).requireValid(8)}}
}
