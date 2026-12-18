package com.acestreamtvlink.phone

import android.content.Context
import android.content.SharedPreferences
import com.acestreamtvlink.core.Protocol
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Resolve on a worker thread: cached address first, then the selected mDNS service. */
internal object TvReceiver {

    fun address(context: Context, prefs: SharedPreferences): String? {
        val saved = StreamLink.receiver(prefs.getString("tv", "").orEmpty())
        if (saved != null && healthy(saved)) return saved
        val device = discover(context, prefs.getString("tvService", "").orEmpty()) ?: return null
        if (!healthy(device.address)) return null
        prefs.edit().putString("tv", device.address).putString("tvService", device.name).apply()
        return device.address
    }

    private fun healthy(address: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            val c = (URL("http://$address${Protocol.HEALTH}").openConnection() as HttpURLConnection).apply {
                connectTimeout = 1000; readTimeout = 1000; instanceFollowRedirects = false
            }
            connection = c
            c.responseCode == 200 && c.inputStream.bufferedReader().use {
                JSONObject(it.readLine().orEmpty()).optBoolean("ok")
            }
        } catch (_: Exception) { false }
        finally { connection?.disconnect() }
    }

    private fun discover(context: Context, preferred: String): TvDevice? {
        val ready = CountDownLatch(1)
        val found = AtomicReference<List<TvDevice>>(emptyList())
        val discovery = TvDiscovery(context, onChanged = { devices ->
            found.set(devices)
            if (devices.any { it.name == preferred }) ready.countDown()
        }, onError = { ready.countDown() })
        try {
            discovery.start()
            ready.await(4, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } finally { discovery.close() }
        return found.get().let { devices -> devices.firstOrNull { it.name == preferred } ?: devices.singleOrNull() }
    }
}
