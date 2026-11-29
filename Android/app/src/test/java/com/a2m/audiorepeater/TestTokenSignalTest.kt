package com.a2m.audiorepeater

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestTokenSignalTest {
    @Test fun acceptsOnlyShortLabTokenIds() {
        assertEquals(0, TestTokenSignal.parseToken("0"))
        assertEquals(255, TestTokenSignal.parseToken("255"))
        for (value in listOf("", "256", "-1", "0001", "12=34")) {
            assertNull(TestTokenSignal.parseToken(value))
        }
    }

    @Test fun matchesFuncTokenToBitsOddParityAndLrc() {
        val bits = TestTokenSignal.funcTokenToBits(";12?").joinToString("")
        assertEquals("1101010000010001111111100", bits)
        assertEquals(";000?", TestTokenSignal.labTrack(0))
        assertEquals(";255?", TestTokenSignal.labTrack(255))
    }

    @Test fun usesTheC0240FourAndEightKilohertzCosineBasis() {
        val identity = DoubleArray(64).apply { this[0] = 1.0 }
        val signal = TestTokenSignal.render(0, identity)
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
        val reference = TestTokenSignal.render(42, identity).copyOf(481)
        val result = TestTokenSignal.render(42, delayed)
        assertEquals(481 + 1024 - 1, result.size)
        assertTrue(result.take(1023).all { it == 0.toShort() })
        assertArrayEquals(reference, result.copyOfRange(1023, result.size))
        assertFalse(reference.contentEquals(TestTokenSignal.render(43, identity).copyOf(481)))
    }

    @Test fun reducesGainBeforeQuantizingAnOverRangeSignal() {
        val result = TestTokenSignal.render(0, DoubleArray(64).apply { this[0] = 10.0 })
        assertEquals(16384, result.maxOf { abs(it.toInt()) })
    }
}
