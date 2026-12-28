package ru.rubirds.app.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTtsGuardTest {
    @Test fun previousWatchdogCannotClaimNextUtteranceInSameSession() {
        val guard = VoiceTtsGuard()
        val sessionValid: (Int) -> Boolean = { it == 17 }
        val first = guard.beginUtterance(17)
        assertTrue(guard.claimResume(first, sessionValid))

        val next = guard.beginUtterance(17)
        assertFalse(guard.claimResume(first, sessionValid))
        assertTrue(guard.isActive(next))
        assertTrue(guard.claimResume(next, sessionValid))
        assertFalse(guard.claimResume(next, sessionValid))

        val cancelled = guard.beginUtterance(17)
        guard.invalidate()
        assertFalse(guard.claimResume(cancelled, sessionValid))
    }
}
