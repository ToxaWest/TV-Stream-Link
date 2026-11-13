package com.acestreamtvlink.browser

/** Limits retries for one page without rejecting a stream after a transient failure. */
internal class PlaybackRecovery(private val maxFailures: Int = 3) {
    private val failures = mutableMapOf<String, Int>()

    fun canTry(url: String) = (failures[url] ?: 0) < maxFailures

    fun failed(url: String) {
        failures[url] = (failures[url] ?: 0) + 1
    }

    fun refreshed(url: String) { failures.remove(url) }

    fun clear() { failures.clear() }

    fun nextIndex(urls: List<String>, current: Int): Int? =
        (1..urls.size).map { (current + it) % urls.size }
            .firstOrNull { canTry(urls[it]) }
}
