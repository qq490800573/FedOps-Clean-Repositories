package com.example.llamacppondevice.federated.web

import com.google.gson.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FedOpsRegistryPolicyTest {
    private fun task(owner: Boolean, allowed: Boolean, status: String) = JsonObject().apply {
        add("permissions", JsonObject().apply {
            addProperty("isOwner", owner)
            addProperty("canRequestParticipation", allowed)
            addProperty("participationStatus", status)
        })
    }

    @Test fun publishedAndroidArtifactsAreNotAParticipationRequirement() {
        assertTrue(task(false, true, "").canRequestRegistryParticipation())
    }

    @Test fun ownerAndAlreadyParticipatingCannotSubmitAgain() {
        assertFalse(task(true, true, "").canRequestRegistryParticipation())
        for (status in listOf("approved", "requested")) {
            assertFalse(task(false, true, status).canRequestRegistryParticipation())
        }
    }

    @Test fun rejectedAndRevokedFollowTheCurrentServerPolicy() {
        for (status in listOf("rejected", "revoked")) {
            assertFalse(task(false, false, status).canRequestRegistryParticipation())
        }
        assertFalse(JsonObject().canRequestRegistryParticipation())
    }
}
