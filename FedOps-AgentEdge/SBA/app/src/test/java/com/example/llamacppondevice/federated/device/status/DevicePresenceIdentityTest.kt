package com.example.llamacppondevice.federated.device.status
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
class DevicePresenceIdentityTest {
 private val installation="b824bd50-8ff2-45cf-b4b1-36e705e912f1"
 private fun row(global:Boolean=false)=JsonObject().apply {
  addProperty("serverId","fixture-server");addProperty("taskId","task");addProperty("accountId","account")
  addProperty("registrationStatus","registered");addProperty("deviceCertification","not-certified");addProperty("executionAuthorized",false)
  if(global){addProperty("registrationScope","global-v1");addProperty("registrationId",DeviceInstallationIdentity.globalDeviceId("fixture-server","account",installation))}
  else addProperty("deviceId",DeviceInstallationIdentity.deviceId("fixture-server","task","account",installation))
 }
 @Test fun taskAndGlobalRegistrationCannotBecomeCertification() {
  for(global in listOf(false,true)) {
   val valid=row(global);validatePresenceIdentity(valid,"task","account",installation,null)
   assertTrue(valid.get("deviceId").asString.startsWith("device-"))
   for(key in listOf("serverId","taskId","accountId","registrationStatus","deviceCertification")) {
    val bad=row(global);bad.addProperty(key,"foreign")
    assertThrows(IllegalArgumentException::class.java){validatePresenceIdentity(bad,"task","account",installation,null)}
   }
   val bad=row(global);bad.addProperty("executionAuthorized",true)
   assertThrows(IllegalArgumentException::class.java){validatePresenceIdentity(bad,"task","account",installation,null)}
   assertThrows(IllegalArgumentException::class.java){validatePresenceIdentity(row(global),"task","account",installation,"another-device")}
  }
 }
}
