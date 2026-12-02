package com.example.llamacppondevice.engine
import com.example.llamacppondevice.federated.flower.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
class RuntimeVerificationBudgetTest {
 @Test fun currentRealShapeFitsEnvelopeWithoutChangingBatch() {
  val shapeElements=listOf(32L*1*5*5,32L,64L*32*5*5,64L,1000L*3136,1000L,10L*1000,10L).sum()
  assertEquals(3199106L,shapeElements)
  assertTrue(RuntimeVerificationBudget.check(128,shapeElements,28L*28,256L*1024*1024)>0)
  assertTrue(RuntimeVerificationBudget.check(32,10000,32,64L*1024*1024)>0)
 }
 @Test fun actualResourceLimitsAndLowMemoryStillReject() {
  for(block in listOf<()->Unit>(
   {RuntimeVerificationBudget.check(129,10,1,512L*1024*1024)},
   {RuntimeVerificationBudget.check(128,4000001,1,512L*1024*1024)},
   {RuntimeVerificationBudget.check(128,3199106,784,32L*1024*1024)},
   {RuntimeVerificationBudget.check(128,1000,2000000,512L*1024*1024)})) {
   try{block();fail("Unbounded allocation accepted")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("UNSUPPORTED_VERIFICATION_RESOURCE_BUDGET"))}
  }
 }
 @Test fun boundedDigestPreservesExistingWireEvidenceBytesAcrossChunks() {
  val p=FlowerParameters(listOf(FlowerTensor("renamed",intArrayOf(20000),FloatArray(20000){it/3f}),FlowerTensor("second",intArrayOf(2),floatArrayOf(-0f,1f))))
  val d=MessageDigest.getInstance("SHA-256")
  for(t in p.tensors){d.update(t.name.toByteArray());d.update(0.toByte());for(n in t.shape)d.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array());for(v in t.values)d.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())}
  assertEquals(d.digest().joinToString(""){"%02x".format(it)},verificationParameterDigest(p))
 }
}
