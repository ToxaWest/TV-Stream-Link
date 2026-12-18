package com.acestreamtvlink.phone

import android.content.SharedPreferences
import com.acestreamtvlink.core.Links

object StreamLink {
    fun receiver(value: String): String? = Links.address(value)?.authority

    fun build(source: String, prefs: SharedPreferences): String? = Links.stream(source, Links.Engine(
        host = prefs.getString("engineHost", "192.168.0.104").orEmpty(),
        port = prefs.getString("enginePort", "6878")?.toIntOrNull() ?: -1,
        hls = prefs.getInt("output", 0) == 0,
        hlc = prefs.getBoolean("hlc", true), audio = prefs.getBoolean("audio", false),
        mp3 = prefs.getBoolean("mp3", false), ac3 = prefs.getBoolean("ac3", false),
        language = prefs.getString("language", "ukr").orEmpty()
    ))
}
