package com.senecapp.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedSessionProfileTest {
    @Test fun serializedProfileRoundTripsForItsOwnerOnly() {
        val profile = UserProfile(17, "student@uniandes.edu.co", "Student", "Engineering", 4,
            listOf("Music", "Sports"), locationOptIn = false, notificationsOptIn = true)
        val record = JSONObject(encodeSessionProfile("owner", profile).toString())

        assertEquals(profile, decodeSessionProfile(record, "owner"))
        assertNull(decodeSessionProfile(record, "different-account"))
    }

    @Test fun nullFieldsAndEmptyInterestsRemainUnchanged() {
        val profile = UserProfile(17, "student@uniandes.edu.co", null, null, null,
            emptyList(), locationOptIn = false, notificationsOptIn = false)

        val record = JSONObject(encodeSessionProfile("owner", profile).toString())
        assertEquals(profile, decodeSessionProfile(record, "owner"))
    }
}
