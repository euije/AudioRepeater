package com.a2m.audiorepeater

import org.junit.Assert.*
import org.junit.Test

class WebSessionGateTest {
    @Test fun staleWebStopCannotStopPlaybackStartedOnThePhone() {
        val gate = WebSessionGate()
        gate.start("web");gate.bindGeneration(1)
        assertFalse(gate.stop("web", 2))
    }
    @Test fun stopBeforePlayRejectsDelayedPlay() {
        val gate = WebSessionGate()
        assertFalse(gate.stop("cancelled"))
        assertThrows(IllegalArgumentException::class.java) { gate.start("cancelled") }
    }
    @Test fun staleStopCannotStopTheNextSession() {
        val gate = WebSessionGate()
        gate.start("first")
        assertTrue(gate.stop("first"))
        gate.start("next")
        assertFalse(gate.stop("first"))
        assertEquals("next", gate.active)
    }
    @Test fun cancellationSurvivesBridgeRestart() {
        val gate = WebSessionGate(setOf("old"))
        assertThrows(IllegalArgumentException::class.java) { gate.start("old") }
        gate.start("new")
        assertTrue(gate.stop("new"))
    }
}
