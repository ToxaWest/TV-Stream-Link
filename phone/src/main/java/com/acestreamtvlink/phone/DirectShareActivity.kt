package com.acestreamtvlink.phone

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

abstract class DirectShareActivity : Activity() {
    abstract val endpoint: String
    abstract fun payload(source: String): JSONObject?
    override fun onCreate(state: Bundle?) { super.onCreate(state); send() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); send() }
    private fun send() {
        val source = sharedLink(intent)
        val body = source?.let { payload(it) }
        val target = getSharedPreferences("settings", MODE_PRIVATE).getString("tv", "")?.let { StreamLink.receiver(it) }
        if (body == null) return fail("Unsupported link")
        if (target == null) return fail("Set the TV receiver first")
        Thread {
            var connection: HttpURLConnection? = null
            try {
                val c = (URL("http://$target/$endpoint").openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 5000; readTimeout = 8000; doOutput = true; setRequestProperty("Content-Type", "application/json") }
                connection = c
                OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                val code = c.responseCode
                if (code !in 200..299) fail("TV returned HTTP $code")
                else runOnUiThread {
                    Toast.makeText(applicationContext, "Sent to TV", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) { fail("TV is unavailable") }
            finally { connection?.disconnect() }
        }.start()
        // Theme.NoDisplay activities must finish before onResume; the request
        // continues on its worker and reports the result through a toast.
        finish()
    }
    private fun sharedLink(intent: Intent): String? {
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.clipData?.getItemAt(0)?.coerceToText(this)?.toString()
            Intent.ACTION_VIEW -> intent.dataString
            else -> intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)
        }?.trim() ?: return null
        // Browsers often share a title and URL in the same text block.
        return Regex("(?:https?://|acestream://)\\S+", RegexOption.IGNORE_CASE).find(raw)
            ?.value?.trimEnd('.', ',', ';', ')', ']', '}') ?: raw
    }
    private fun fail(message: String) = runOnUiThread { Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show(); finish() }
}

class PlayShareActivity : DirectShareActivity() {
    override val endpoint = "play"
    override fun payload(source: String): JSONObject? {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val url = StreamLink.build(source, prefs) ?: return null
        return JSONObject().put("url", url).put("player", StreamLink.player(prefs)).put("title", "TV Stream Link")
    }
}

class BrowserShareActivity : DirectShareActivity() {
    override val endpoint = "open"
    override fun payload(source: String) = source.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.let { JSONObject().put("url", it) }
}
