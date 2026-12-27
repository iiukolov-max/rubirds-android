package ru.rubirds.app.data.repository

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class CardExternalIdTest {
    @Test fun newKeysFitOneC() {
        val pattern = Regex("[A-Z0-9]{10}")
        repeat(1000) {
            assertTrue(pattern.matches(CardExternalId.generateId()))
        }
    }

    @Test fun retryKeepsSavedKey() {
        val key = CardExternalId.forUpload("", false)
        assertTrue(key.matches(Regex("[A-Z0-9]{10}")))
        assertEquals(key, CardExternalId.forUpload(key, false))
    }

    @Test fun legacyRetryUsesStoredPrefix() {
        val key = CardExternalId.forUpload("and-33465a73-315", false)
        assertEquals("and-33465a", key)
        assertEquals(key, CardExternalId.forUpload(key, false))
    }

    @Test fun serverOwnedKeysAreNotReassigned() {
        for (key in listOf("", "00123", "and-33465a", "legacy-long-id")) {
            assertEquals(key, CardExternalId.forUpload(key, true))
        }
    }
}
