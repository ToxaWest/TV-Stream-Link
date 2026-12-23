package com.acestreamtvlink.phone

import android.app.Activity
import android.content.Intent
import com.acestreamtvlink.core.Links
import com.acestreamtvlink.core.Protocol
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class DirectShareActivity : Activity() {
    private val endpoint = Protocol.OPEN
    override fun onCreate(state: Bundle?) { super.onCreate(state); send() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); send() }
    private fun send() {
        val source = sharedLink(intent)
        val body = source?.let { payload(it) }
        if (body == null) return fail(getString(
            if (source != null && Links.contentId(source) != null) R.string.error_link_engine else R.string.error_unsupported_link))
        Thread {
            var connection: HttpURLConnection? = null
            try {
                val prefs = getSharedPreferences("settings", MODE_PRIVATE)
                val target = TvReceiver.address(applicationContext, prefs)
                    ?: return@Thread fail(getString(R.string.error_tv_not_found))
                val c = (URL("http://$target$endpoint").openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 5000; readTimeout = 8000; doOutput = true; setRequestProperty("Content-Type", "application/json") }
                connection = c
                OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                val code = c.responseCode
                if (code == Protocol.NOT_ALLOWED) fail(getString(R.string.error_tv_permission))
                else if (code !in 200..299) fail(getString(R.string.tv_http_error, code))
                else runOnUiThread {
                    Toast.makeText(applicationContext, getString(R.string.sent_tv), Toast.LENGTH_SHORT).show()
                    finish()
                }
            } catch (_: Exception) { fail(getString(R.string.error_tv_connection)) }
            finally { connection?.disconnect() }
        }.start()
    }
    private fun sharedLink(intent: Intent): String? {
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.clipData?.getItemAt(0)?.coerceToText(this)?.toString()
            Intent.ACTION_VIEW -> intent.dataString
            else -> intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)
        }?.trim() ?: return null
        // Browsers often share a title and URL in the same text block.
        return Links.find(raw) ?: raw
    }
    private fun fail(message: String) = runOnUiThread { Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show(); finish() }

    private fun payload(source: String): JSONObject? {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val url = StreamLink.build(source, prefs) ?: return null
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotEmpty() }
        val body = JSONObject().put("url", url)
        if (title != null) body.put("title", title)
        // Use a source URL only if the sender explicitly supplied one. An
        // android-app:// caller identity is not the web page that opened the link.
        @Suppress("DEPRECATION")
        val referer = (intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_REFERRER)?.toString()
            ?: intent.getStringExtra(Intent.EXTRA_REFERRER_NAME))?.trim()
        if (!referer.isNullOrEmpty()) {
            if (Links.isHttpUrl(referer)) body.put("referer", referer)
        }
        return body
    }
}
