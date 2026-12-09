package com.fedops.data
/** Explicit peers plus matching app signature. Package-name claims alone never authorize IPC. */
object DataCallerPolicy {
 fun allows(caller:String,ownerPackage:String,signatureMatches:Boolean)=signatureMatches && caller in setOf(ownerPackage,"com.example.llamacppondevice","com.example.supervisor5")
}
