package com.acestreamtvlink.core

import org.junit.Assert.*
import org.junit.Test

class HttpRequestTest {
    private fun request(headers: String = "", body: String = "{}", length: Int = body.toByteArray().size) =
        "POST /play HTTP/1.1\r\nHost: 192.168.0.101:8765\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: $length\r\n$headers\r\n$body"
    private fun read(raw: String) = HttpRequest.read(raw.byteInputStream())
    private fun rejected(raw: String) { assertThrows(IllegalArgumentException::class.java) { read(raw) } }

    @Test fun readsUtf8ByByteLengthAndNormalizesHeaderNames() {
        val body = "{\"title\":\"Українське відео\"}"
        val parsed = read(request(body = body))
        assertEquals(body, String(parsed.body, Charsets.UTF_8))
        assertEquals("192.168.0.101:8765", parsed.headers["host"])
        assertTrue(LanRequestPolicy.jsonBody(parsed))
        val health = read("GET /health HTTP/1.1\r\nHost: localhost:8765\r\n\r\n")
        assertTrue(health.body.isEmpty())
    }

    @Test fun rejectsAmbiguousHeadersChunkingAndIncompleteBodies() {
        for (header in listOf("content-length: 2\r\n", "HOST: localhost:8765\r\n", "Transfer-Encoding: chunked\r\n",
            "Origin: http://one.local:8765\r\nOrigin: http://two.local:8765\r\n", " Bad: folded\r\n")) rejected(request(header))
        rejected(request(length = 100))
        rejected(request().replace("Content-Length: 2", "Content-Length: +2"))
        rejected(request().replace("Content-Length: 2", "Content-Length: 999999999999999999999"))
        rejected("POST /play HTTP/1.1\r\nHost: localhost:8765\r\n\r\n{}")
        rejected("GET /health HTTP/1.1\r\n\r\n")
    }

    @Test fun boundsHeadersAndBodiesBeforeAllocating() {
        rejected(request("X-Long: ${"a".repeat(8192)}\r\n"))
        rejected(request((1..20).joinToString("") { "X-$it: ${"b".repeat(1000)}\r\n" }))
        rejected(request(length = 16385))
    }

    @Test fun blocksRebindingAndCrossOriginRequestsWithoutBlockingNativeClients() {
        val parsed = read(request())
        val local = setOf("192.168.0.101", "fe80::1")
        assertTrue(LanRequestPolicy.allowed(parsed, local))
        assertTrue(LanRequestPolicy.allowed(parsed.copy(headers = parsed.headers + ("host" to "tv.local:8765")), local))
        assertTrue(LanRequestPolicy.allowed(parsed.copy(headers = parsed.headers + ("host" to "living-room-tv:8765")), local))
        assertTrue(LanRequestPolicy.allowed(parsed.copy(headers = parsed.headers + ("host" to "[fe80::1%wlan0]:8765")), local))
        assertTrue(LanRequestPolicy.allowed(parsed.copy(headers = parsed.headers + ("origin" to "http://192.168.0.101:8765")), local))
        assertFalse(LanRequestPolicy.allowed(parsed.copy(headers = parsed.headers + ("host" to "attacker.example:8765")), local))
        for (origin in listOf("https://attacker.example", "null", "http://192.168.0.101:8766"))
            assertFalse(LanRequestPolicy.allowed(parsed.copy(headers = parsed.headers + ("origin" to origin)), local))
        assertFalse(LanRequestPolicy.jsonBody(parsed.copy(headers = parsed.headers + ("content-type" to "text/plain"))))
    }

    @Test fun playbackHeaderMergingIsCaseInsensitive() {
        val headers = HttpHeaders.merge(mapOf("User-Agent" to "default", "Cookie" to "old"),
            mapOf("user-agent" to "captured", "cookie" to "fresh", "Origin" to "https://player.example"))
        assertEquals(3, headers.size)
        assertEquals("captured", headers["user-agent"])
        assertEquals("fresh", headers["cookie"])
    }
}
