package com.example.llamacppondevice.security
import org.junit.Assert.*
import org.junit.Test
class BinderCallerPolicyTest {
 @Test fun ownProcessRemainsAllowed() { assertTrue(trustedBinderCaller(10,10,emptySet(),false)) }
 @Test fun producerNameWithoutSignatureIsRejected() { assertFalse(trustedBinderCaller(11,10,setOf("com.example.healthcollector"),false)) }
 @Test fun unrelatedSignedApplicationIsRejected() { assertFalse(trustedBinderCaller(11,10,setOf("other.application"),true)) }
 @Test fun signedExpectedProducerIsAllowed() { assertTrue(trustedBinderCaller(11,10,setOf("com.example.healthcollector"),true)) }
 @Test fun unknownUidIsRejected() { assertFalse(trustedBinderCaller(11,10,emptySet(),true)) }
}
