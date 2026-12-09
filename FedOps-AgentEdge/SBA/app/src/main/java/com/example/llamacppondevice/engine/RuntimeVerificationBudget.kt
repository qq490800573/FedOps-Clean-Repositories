package com.example.llamacppondevice.engine

/** Diagnostic allocation envelope, not model identity or a training hyperparameter override. */
internal object RuntimeVerificationBudget {
 const val MAX_PARAMETERS=4_000_000L
 const val MAX_BATCH=128
 const val MAX_INPUT_ELEMENTS=2_000_000L
 const val MAX_CHECKPOINT_BYTES=64_000_000L
 fun check(batch:Int,parameters:Long,inputElementsPerSample:Long,availableJavaBytes:Long):Long {
  require(batch in 1..MAX_BATCH && parameters in 1..MAX_PARAMETERS && inputElementsPerSample in 1..MAX_INPUT_ELEMENTS) {
   "UNSUPPORTED_VERIFICATION_RESOURCE_BUDGET: batch=$batch/$MAX_BATCH parameters=$parameters/$MAX_PARAMETERS input=$inputElementsPerSample"
  }
  val batchElements=Math.multiplyExact(batch.toLong(),inputElementsPerSample)
  val checkpointBytes=Math.addExact(Math.multiplyExact(parameters,12L),4L*1024*1024)
  require(batchElements<=MAX_INPUT_ELEMENTS && checkpointBytes<=MAX_CHECKPOINT_BYTES) {
   "UNSUPPORTED_VERIFICATION_RESOURCE_BUDGET: inputElements=$batchElements checkpointEstimate=$checkpointBytes"
  }
  // Retain the conservative envelope for the remaining parameter copies.
  // Two full moment arrays (8 bytes/parameter) are no longer allocated.
  // Keep the old fixed reserve, which covers the three 64 KiB windows.
  val estimate=Math.addExact(Math.addExact(parameters*32L,batchElements*16L),8L*1024*1024)
  require(availableJavaBytes>0 && estimate<=availableJavaBytes*0.75) {
   "UNSUPPORTED_VERIFICATION_RESOURCE_BUDGET: estimatedJavaBytes=$estimate availableJavaBytes=$availableJavaBytes; free memory before retrying"
  }
  return estimate
 }
}
