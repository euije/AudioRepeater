package com.a2m.audiorepeater

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class TestTokenSignalTest {
    @Test fun acceptsTrackTwoTokens() {
        assertEquals(";12?", TestTokenSignal.parseTrack2(";12?"))
        assertEquals(";123456=9912?", TestTokenSignal.parseTrack2(";123456=9912?"))
        for (value in listOf("", ";?", "12", ";12", ";12A?", "%B12?")) {
            assertNull(TestTokenSignal.parseTrack2(value))
        }
    }

    @Test fun acceptsMaxNormsAboveZeroThroughOne() {
        assertEquals(0.25, TestTokenSignal.parseMaxNorm("0.25")!!, 0.0)
        assertEquals(1.0, TestTokenSignal.parseMaxNorm("1.0")!!, 0.0)
        for (value in listOf("", "0", "-0.1", "1.1", "NaN")) assertNull(TestTokenSignal.parseMaxNorm(value))
    }

    @Test fun matchesFuncTokenToBitsOddParityAndLrc() {
        val bits = TestTokenSignal.funcTokenToBits(";12?").joinToString("")
        assertEquals("1101010000010001111111100", bits)
    }

    @Test fun usesTheC0240FourAndEightKilohertzCosineBasis() {
        val identity = DoubleArray(64).apply { this[0] = 1.0 }
        val signal = TestTokenSignal.render(";000?", identity, 0.5)
        assertArrayEquals(
            shortArrayOf(16384, 14189, 8192, 0, -8192, -14189),
            signal.copyOfRange(0, 6)
        )
        assertArrayEquals(
            shortArrayOf(-16384, -8192, 8192, 16384, 8192, -8192),
            signal.copyOfRange(25 * 6, 26 * 6)
        )
    }

    @Test fun appliesFirDelayAndRetainsTheCompleteConvolution() {
        val identity = DoubleArray(64).apply { this[0] = 1.0 }
        val delayed = DoubleArray(1024).apply { this[lastIndex] = 1.0 }
        val reference = TestTokenSignal.render(";042?", identity, 0.5).copyOf(481)
        val result = TestTokenSignal.render(";042?", delayed, 0.5)
        assertEquals(481 + 1024 - 1, result.size)
        assertTrue(result.take(1023).all { it == 0.toShort() })
        assertArrayEquals(reference, result.copyOfRange(1023, result.size))
        assertFalse(reference.contentEquals(TestTokenSignal.render(";043?", identity, 0.5).copyOf(481)))
    }

    @Test fun normalizesToTheRequestedMaximum() {
        val lowLevelFilter = DoubleArray(64).apply { this[0] = 0.1 }
        val highLevelFilter = DoubleArray(64).apply { this[0] = 10.0 }
        assertEquals(24576, TestTokenSignal.render(";000?", lowLevelFilter, 0.75).maxOf { abs(it.toInt()) })
        assertEquals(8192, TestTokenSignal.render(";000?", highLevelFilter, 0.25).maxOf { abs(it.toInt()) })
        assertEquals(32768, TestTokenSignal.render(";000?", highLevelFilter, 1.0).maxOf { abs(it.toInt()) })
    }
}
