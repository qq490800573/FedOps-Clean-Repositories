package com.example.llamacppondevice.federated.device
import com.example.llamacppondevice.ui.screens.federated.hasVerifiedRepairReceipt
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
class ModelAccessPresentationTest {
 @Test fun aSingleWorkflowNeverTreatsDownloadAsExecutionApproval(){
  assertEquals("Request Access",modelAccessAction("NOT_REQUESTED"))
  for(s in listOf("REQUESTED","PENDING_PRECONDITION","APPROVED"))assertEquals("Refresh Status",modelAccessAction(s))
  assertEquals("Download",modelAccessAction("DOWNLOAD_AUTHORIZED"))
  assertEquals("Check Runtime Readiness",modelAccessAction("EXECUTION_BLOCKED"))
  assertEquals("Submit Runtime Verification",modelAccessAction("EXECUTION_BLOCKED",true))
  assertEquals("Refresh Execution Readiness",modelAccessAction("EXECUTION_READY"))
  for(s in listOf("EXPIRED","REVOKED","REJECTED"))assertEquals("Request Access Again",modelAccessAction(s))
 }

 @Test fun repairRequiresTheSourceBoundParticipantReceipt() {
  val row = JsonParser.parseString("""
   {"status":"INSTALLED","modelAccess":{"approvalStatus":"APPROVED",
   "installedVerification":{"status":"INSTALLED_VERIFIED"}}}
  """).asJsonObject
  assertTrue(hasVerifiedRepairReceipt(row))

  val access = row.getAsJsonObject("modelAccess")
  for (status in listOf("REVOKED", "REJECTED")) {
   access.addProperty("approvalStatus", status)
   assertFalse(hasVerifiedRepairReceipt(row))
  }
  access.addProperty("approvalStatus", "APPROVED")
  access.getAsJsonObject("installedVerification").addProperty("status", "NOT_VERIFIED")
  assertFalse(hasVerifiedRepairReceipt(row))
 }
}
