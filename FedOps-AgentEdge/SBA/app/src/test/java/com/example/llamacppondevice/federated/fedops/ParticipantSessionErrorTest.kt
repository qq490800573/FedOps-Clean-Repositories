package com.example.llamacppondevice.federated.fedops
import org.junit.Assert.*
import org.junit.Test
class ParticipantSessionErrorTest {
 @Test fun preservesActualScopeErrors() {
  assertEquals("PARTICIPANT_DEVICE_REGISTRATION_REQUIRED",participantSessionError(403,"PARTICIPANT_DEVICE_REGISTRATION_REQUIRED"))
  assertEquals("PARTICIPANT_IDENTITY_MISMATCH:releaseId",participantSessionError(409,"PARTICIPANT_IDENTITY_MISMATCH:releaseId"))
  assertEquals("SESSION_REVOKED",participantSessionError(403,"""{"code":"SESSION_REVOKED"}"""))
 }
 @Test fun arbitraryResponseAndSecretsAreNotEchoed() {
  assertEquals("AUTH_SESSION_REQUIRED",participantSessionError(401,"Unauthorized"))
  assertEquals("PARTICIPANT_SESSION_HTTP_503",participantSessionError(503,"<html>unavailable</html>"))
  assertEquals("PARTICIPANT_ACCESS_DENIED",participantSessionError(403,"Bearer private-credential"))
 }
}
