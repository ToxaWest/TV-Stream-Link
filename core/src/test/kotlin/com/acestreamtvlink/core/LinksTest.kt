package com.acestreamtvlink.core

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class LinksTest {
    private val id = "0123456789abcdef0123456789abcdef01234567"
    private val engine = Links.Engine("192.168.0.104")

    @Test fun contentIdsAndAceStreamLinksHaveTheSameResult() {
        val expected = Links.stream(id, engine)
        for (source in listOf("acestream://$id", "ACESTREAM://$id/?foo=bar", " $id "))
            assertEquals(expected, Links.stream(source, engine))
        for (source in listOf("short", "acestream://", "file:///movie.mp4")) assertNull(Links.stream(source, engine))
    }

    @Test fun engineFlagsAndOutputArePreserved() {
        val result = Links.stream(id, Links.Engine("http://[2001:db8::1]/", 8080,
            hls = false, hlc = false, audio = true, mp3 = true, ac3 = true, language = "ENG"))!!
        val uri = URI(result)
        assertEquals(8080, uri.port)
        assertEquals("/ace/getstream", uri.path)
        val query = uri.rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertFalse(query.containsKey("hlc"))
        for (key in listOf("transcode_audio", "transcode_mp3", "transcode_ac3")) assertEquals("1", query[key])
        assertEquals("eng", query["preferred_audio_language"])
        assertNull(Links.stream(id, engine.copy(port = 0)))
        assertNull(Links.stream(id, engine.copy(host = "host/path")))
    }

    @Test fun signedMediaUrlsAreReturnedWithoutRewriting() {
        val url = "https://example.test/live.m3u8?sig=a%2Bb%2Fc%3D&token=one+two#fragment"
        assertEquals(url, Links.stream(url, engine.copy(port = -1)))
        for (urlValue in listOf("http://", "https:///missing-host", "https://host/a\nb", "https://host:99999/a"))
            assertFalse(Links.isHttpUrl(urlValue))
    }

    @Test fun receiverAddressesSupportHostsAndIpv6WithoutDnsLookups() {
        val examples = mapOf("192.168.0.101" to "192.168.0.101:8765", "HTTPS://tv.local:9876/" to "tv.local:9876",
            "[2001:db8::1]" to "[2001:db8::1]:8765", "2001:db8::1" to "[2001:db8::1]:8765",
            "[fe80::1%wlan0]:8765" to "[fe80::1%wlan0]:8765")
        examples.forEach { (source, expected) -> assertEquals(expected, Links.address(source)?.authority) }
        for (bad in listOf("", "host:", "host:0", "host:65536", "host/path", "user@host", "host?x=1", "host#x", "bad host"))
            assertNull(bad, Links.address(bad))
    }

    @Test fun findsLinksInSharedText() {
        val examples = mapOf(
            "Look: https://example.org/film." to "https://example.org/film",
            "(see https://example.org/film)." to "https://example.org/film",
            "https://en.wikipedia.org/wiki/Dune_(film)" to "https://en.wikipedia.org/wiki/Dune_(film)",
            "(https://en.wikipedia.org/wiki/Dune_(film)), nice" to "https://en.wikipedia.org/wiki/Dune_(film)",
            "Title\nHTTPS://example.org/a?b=[1]" to "HTTPS://example.org/a?b=[1]",
            "acestream://abc;" to "acestream://abc")
        examples.forEach { (text, expected) -> assertEquals(expected, Links.find(text)) }
        assertNull(Links.find("no link here"))
    }

    @Test fun directMediaUsesPathOnly() {
        assertTrue(Links.isDirectMedia("https://cdn.example/live.M3U8?sig=abc&v=1"))
        assertTrue(Links.isDirectMedia("http://engine:6878/ace/getstream?id=abc"))
        assertFalse(Links.isDirectMedia("https://example.org/watch?src=film.mp4"))
        assertFalse(Links.isDirectMedia("https://video.mp4/"))
    }
}
