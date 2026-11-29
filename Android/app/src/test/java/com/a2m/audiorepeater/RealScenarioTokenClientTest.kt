package com.a2m.audiorepeater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RealScenarioTokenClientTest {
    @Test fun derivesTheCountdownFromTheAuthenticationDeadline() {
        val deadlineAt = RealScenarioTokenClient.parseDeadlineAt("2026-11-29T09:01:00.000Z")!!
        assertEquals(60.0, RealScenarioTokenClient.remainingSeconds(deadlineAt, deadlineAt - 60_000), 0.0)
        assertEquals(47.5, RealScenarioTokenClient.remainingSeconds(deadlineAt, deadlineAt - 47_500), 0.0)
        assertEquals(0.0, RealScenarioTokenClient.remainingSeconds(deadlineAt, deadlineAt + 10_000), 0.0)
    }

    @Test fun returnsTheLatestValidTrackTwoToken() {
        val records = listOf(
            2 to ";012?",
            1 to ";111?",
            2 to ";1234567890123456=99121010000000000000?"
        )
        assertEquals(
            ";1234567890123456=99121010000000000000?",
            RealScenarioTokenClient.track2FromRecords(records)
        )
    }

    @Test fun rejectsOtherTracksAndInvalidTrackTwoValues() {
        assertNull(RealScenarioTokenClient.track2FromRecords(listOf(3 to ";012?")))
        assertNull(RealScenarioTokenClient.track2FromRecords(listOf(2 to ";012")))
    }
}
