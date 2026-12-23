package com.acestreamtvlink.core

import java.net.URI
import java.net.URLEncoder

object Links {
    data class Address(val host: String, val port: Int) {
        val authority: String get() = "${if (':' in host) "[$host]" else host}:$port"
    }

    fun isHttpUrl(value: String): Boolean = try {
        val uri = URI(value)
        (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
            !uri.host.isNullOrBlank() && (uri.port == -1 || uri.port in 1..65535) &&
            value.none { it.isWhitespace() || it.isISOControl() }
    } catch (_: Exception) { false }

    // A page may contain a media URL in its query. Check only the path.
    fun isDirectMedia(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').substringAfter("://", "")
            .substringAfter('/', "").trimEnd('/').lowercase()
        return path == "ace/getstream" || path.substringAfterLast('.', "") in mediaExtensions
    }

    private val mediaExtensions = setOf("m3u8", "mpd", "mp4", "m4v", "mkv", "webm", "mov", "ts", "m2ts", "avi")

    fun address(value: String, defaultPort: Int = Protocol.PORT): Address? = try {
        val raw = value.trim().replace(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/')
        val authority = if (!raw.startsWith('[') && raw.count { it == ':' } > 1) "[$raw]" else raw
        val uri = URI("http://$authority")
        val host = uri.host?.removeSurrounding("[", "]")
        val port = if (uri.port == -1) defaultPort else uri.port
        if (host.isNullOrBlank() || raw.endsWith(':') || port !in 1..65535 || uri.rawUserInfo != null ||
            !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null ||
            raw.any { it.isWhitespace() || it.isISOControl() }) null else Address(host, port)
    } catch (_: Exception) { null }

    fun formatAddress(host: String, port: Int): String? =
        address("${if (':' in host && !host.startsWith('[')) "[$host]" else host}:$port")?.authority

    /** The first link in shared text, without the punctuation that follows it in a sentence. */
    fun find(text: String): String? {
        var link = Regex("(?:https?://|acestream://)\\S+", RegexOption.IGNORE_CASE).find(text)?.value ?: return null
        while (true) {
            val last = link.last()
            val opening = when (last) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null }
            // Keep a bracket that belongs to the address, as in /wiki/Dune_(film).
            val extra = if (opening == null) last in ".,;" else link.count { it == last } > link.count { it == opening }
            if (!extra) return link
            link = link.dropLast(1)
        }
    }

    fun contentId(value: String): String? {
        val clean = value.trim()
        val id = if (clean.startsWith("acestream:", true)) clean.substringAfter(':').removePrefix("//")
            .substringBefore('?').substringBefore('/') else clean
        return id.takeIf { it.matches(Regex("[A-Za-z0-9]{20,128}")) }
    }

    data class Engine(
        val host: String, val port: Int = 6878, val hls: Boolean = true,
        val hlc: Boolean = true, val audio: Boolean = false,
        val mp3: Boolean = false, val ac3: Boolean = false, val language: String = "ukr"
    )

    fun stream(source: String, engine: Engine): String? {
        val clean = source.trim()
        if (isHttpUrl(clean)) return clean // Never rewrite signed media query strings.
        val id = contentId(clean) ?: return null
        val host = engine.host.trim().replace(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/')
        val authority = formatAddress(host, engine.port) ?: return null
        val query = linkedMapOf("id" to id)
        if (engine.hlc) query["hlc"] = "1"
        query["transcode_audio"] = if (engine.audio) "1" else "0"
        query["transcode_mp3"] = if (engine.mp3) "1" else "0"
        query["transcode_ac3"] = if (engine.ac3) "1" else "0"
        engine.language.trim().takeIf { it.length == 3 }?.let { query["preferred_audio_language"] = it.lowercase() }
        val path = if (engine.hls) "/ace/manifest.m3u8" else "/ace/getstream"
        return "http://$authority$path?" + query.entries.joinToString("&") {
            "${it.key}=${URLEncoder.encode(it.value, "UTF-8").replace("+", "%20") }"
        }
    }
}
