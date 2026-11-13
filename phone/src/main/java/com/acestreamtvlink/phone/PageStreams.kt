package com.acestreamtvlink.phone

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI

internal data class MediaLink(val url: String, val label: String, val format: String)
internal data class PageScan(val streams: List<MediaLink>, val frames: List<String>)

/** Static HTML only: no scripts, browser engine, external script downloads or media segments. */
internal object PageStreams {
    private val mediaExtension = Regex("\\.(m3u8|mpd|mp4|webm|mkv|mov|m4v|mp3|m4a)$", RegexOption.IGNORE_CASE)
    private val ignoredExtension = Regex("\\.(ts|m4s|aac|vtt|srt|jpg|png|gif)$", RegexOption.IGNORE_CASE)
    private val quoted = Regex("[\"']([^\"'\\s<>]+)[\"']")

    fun httpUrl(value: String, base: String? = null): String? = try {
        val uri = if (base == null) URI(value.trim()) else URI(base).resolve(value.trim())
        uri.takeIf {
            (it.scheme.equals("http", true) || it.scheme.equals("https", true)) &&
                !it.host.isNullOrBlank() && it.rawUserInfo == null
        }?.toASCIIString()?.substringBefore('#')
    } catch (_: Exception) { null }

    fun format(url: String): String? = try {
        mediaExtension.find(URI(url).rawPath.orEmpty())?.groupValues?.get(1)?.uppercase()
    } catch (_: Exception) { null }

    fun extract(html: String, pageUrl: String): PageScan {
        val document = Jsoup.parse(html, pageUrl)
        val title = document.title().trim().take(160)
        val streams = linkedMapOf<String, MediaLink>()
        fun offer(raw: String, base: String, label: String, explicit: Boolean = false) {
            val url = httpUrl(raw, base) ?: return
            if (ignoredExtension.containsMatchIn(URI(url).rawPath.orEmpty())) return
            val format = format(url) ?: if (explicit) "VIDEO" else return
            if (streams.size < 100) streams.putIfAbsent(url, MediaLink(url, label.ifBlank { title }, format))
        }
        document.select("video[src], audio[src], video source[src], audio source[src]").forEach { node ->
            offer(node.attr("src"), node.baseUri(), node.attr("label").ifBlank { node.attr("title") }, true)
        }
        document.select("[src], [href], [data-src], [data-file], [data-url]").forEach { node ->
            for (key in listOf("src", "href", "data-src", "data-file", "data-url")) {
                if (node.hasAttr(key)) offer(node.attr(key), node.baseUri(), node.attr("label"))
            }
        }
        // Common JSON/inline-player URLs; decode escapes without executing JavaScript.
        val decoded = Parser.unescapeEntities(html, false)
            .replace("\\/", "/")
            .replace(Regex("\\\\u([0-9a-fA-F]{4})")) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace(Regex("\\\\x([0-9a-fA-F]{2})")) { it.groupValues[1].toInt(16).toChar().toString() }
        quoted.findAll(decoded).forEach { offer(it.groupValues[1], document.baseUri(), title) }
        val frames = document.select("iframe[src], iframe[data-src]").mapNotNull { node ->
            httpUrl(node.attr("src").ifBlank { node.attr("data-src") }, node.baseUri())
        }.distinct().take(6)
        return PageScan(streams.values.toList(), frames)
    }

}
