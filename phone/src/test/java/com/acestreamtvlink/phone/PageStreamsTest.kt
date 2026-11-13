package com.acestreamtvlink.phone

import org.junit.Assert.*
import org.junit.Test

class PageStreamsTest {
    @Test fun findsRelativeSourcesAndFramesWithoutFollowingSegments() {
        val scan = PageStreams.extract("""
            <title>Example</title><base href="/assets/">
            <video><source src="master.m3u8?x=1&amp;q=720" label="720p"></video>
            <a href="master.m3u8?x=1&amp;q=720">Same stream</a>
            <iframe src="../frame"></iframe><iframe src="javascript:alert(1)"></iframe>
            <script>let segment="https://cdn.test/segment.ts"; let part="https://cdn.test/part.m4s";</script>
        """.trimIndent(), "https://example.test/page/index.html")
        assertEquals(listOf("https://example.test/assets/master.m3u8?x=1&q=720"), scan.streams.map { it.url })
        assertEquals("720p", scan.streams.single().label)
        assertEquals(listOf("https://example.test/frame"), scan.frames)
    }

    @Test fun discoversEscapedInlinePlayerUrlsAndKeepsSignedQueries() {
        val scan = PageStreams.extract("""
            <script>let player={file:"https:\/\/cdn.test\/master.m3u8?token=abc\u0026quality=hd"};
            const other='/video/movie.mp4?signature=x%2Fy';</script>
        """.trimIndent(), "https://example.test/watch")
        assertEquals(setOf("https://cdn.test/master.m3u8?token=abc&quality=hd",
            "https://example.test/video/movie.mp4?signature=x%2Fy"), scan.streams.map { it.url }.toSet())
    }

    @Test fun explicitVideoMayHaveNoExtensionButArbitraryPageLinksAreNotStreams() {
        val scan = PageStreams.extract("""
            <video src="/play?id=7"></video><a href="/next">Next</a>
            <video src="blob:https://example.test/id"></video><a href="data:video/mp4;base64,AAA">Data</a>
        """.trimIndent(), "https://example.test/watch")
        assertEquals(listOf("https://example.test/play?id=7"), scan.streams.map { it.url })
    }

    @Test fun boundsTheNumberOfFramesAndStreams() {
        val html = (1..150).joinToString("") { "<a href='/video/$it.mp4'>Video</a><iframe src='/frame/$it'></iframe>" }
        val scan = PageStreams.extract(html, "https://example.test/")
        assertEquals(100, scan.streams.size)
        assertEquals(6, scan.frames.size)
    }

    @Test fun anHtmlPageMentioningAnMp4InItsQueryIsNotTreatedAsDirectMedia() {
        assertNull(PageStreams.format("https://example.test/watch.php?next=movie.mp4"))
        assertEquals("M3U8", PageStreams.format("https://example.test/live.m3u8?token=abc"))
    }

    @Test fun rejectsNonHttpUrlsAndEmbeddedCredentials() {
        assertNull(PageStreams.httpUrl("https://user:password@example.test/video.mp4"))
        assertNull(PageStreams.httpUrl("file:///etc/passwd"))
    }
}
