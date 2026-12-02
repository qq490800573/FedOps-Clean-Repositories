package com.example.llamacppondevice.federated.fedops
import com.example.llamacppondevice.federated.runtime.FitConfig
import com.example.llamacppondevice.flwr.Scalar
import org.junit.Assert.*
import org.junit.Test
class GenericFitConfigTest {
 @Test fun missingServerFieldsUseActualSourceDefaultsAndExplicitFieldsArePreserved() {
  for(batch in listOf(16,128,256)) {
   val source=FitConfig(3,batch,0.002f)
   assertEquals(source,parseRuntimeFitConfig(emptyMap(),source))
   val ins=mapOf("local_epochs" to Scalar.newBuilder().setSint64(2).build(),"batch_size" to Scalar.newBuilder().setUint64(64).build(),"learning_rate" to Scalar.newBuilder().setDouble(0.0005).build(),"num_rounds" to Scalar.newBuilder().setSint64(5).build())
   assertEquals(FitConfig(2,64,0.0005f,5),parseRuntimeFitConfig(ins,source))
  }
 }
 @Test fun malformedOrNonFiniteServerConfigNeverSilentlyChangesTraining() {
  for(v in listOf(-1.0,0.0,Double.NaN,Double.POSITIVE_INFINITY,2.5)) {
   try{parseRuntimeFitConfig(mapOf("batch_size" to Scalar.newBuilder().setDouble(v).build()),FitConfig());fail("bad batch accepted")}catch(_:IllegalArgumentException){}
  }
 }
}
