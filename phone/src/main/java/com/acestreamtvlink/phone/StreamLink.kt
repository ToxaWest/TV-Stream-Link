package com.acestreamtvlink.phone

import android.content.SharedPreferences
import android.net.Uri

/** One source of truth for manual input and the two Android share targets. */
object StreamLink {
    // Indices are persisted: append new players without moving existing entries.
    val playerNames = arrayOf("Vimu Player", "VLC", "Just Player", "Automatic", "UA Player")
    private val playerIds = arrayOf("vimu", "vlc", "just", "auto", "ua")

    fun playerIndex(prefs: SharedPreferences): Int =
        prefs.getInt("player", 3).takeIf { it in playerIds.indices } ?: 3

    fun player(prefs: SharedPreferences): String =
        playerIds[playerIndex(prefs)]

    fun playerAt(index: Int): String = playerIds.getOrElse(index) { "auto" }

    fun receiver(value: String): String? {
        var address = value.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        if (address.isBlank() || address.contains('/') || address.contains('?')) return null
        if (address.contains(':')) {
            val port = address.substringAfterLast(':').toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        } else address += ":8765"
        return address
    }

    fun build(source: String, prefs: SharedPreferences): String? {
        val clean = source.trim()
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        val id = contentId(clean) ?: return null
        val host = (prefs.getString("engineHost", "192.168.0.104") ?: "")
            .trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        val port = prefs.getString("enginePort", "6878")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host.isEmpty()) return null
        val path = if (prefs.getInt("output", 0) == 0) "/ace/manifest.m3u8" else "/ace/getstream"
        return Uri.Builder().scheme("http").encodedAuthority("$host:$port").path(path)
            .appendQueryParameter("id", id)
            .apply {
                if (prefs.getBoolean("hlc", true)) appendQueryParameter("hlc", "1")
                appendQueryParameter("transcode_audio", if (prefs.getBoolean("audio", false)) "1" else "0")
                appendQueryParameter("transcode_mp3", if (prefs.getBoolean("mp3", false)) "1" else "0")
                appendQueryParameter("transcode_ac3", if (prefs.getBoolean("ac3", false)) "1" else "0")
                prefs.getString("language", "ukr")?.trim()?.takeIf { it.length == 3 }
                    ?.let { appendQueryParameter("preferred_audio_language", it.lowercase()) }
            }.build().toString()
    }

    private fun contentId(value: String): String? {
        val candidate = if (value.startsWith("acestream:", true)) {
            Uri.parse(value).schemeSpecificPart.removePrefix("//").substringBefore('?').substringBefore('/')
        } else value
        return candidate.takeIf { it.matches(Regex("[A-Za-z0-9]{20,128}")) }
    }
}
