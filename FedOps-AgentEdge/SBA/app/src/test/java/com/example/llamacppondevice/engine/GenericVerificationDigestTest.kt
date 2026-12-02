package com.example.llamacppondevice.engine
import com.example.llamacppondevice.federated.flower.*
import org.junit.Assert.*
import org.junit.Test
class GenericVerificationDigestTest {
 private fun parameters(count:Int)=FlowerParameters(List(count){i->FlowerTensor("p$i",intArrayOf(i+1),FloatArray(i+1){it.toFloat()})})
 @Test fun dynamicParameterLayoutsHaveStableDistinctDigests() {
  for(n in listOf(2,6,8,14)){val p=parameters(n);assertEquals(verificationParameterDigest(p),verificationParameterDigest(parameters(n)));assertNotEquals(verificationParameterDigest(p),verificationParameterDigest(parameters(n+1)))}
 }
 @Test fun nonfiniteValuesAndInvalidCheckpointsFailClosed() {
  try{verificationParameterDigest(FlowerParameters(listOf(FlowerTensor("bad",intArrayOf(1),floatArrayOf(Float.NaN)))));fail()}catch(e:IllegalArgumentException){}
  val invalid = java.io.File.createTempFile("invalid-checkpoint", ".ort")
  try {
   invalid.writeBytes(ByteArray(16))
   try { CheckpointOptimizerParity.withFile(invalid) { it.requireFresh() }; fail("Invalid checkpoint accepted") }
   catch(e:IllegalArgumentException) {}
  } finally { invalid.delete() }
 }
}
