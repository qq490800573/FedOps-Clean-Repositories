package com.example.llamacppondevice.federated.device
fun modelAccessAction(state:String,hasEvidence:Boolean=false):String=when(state){
 "NOT_REQUESTED"->"Request Access"
 "REJECTED","EXPIRED","REVOKED"->"Request Access Again"
 "REQUESTED","PENDING_PRECONDITION","APPROVED"->"Refresh Status"
 "DOWNLOAD_AUTHORIZED"->"Download"
 "INSTALLED_VERIFIED","EXECUTION_BLOCKED"->if(hasEvidence)"Submit Runtime Verification" else "Check Runtime Readiness"
 "EXECUTION_READY"->"Refresh Execution Readiness"
 "DOWNLOADING","VERIFYING"->"In progress"
 else->"Retry"
}
