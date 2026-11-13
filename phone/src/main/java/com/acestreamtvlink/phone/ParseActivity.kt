package com.acestreamtvlink.phone

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** A small static-page scanner, with no WebView, hidden browser or script execution. */
class ParseActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var source: EditText
    private lateinit var status: TextView
    private lateinit var scanButton: Button
    private lateinit var cancelButton: Button
    private lateinit var sendButton: Button
    private lateinit var players: Spinner
    private lateinit var results: RadioGroup
    private var streams = emptyList<MediaLink>()
    private var scanner: PageScanner? = null
    private var job: Future<*>? = null
    @Volatile private var sendingConnection: HttpURLConnection? = null
    private var generation = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        buildUi()
        val raw = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val link = raw?.let { Regex("https?://[^\\s<>]+", RegexOption.IGNORE_CASE).find(it)?.value }
            ?.trimEnd('.', ',', ';')
        source.setText(link.orEmpty())
        if (!link.isNullOrBlank()) scan()
    }

    private fun buildUi() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(12))
            setBackgroundColor(Color.rgb(11, 18, 32))
        }
        setContentView(box)
        box.addView(note("Parse and play", 24f))
        source = EditText(this).apply {
            hint = "Page or video link"; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 3
        }
        box.addView(source)
        val actions = LinearLayout(this)
        scanButton = Button(this).apply { text = "Find streams"; setOnClickListener { scan() } }
        cancelButton = Button(this).apply { text = "Cancel"; visibility = View.GONE; setOnClickListener { cancelScan() } }
        actions.addView(scanButton, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(cancelButton, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(actions)
        status = note("Find direct streams in a page and its iframes. For interactive sites, use the TV browser.")
        box.addView(status)
        results = RadioGroup(this)
        box.addView(ScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(-1, 0, 1f))
        players = Spinner(this).apply {
            adapter = ArrayAdapter(this@ParseActivity, android.R.layout.simple_spinner_dropdown_item, StreamLink.playerNames)
            setSelection(prefs.getInt("parserPlayer", StreamLink.playerIndex(prefs)).coerceIn(0, StreamLink.playerNames.lastIndex))
        }
        box.addView(note("TV player")); box.addView(players)
        sendButton = Button(this).apply { text = "Send selected stream to TV"; isEnabled = false; setOnClickListener { send() } }
        box.addView(sendButton)
    }

    private fun scan() {
        val url = PageStreams.httpUrl(source.text.toString()) ?: return show("Enter a valid HTTP(S) link.")
        cancelScan(quiet = true)
        val request = generation
        val currentScanner = PageScanner().also { scanner = it }
        streams = emptyList()
        results.removeAllViews()
        setBusy(true)
        show("Looking for streams…")
        job = worker.submit {
            try {
                val result = currentScanner.scan(url) { pages -> runOnUiThread {
                    if (generation == request && !isFinishing) show("Looking for streams… ($pages pages checked)")
                } }
                runOnUiThread {
                    if (generation != request || isFinishing) return@runOnUiThread
                    streams = result.streams
                    populate()
                    setBusy(false)
                    show(when {
                        streams.isEmpty() -> "No direct streams found. This page may need the TV browser."
                        result.incomplete -> "Found ${streams.size} streams. Some frames could not be checked."
                        else -> "Found ${streams.size} streams. Select one to send."
                    })
                }
            } catch (e: Exception) { runOnUiThread {
                if (generation == request && !isFinishing) { setBusy(false); show(e.message ?: "Could not check this page.") }
            } }
        }
    }

    private fun populate() {
        results.removeAllViews()
        streams.forEachIndexed { index, stream ->
            val uri = Uri.parse(stream.url)
            results.addView(RadioButton(this).apply {
                id = index + 1
                setTextColor(Color.WHITE)
                text = "${index + 1}. ${stream.format} · ${stream.label.take(80)}\n${uri.host}${uri.path.orEmpty().take(100)}"
                setPadding(0, dp(8), 0, dp(8))
            })
        }
        if (streams.isNotEmpty()) results.check(1)
    }

    private fun send() {
        val stream = streams.getOrNull(results.checkedRadioButtonId - 1) ?: return
        prefs.edit().putInt("parserPlayer", players.selectedItemPosition).apply()
        val target = StreamLink.receiver(prefs.getString("tv", "").orEmpty())
            ?: return show("Set the TV receiver address on the main screen first.")
        val payload = JSONObject().put("url", stream.url)
            .put("title", stream.label.ifBlank { "Parsed stream" })
            .put("player", StreamLink.playerAt(players.selectedItemPosition))
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > 16384) return show("This stream has too much request data to send.")
        val request = generation
        setBusy(true, scanning = false)
        show("Sending to TV…")
        job = worker.submit {
            var connection: HttpURLConnection? = null
            try {
                val c = (URL("http://$target/play").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 5000; readTimeout = 8000; doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setFixedLengthStreamingMode(bytes.size)
                }
                connection = c; sendingConnection = c
                c.outputStream.use { it.write(bytes) }
                val code = c.responseCode
                val response = if (code !in 200..299) c.errorStream?.bufferedReader()?.use { it.readLine()?.take(2000) } else null
                val error = try { JSONObject(response.orEmpty()).optString("error") } catch (_: Exception) { "" }
                runOnUiThread {
                    if (generation == request && !isFinishing) {
                        setBusy(false)
                        show(if (code in 200..299) "Sent to TV." else error.ifBlank { "TV returned HTTP $code" })
                    }
                }
            } catch (_: Exception) { runOnUiThread {
                if (generation == request && !isFinishing) { setBusy(false); show("Could not connect to the TV.") }
            } } finally { sendingConnection = null; connection?.disconnect() }
        }
    }

    private fun cancelScan(quiet: Boolean = false) {
        generation++
        scanner?.cancel(); scanner = null
        job?.cancel(true); job = null
        if (::scanButton.isInitialized) setBusy(false)
        if (!quiet) show("Search cancelled.")
    }
    private fun setBusy(value: Boolean, scanning: Boolean = true) {
        source.isEnabled = !value; scanButton.isEnabled = !value
        cancelButton.visibility = if (value && scanning) View.VISIBLE else View.GONE
        players.isEnabled = !value
        sendButton.isEnabled = !value && streams.isNotEmpty()
    }
    private fun show(message: String) { status.text = message }
    private fun note(message: String, size: Float = 14f) = TextView(this).apply {
        text = message; textSize = size; setTextColor(Color.rgb(203, 213, 225)); setPadding(0, dp(6), 0, dp(6))
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onDestroy() {
        generation++
        scanner?.cancel(); job?.cancel(true); sendingConnection?.disconnect()
        worker.shutdownNow()
        super.onDestroy()
    }
}
