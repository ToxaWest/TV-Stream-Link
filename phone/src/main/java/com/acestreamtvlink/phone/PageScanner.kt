package com.acestreamtvlink.phone

import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.ArrayDeque

internal data class ScanResult(val streams: List<MediaLink>, val incomplete: Boolean)

/** Bounded static-page fetches. Results contain only media URLs and display labels. */
internal class PageScanner {
    @Volatile private var cancelled = false
    @Volatile private var active: HttpURLConnection? = null
    private val userAgent = "Mozilla/5.0 (compatible; TVStreamLink/1.2)"
    private data class Page(val url: String, val depth: Int)

    fun cancel() { cancelled = true; active?.disconnect() }

    fun scan(source: String, progress: (Int) -> Unit): ScanResult {
        val start = PageStreams.httpUrl(source) ?: throw IllegalArgumentException("Enter an HTTP(S) link")
        PageStreams.format(start)?.let {
            return ScanResult(listOf(MediaLink(start, "Direct stream", it)), false)
        }
        val deadline = System.nanoTime() + 20_000_000_000L
        val pending = ArrayDeque<Page>().apply { add(Page(start, 0)) }
        val visited = mutableSetOf<String>()
        val found = linkedMapOf<String, MediaLink>()
        var incomplete = false
        while (pending.isNotEmpty() && visited.size < 6) {
            if (cancelled || Thread.currentThread().isInterrupted) throw InterruptedIOException("Search cancelled")
            if (System.nanoTime() >= deadline) { incomplete = true; break }
            val page = pending.removeFirst()
            if (!visited.add(page.url)) continue
            progress(visited.size)
            try {
                fetch(page, deadline) { url, contentType, html ->
                    if (isMedia(contentType) || html.trimStart().startsWith("#EXTM3U") || html.trimStart().startsWith("<MPD")) {
                        val format = PageStreams.format(url) ?: when {
                            contentType.contains("mpegurl") -> "HLS"
                            contentType.contains("dash") -> "DASH"
                            else -> "VIDEO"
                        }
                        found[url] = MediaLink(url, "Direct stream", format)
                    } else {
                        val result = PageStreams.extract(html, url)
                        result.streams.forEach { if (found.size < 100) found.putIfAbsent(it.url, it) }
                        if (page.depth < 2) result.frames.forEach { pending.add(Page(it, page.depth + 1)) }
                    }
                }
            } catch (e: Exception) {
                if (cancelled || Thread.currentThread().isInterrupted) throw InterruptedIOException("Search cancelled")
                if (visited.size == 1 && pending.isEmpty() && found.isEmpty()) throw e
                incomplete = true
            }
        }
        if (pending.isNotEmpty()) incomplete = true
        return ScanResult(found.values.toList(), incomplete)
    }

    private fun isMedia(type: String) = type.startsWith("video/") || type.startsWith("audio/") ||
        type.contains("mpegurl") || type.contains("dash+xml")

    private fun fetch(page: Page, deadline: Long, consume: (String, String, String) -> Unit) {
        var url = page.url
        repeat(6) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).coerceAtMost(5000).toInt()
            if (cancelled || remaining <= 0) throw InterruptedIOException("Search timed out")
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = remaining
                readTimeout = remaining
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept-Encoding", "identity")
            }
            active = connection
            try {
                if (cancelled) throw InterruptedIOException("Search cancelled")
                val code = connection.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    url = PageStreams.httpUrl(connection.getHeaderField("Location") ?: "", url)
                        ?: throw IllegalArgumentException("Invalid redirect")
                    return@repeat
                }
                if (code !in 200..299) throw IllegalArgumentException("Page returned HTTP $code")
                val type = connection.contentType.orEmpty().lowercase()
                if (isMedia(type)) { consume(url, type, ""); return }
                val bytes = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        if (cancelled || System.nanoTime() >= deadline) throw InterruptedIOException("Search timed out")
                        val n = input.read(buffer)
                        if (n == -1) break
                        require(bytes.size() + n <= 2 * 1024 * 1024) { "Page is too large for a quick scan" }
                        bytes.write(buffer, 0, n)
                    }
                }
                val charsetName = Regex("charset=([^;\\s]+)").find(type)?.groupValues?.get(1)?.trim('"', '\'')
                val charset = try { Charset.forName(charsetName ?: "UTF-8") } catch (_: Exception) { Charsets.UTF_8 }
                consume(url, type, String(bytes.toByteArray(), charset))
                return
            } finally { active = null; connection.disconnect() }
        }
        throw IllegalArgumentException("Too many redirects")
    }
}
