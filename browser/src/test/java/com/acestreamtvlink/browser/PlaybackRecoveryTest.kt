package com.acestreamtvlink.browser

import org.junit.Assert.*
import org.junit.Test

class PlaybackRecoveryTest {
    @Test fun transientFailureRetriesEvenWhenOnlyOneStreamWasFound() {
        val recovery = PlaybackRecovery()
        val streams = listOf("https://example.test/live.m3u8")
        repeat(2) {
            recovery.failed(streams[0])
            assertEquals(0, recovery.nextIndex(streams, 0))
        }
        recovery.failed(streams[0])
        assertNull(recovery.nextIndex(streams, 0))
    }

    @Test fun cookiesArrivingAfterFailuresMakeTheSameUrlEligibleAgain() {
        val recovery = PlaybackRecovery()
        val url = "https://example.test/protected.m3u8"
        repeat(3) { recovery.failed(url) }
        assertFalse(recovery.canTry(url))
        recovery.refreshed(url)
        assertEquals(0, recovery.nextIndex(listOf(url), 0))
    }

    @Test fun fallbackTriesOtherStreamsAndStopsOnceAllBudgetsAreExhausted() {
        val recovery = PlaybackRecovery()
        val streams = listOf("first", "second", "third")
        repeat(3) { recovery.failed("second") }
        assertEquals(2, recovery.nextIndex(streams, 0))
        repeat(3) { recovery.failed("third") }
        assertEquals(0, recovery.nextIndex(streams, 2))
        repeat(3) { recovery.failed("first") }
        assertNull(recovery.nextIndex(streams, 2))
    }

    @Test fun reopeningThePageRestoresAllRetryBudgets() {
        val recovery = PlaybackRecovery()
        repeat(3) { recovery.failed("live") }
        recovery.clear()
        assertTrue(recovery.canTry("live"))
        assertNull(recovery.nextIndex(emptyList(), -1))
    }
}
