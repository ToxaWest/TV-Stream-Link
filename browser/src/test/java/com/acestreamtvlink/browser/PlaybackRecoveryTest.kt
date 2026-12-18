package com.acestreamtvlink.browser

import org.junit.Assert.*
import org.junit.Test

class PlaybackRecoveryTest {
    @Test fun transientFailureRetriesEvenWhenOnlyOneStreamWasFound() {
        val recovery = PlaybackRecovery()
        val streams = listOf("https://example.test/live.m3u8")
        repeat(2) {
            recovery.failed(streams[0])
            assertTrue(recovery.canTry(streams[0]))
        }
        recovery.failed(streams[0])
        assertFalse(recovery.canTry(streams[0]))
    }

    @Test fun choosingTheSameStreamAgainRestoresItsRetryBudget() {
        val recovery = PlaybackRecovery()
        val url = "https://example.test/protected.m3u8"
        repeat(3) { recovery.failed(url) }
        assertFalse(recovery.canTry(url))
        recovery.refreshed(url)
        assertTrue(recovery.canTry(url))
    }

    @Test fun reopeningThePageRestoresAllRetryBudgets() {
        val recovery = PlaybackRecovery()
        repeat(3) { recovery.failed("live") }
        recovery.clear()
        assertTrue(recovery.canTry("live"))
    }
}
