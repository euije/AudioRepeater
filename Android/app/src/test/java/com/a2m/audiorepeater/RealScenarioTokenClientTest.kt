package com.a2m.audiorepeater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RealScenarioTokenClientTest {
    @Test fun parsesNumericAndTrackFormattedTestTokens() {
        assertEquals(42, RealScenarioTokenClient.parseTokenValue("42"))
        assertEquals(7, RealScenarioTokenClient.parseTokenValue(";007?"))
        assertEquals(255, RealScenarioTokenClient.parseTokenValue(";255?"))
    }

    @Test fun rejectsValuesThatDoNotFitTheTestTokenInput() {
        assertNull(RealScenarioTokenClient.parseTokenValue(";256?"))
        assertNull(RealScenarioTokenClient.parseTokenValue(";1234?"))
        assertNull(RealScenarioTokenClient.parseTokenValue(";123=456?"))
    }

    @Test fun prefersTheLatestTrackTwoToken() {
        val records = listOf(2 to ";012?", 1 to "99", 2 to ";034?")
        assertEquals(34, RealScenarioTokenClient.tokenFromRecords(records))
    }
}
